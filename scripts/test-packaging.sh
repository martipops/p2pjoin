#!/usr/bin/env bash
# Packaging test: in a scratch copy of HEAD, with stand-in helper binaries, check that
#   - a jar with all six current helpers builds, and carries the manifest, licence and notices;
#   - a missing, altered or stale helper, or stale notices, stops the jar build.
# Uses stand-in bytes for the binaries (the check is about provenance, not the code inside).
# Runs for every Stonecutter node, or the ones named: scripts/test-packaging.sh 26.1.2-neoforge 26.4-fabric
set -euo pipefail
ALL_NODES=(26.1.2-neoforge 26.1.2-fabric 26.3-neoforge 26.3-fabric 26.4-fabric)
NODES=("${@:-${ALL_NODES[@]}}")
cd "$(dirname "$0")/.."
REPO=$PWD
WORK=$(mktemp -d "${TMPDIR:-/tmp}/p2pjoin-packaging.XXXXXX")
trap 'rm -rf "$WORK"' EXIT
git archive HEAD | tar -x -C "$WORK"
cp scripts/natives-lib.sh "$WORK/scripts/" # in case it isn't committed yet
cd "$WORK"
. scripts/natives-lib.sh
DIGEST=$(source_digest)
PLATS=(linux-x86_64 linux-aarch64 windows-x86_64 windows-aarch64 macos-x86_64 macos-aarch64)

fake_all() {
  rm -rf natives
  for p in "${PLATS[@]}"; do
    local exe=p2pjoin-helper
    [[ $p == windows-* ]] && exe=p2pjoin-helper.exe
    mkdir -p "natives/$p"
    printf 'stand-in helper for %s\n' "$p" > "natives/$p/$exe"
    write_buildinfo "natives/$p" "$p" "target-$p" "$exe" "$DIGEST"
  done
}

pass=0
for NODE in "${NODES[@]}"; do
OUT=versions/$NODE
  expect_fail() { # <what> <message to find>
    local out
    if out=$(./gradlew -q --offline ":$NODE:verifyNatives" ":$NODE:verifyNotices" 2>&1); then
      echo "FAIL [$NODE]: $1: the build passed"; exit 1
    fi
    grep -q "$2" <<<"$out" || { echo "FAIL [$NODE]: $1: no '$2' in:"; echo "$out" | head -20; exit 1; }
    echo "ok [$NODE]: $1"; pass=$((pass + 1))
  }

  fake_all
  ./gradlew -q --offline ":$NODE:jar" >/dev/null 2>&1 || { ./gradlew --offline ":$NODE:jar" 2>&1 | tail -20; echo "FAIL [$NODE]: complete natives"; exit 1; }
  JAR=$(ls "$OUT"/build/libs/*.jar)
  LIST=$(unzip -l "$JAR")
  for f in natives/manifest.json natives/THIRD-PARTY-NOTICES.html META-INF/LICENSE-p2pjoin.txt META-INF/NOTICE-p2pjoin.txt META-INF/musl-COPYRIGHT.txt; do
    grep -q " $f\$" <<<"$LIST" || { echo "FAIL [$NODE]: jar lacks $f"; exit 1; }
  done
  [ "$(grep -c 'natives/.*/p2pjoin-helper' <<<"$LIST")" = 6 ] || { echo "FAIL [$NODE]: jar should carry 6 helpers"; exit 1; }
  unzip -p "$JAR" natives/manifest.json | grep -q "$(sha natives/macos-aarch64/p2pjoin-helper | cut -d' ' -f1)" \
    || { echo "FAIL [$NODE]: manifest lacks a helper hash"; exit 1; }
  echo "ok [$NODE]: complete natives build a jar with 6 helpers, a manifest, licence and notices"; pass=$((pass + 1))

  # The jar's helpers are byte-for-byte what verifyNatives checked, and processResources carries none.
  for p in "${PLATS[@]}"; do
    exe=p2pjoin-helper; [[ $p == windows-* ]] && exe=p2pjoin-helper.exe
    cmp -s <(unzip -p "$JAR" "natives/$p/$exe") "$OUT/build/natives-verified/natives/$p/$exe" \
      || { echo "FAIL [$NODE]: jar's $p helper differs from the verified one"; exit 1; }
  done
  [ ! -e "$OUT/build/resources/main/natives" ] || { echo "FAIL [$NODE]: processResources staged natives"; exit 1; }
  echo "ok [$NODE]: the jar packages exactly the verified helpers"; pass=$((pass + 1))

  rm -rf natives/macos-x86_64
  expect_fail "a missing platform" "macos-x86_64: not built"

  fake_all
  printf 'X' >> natives/linux-x86_64/p2pjoin-helper
  expect_fail "an altered binary" "linux-x86_64: p2pjoin-helper does not match"

  fake_all
  echo "// changed" >> helper/src/main.rs
  expect_fail "a stale binary (helper source changed)" "built from other helper source"
  git -C "$REPO" show HEAD:helper/src/main.rs > helper/src/main.rs

  fake_all
  sed -i '1,2s/sha256 [0-9a-f]*/sha256 0000/' licenses/helper-third-party.html
  expect_fail "stale third-party notices" "helper-third-party.html is stale"

  git -C "$REPO" show HEAD:licenses/helper-third-party.html > licenses/helper-third-party.html
  fake_all
  sed -i 's|<ul class="license-used-by">|&<li><a href=" https://crates.io/crates/p2pjoin-helper ">p2pjoin-helper</a></li>|' \
    licenses/helper-third-party.html
  expect_fail "notices listing the helper itself" "lists p2pjoin-helper itself"

  git -C "$REPO" show HEAD:licenses/helper-third-party.html > licenses/helper-third-party.html
  fake_all
  rm -rf natives/macos-x86_64 natives/macos-aarch64 "$OUT/build/libs"
  ./gradlew -q --offline ":$NODE:jar" -PskipPlatforms=macos-x86_64,macos-aarch64 >/dev/null 2>&1 \
    || { echo "FAIL [$NODE]: an explicitly partial jar should build"; exit 1; }
  PJAR=$(ls "$OUT"/build/libs/*-partial.jar 2>/dev/null) || { echo "FAIL [$NODE]: partial jar not named *-partial.jar"; exit 1; }
  [ "$(unzip -l "$PJAR" | grep -c 'natives/.*/p2pjoin-helper')" = 4 ] || { echo "FAIL [$NODE]: partial jar should carry 4 helpers"; exit 1; }
  unzip -p "$PJAR" natives/manifest.json | grep -q macos && { echo "FAIL [$NODE]: partial manifest lists macOS"; exit 1; }
  rm -rf natives/linux-aarch64
  if ./gradlew -q --offline ":$NODE:verifyNatives" -PskipPlatforms=macos-x86_64,macos-aarch64 >/dev/null 2>&1; then
    echo "FAIL [$NODE]: a platform that wasn't skipped is still required"; exit 1
  fi
  echo "ok [$NODE]: a partial jar needs the skipped platforms named, and still requires the rest"; pass=$((pass + 1))
done
echo "packaging: $pass checks passed on ${#NODES[@]} node(s)"
