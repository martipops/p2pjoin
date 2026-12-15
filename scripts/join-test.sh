#!/usr/bin/env bash
# Headless join test, per Stonecutter node (all of them, or the ones named):
#   a dev server hosts (offline mode, host.allowOpenServer=true, its own port), and a dev client in an Xvfb
#   joins it by the join code, through the helper's tunnel; passes when the server logs the player joining.
# Everything goes to a scratch folder that is removed afterwards (KEEP=1 keeps it). The client draws only
# into its own Xvfb, never the desktop's Wayland session. The server and client each run in a named
# systemd scope with a memory cap; only those scopes are ever stopped.
#   scripts/join-test.sh [node...]       e.g. scripts/join-test.sh 26.4-fabric
set -euo pipefail
cd "$(dirname "$0")/.."
ALL_NODES=(26.1.2-neoforge 26.1.2-fabric 26.3-neoforge 26.3-fabric 26.4-fabric)
NODES=("${@:-${ALL_NODES[@]}}")
# Ports: away from the default 25565, the deadlock rig (25591) and mc-surf's dev servers (25587, 25588).
BASE_PORT=25611
# Dev runs include Gradle's configuration and a first world; llvmpipe in Xvfb is slow.
CODE_SECONDS=600
JOIN_SECONDS=600
JOIN_VIA="${JOIN_VIA:-screen}"
SCOPE_MEMORY=4G
RUN_XMX=2G
# A server and a client need about 5 GB; below this the next node is not started.
MIN_AVAILABLE_KB=$((5632 * 1024))
GRADLE_XMX=768m
. scripts/natives-lib.sh

command -v xvfb-run >/dev/null || { echo "join-test: needs xvfb-run" >&2; exit 1; }

# This machine's helper, from the helper's current source (the unit tests' release build), in a natives folder
# of the scratch run only: the repository's natives/ is left alone.
GRADLE=(nice -n 19 ionice -c3 ./gradlew --no-daemon --console=plain "-Dorg.gradle.jvmargs=-Xmx$GRADLE_XMX")
CARGO_BUILD_JOBS=${CARGO_BUILD_JOBS:-2} "${GRADLE[@]}" -q :cargoBuildHelper
DIGEST=$(source_digest)

# Stop one of our own scopes, and drop the "failed" record a killed scope leaves behind.
stop_scope() { systemctl --user stop "$1.scope" 2>/dev/null || true; systemctl --user reset-failed "$1.scope" 2>/dev/null || true; }

wait_for() { # <seconds> <what> <test command...>
  local deadline=$(( $(date +%s) + $1 )) what=$2; shift 2
  until "$@"; do
    if [ "$(date +%s)" -ge "$deadline" ]; then echo "  timed out waiting for $what"; return 1; fi
    sleep 3
  done
}

results=()
i=0
for NODE in "${NODES[@]}"; do
  # One node at a time, and only with room for a server and a client: stop rather than squeeze.
  avail_kb=$(awk '/^MemAvailable:/ {print $2}' /proc/meminfo)
  if [ "$avail_kb" -lt "$MIN_AVAILABLE_KB" ]; then
    echo "== $NODE: not started, MemAvailable $((avail_kb / 1024)) MiB is under $((MIN_AVAILABLE_KB / 1024)) MiB"
    results+=("$NODE: NOT RUN (memory)")
    break
  fi
  i=$((i + 1))
  PORT=$((BASE_PORT + i))
  LOADER=${NODE#*-}
  T=$(mktemp -d "${TMPDIR:-/tmp}/p2pjoin-join-$NODE.XXXXXX")
  SERVER_UNIT=p2pjoin-jt-server-${NODE//./_}
  CLIENT_UNIT=p2pjoin-jt-client-${NODE//./_}
  echo "== $NODE (port $PORT, $T)"

  mkdir -p "$T/natives/linux-x86_64" "$T/run/server/config"
  cp helper/target/release/p2pjoin-helper "$T/natives/linux-x86_64/"
  write_buildinfo "$T/natives/linux-x86_64" linux-x86_64 x86_64-unknown-linux-gnu p2pjoin-helper "$DIGEST"
  echo "eula=true" > "$T/run/server/eula.txt"
  cat > "$T/run/server/server.properties" <<PROPS
online-mode=false
# 26.3 turns the whitelist on by default; the test's offline dev player isn't on it.
white-list=false
enforce-secure-profile=false
server-port=$PORT
enable-rcon=false
level-type=minecraft\:flat
generate-structures=false
spawn-protection=0
motd=p2pjoin join test
PROPS
  if [ "$LOADER" = neoforge ]; then
    printf '[host]\n\tenabled = true\n\tallowOpenServer = true\n' > "$T/run/server/config/p2pjoin-common.toml"
  else
    printf 'host.enabled=true\nhost.allowOpenServer=true\n' > "$T/run/server/config/p2pjoin-common.properties"
  fi

  # A fresh client folder would open the first-launch accessibility screen (which holds quick play) and draw
  # blurred menus, which software rendering in Xvfb can barely do: skip both, and keep rendering minimal.
  mkdir -p "$T/run/client"
  cat > "$T/run/client/options.txt" <<OPTS
onboardAccessibility:false
skipMultiplayerWarning:true
joinedFirstServer:true
tutorialStep:none
menuBackgroundBlurriness:0
renderDistance:2
simulationDistance:5
maxFps:10
graphicsMode:0
renderClouds:"false"
particles:2
narrator:0
soundCategory_master:0.0
OPTS
  common_env=(P2PJOIN_RUN_DIR="$T/run" P2PJOIN_RUN_XMX="$RUN_XMX")
  env "${common_env[@]}" P2PJOIN_PORT="$PORT" \
    systemd-run --user --scope -q --unit="$SERVER_UNIT" -p MemoryMax="$SCOPE_MEMORY" \
    "${GRADLE[@]}" ":$NODE:runServer" "-Pp2pjoin.nativesRoot=$T/natives" \
    > "$T/server.out" 2>&1 < /dev/null &

  result=FAIL
  CODE_FILE="$T/run/server/p2pjoin/join-code.txt"
  if wait_for "$CODE_SECONDS" "the join code" test -s "$CODE_FILE"; then
    # Safety: the client joins only a server that is listening on this test's own port (the tunnel targets the
    # server's port; a wrong one could reach another server on this machine, such as a live one on 25565).
    if ! grep -q "Starting Minecraft server on \*:$PORT\b" "$T/run/server/logs/latest.log"; then
      echo "  the server is not listening on $PORT: client not started"
      grep -h "Starting Minecraft server on" "$T/run/server/logs/latest.log" | sed 's/^/  server: /'
      result=FAIL
    else
    CODE=$(tr -d '[:space:]' < "$CODE_FILE")
    # JOIN_VIA=screen (the default): the client joins through its Join by code screen, as a player would;
    # JOIN_VIA=quickplay: straight from the command line (--quickPlayMultiplayer).
    env -u WAYLAND_DISPLAY "${common_env[@]}" P2PJOIN_HEADLESS=1 P2PJOIN_JOIN_CODE="$CODE" P2PJOIN_JOIN_VIA="$JOIN_VIA" \
      systemd-run --user --scope -q --unit="$CLIENT_UNIT" -p MemoryMax="$SCOPE_MEMORY" \
      xvfb-run -a -s "-screen 0 1280x720x24" \
      "${GRADLE[@]}" ":$NODE:runClient" "-Pp2pjoin.nativesRoot=$T/natives" \
      > "$T/client.out" 2>&1 < /dev/null &
    joined() { grep -q "joined the game" "$T/run/server/logs/latest.log" 2>/dev/null; }
    if wait_for "$JOIN_SECONDS" "the client to join" joined; then
      result=PASS
      if [ "$JOIN_VIA" = screen ] && ! grep -q "Join by code (.*): reached the host" "$T/run/client/logs/latest.log"; then
        echo "  joined, but not through the Join by code screen"
        result=FAIL
      fi
      grep -h "joined the game" "$T/run/server/logs/latest.log" | head -1 | sed 's/^/  server: /'
    fi
    # The code (its token) must not be in any log; it is only in the code file. Dev runs print their program
    # arguments (--quickPlayMultiplayer <code>) at launch: that line is the launcher's, not ours, and is counted apart.
    TOKEN=${CODE#*.}
    # Logs and console output only: the client's servers.dat (vanilla's server list, where quick play saves the
    # address it joined) holds the code by design, as it does when a player saves one.
    leaks=$( { grep -rlF "$TOKEN" "$T"/run/*/logs "$T"/run/*/crash-reports 2>/dev/null; grep -lF "$TOKEN" "$T"/*.out 2>/dev/null; } || true)
    if [ -n "$leaks" ]; then
      for f in $leaks; do
        n=$(grep -cF "$TOKEN" "$f"); a=$(grep -F "$TOKEN" "$f" | grep -cE -- "--quickPlayMultiplayer|quickPlayMultiplayer" || true)
        echo "  token in ${f#$T/}: $n line(s), $a of them the launch arguments"
        [ "$n" -gt "$a" ] && result=LEAK
      done
    fi
    unset CODE TOKEN
    fi
  else
    tail -20 "$T/server.out" | sed 's/^/  server.out: /'
  fi
  # Which display the client used: its own Xvfb only.
  grep -hoE "Backend library: .*|GLFW .*platform.*" "$T/run/client/logs/latest.log" 2>/dev/null | head -2 | sed 's/^/  client: /'
  stop_scope "$CLIENT_UNIT"
  stop_scope "$SERVER_UNIT"
  wait 2>/dev/null || true
  [ "$result" = PASS ] || { tail -15 "$T/client.out" 2>/dev/null | sed 's/^/  client.out: /'; }
  echo "  $NODE: $result"
  results+=("$NODE: $result")
  if [ "${KEEP:-0}" = 1 ]; then echo "  kept $T"; else rm -rf "$T"; fi
done
printf '%s\n' "${results[@]}"
! printf '%s\n' "${results[@]}" | grep -qv ': PASS$'
