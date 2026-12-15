# How it works

The technical side of P2P Join: the path a connection takes, why the networking lives in a helper process, and
what the mod does to keep the join code secret and the server safe. For using the mod, see the
[README](../README.md).

## The path
```
Minecraft client ──TCP──> 127.0.0.1:<random>  p2pjoin-helper connect ══ iroh QUIC (direct, or relay) ══>
    p2pjoin-helper serve ──TCP──> 127.0.0.1:<server port>  Minecraft server
```
- `helper/` is a small Rust program on iroh 1.6 (`serve` / `connect`). The jar carries one build per platform in
  `natives/<os>-<arch>/`, plus `natives/manifest.json` with each one's SHA-256. The mod copies the right one
  **outside the game folder** (`~/.cache/p2pjoin/helpers/`, `~/Library/Caches/p2pjoin/helpers/`,
  `%LOCALAPPDATA%\p2pjoin\helpers\`), one folder per helper version, and runs it as a child process. The two talk in JSON
  lines on stdout, parsed strictly with a size cap. The client hands the join code to the helper on stdin,
  never as an argument.
- The join code is `<endpoint id>.<access token>`, 77 characters: the server's iroh public key (52 base32
  characters) and a random 120-bit access token (24). iroh's n0 DNS discovery finds the server from the id, and
  QUIC authenticates it. The server forwards nothing until a connection shows the token. Both secrets live in
  the server's `p2pjoin/` (0700; `server.key` and `access.token` 0600), so the code survives restarts.
  `/p2pjoin rotate` (or deleting `access.token`) issues a new token.
- Client: a mixin on `ServerNameResolver.resolveAddress` turns a join code into the loopback address of a
  `connect` helper (one per code per game session). Joining and pinging both resolve through it, and they share
  one QUIC connection.
- Each Minecraft TCP connection becomes one QUIC bi-stream. `TCP_NODELAY` is set on both ends.

### Why a helper process (not JNI, not pure Java)
- **Crash isolation.** A panic or abort in native code can't take the Minecraft server down with it. With
  JNI/FFM, one Rust abort kills the JVM and every player on it.
- **One artifact, tested two ways.** The binary in the jar is the same one the standalone CLI tests run.
- **No glue.** No JNI headers, no per-platform `.so`/`.dll`/`.dylib` loading rules, and no native-access
  warnings on Java 25.
- **It can't outlive the game.** `--exit-on-stdin-eof`: when the JVM dies, even from `kill -9`, the pipe closes
  and the helper exits (tested).
- Pure-Java QUIC with hole punching and relay fallback would mean rebuilding iroh's NAT traversal and relay
  protocol. That's a lot of work and risk for no latency gain.
- The cost is about 8 MB per platform, about 24 MB for the jar with six platforms. If that matters later:
  per-OS jars, or `opt-level = "z"`.

Prior art: [Selfhosted Linkage](https://github.com/Toswapxedzur/selfhosted-linkage) (MIT) uses the same
helper-process idea on 1.21.1, built on a dumbpipe fork. It is client-only, needs a separate server agent and
hooks screens with mixins, so porting it to 26.1.2 meant rewriting most of it. This repo shares no code with it.
The stream-copy pattern follows [dumbpipe](https://github.com/n0-computer/dumbpipe) (MIT/Apache-2.0).

## Safety
- **Only the Minecraft port is reachable.** `serve` forwards every stream to one fixed `--target`: the server's
  own listener, from `server-ip` (blank or a wildcard → loopback; a hostname is resolved once at startup). A
  peer can't choose a destination. At startup the helper checks that something answers there.
- **Admission.** The endpoint id is public (it's how peers find the server), but the server forwards nothing
  until a connection's first stream shows the access token (checked in constant time). Wrong token: the
  connection is closed and nothing reaches Minecraft. The token isn't a password for the game either:
  **online-mode and the whitelist still decide who plays**, and the tunnel refuses to start unless
  `online-mode=true`, `white-list=true` and `enforce-whitelist=true` (override `host.allowOpenServer` for test
  servers only).
- **Limits** (`p2pjoin-helper serve --help`):
  - Before admission, direct peers: each IP has its own budget, 12 handshakes/min (burst 4) and 4 pending,
    checked **before** the shared budget (120/min, burst 30; 16 pending). So one IP that keeps knocking spends
    only its own allowance, and everyone else can still get in.
  - Before admission, relayed peers: a separate pool and rate (16 pending, 60/min, burst 20), so a relay flood
    can't starve direct peers or the other way round. The relay tells us which peer id it forwards, so each
    relayed peer id has its own budget too (same numbers as per IP, one budget across all relays), checked
    first. A peer that invents a new id
    for every attempt gets around its own budget, but not the shared relay limits, and gets nothing without
    the token.
  - Every handshake has 10 s to finish and show the token.
  - After admission: 32 peers, 2 connections per peer id; per connection 4 open streams and 30 new per minute
    (burst 10); 48 TCP connections to Minecraft across all peers; a connection idle for 10 minutes is closed.
  - Refusal logs: one line per reason every 10 s, with a count of the rest.
  - Remaining exposure: someone who knows only the endpoint id and controls many IPs (or floods through a
    relay) can still slow down new joins. Players already admitted aren't affected. A self-hosted relay with
    access control ([building.md](building.md#your-own-relay)) is the next step if that ever happens.
- **The code is a bearer secret, kept out of logs and process lists.** The mod never logs a code: it goes only to
  `p2pjoin/join-code.txt`, the singleplayer host's P2P screen (and clipboard) and `/p2pjoin code` output (never the console, which is
  the log). Free text the mod logs (helper lines, error messages) and Minecraft's client lines that log the server
  address ("Connecting to …", "Can't ping …") are redacted where they're written, to `<first 8 of id>….<token
  hidden>`. There's no global log filter (one deadlocked mod loading on a large pack). Another mod logging a code
  it was handed is not covered. The host banner shows only the server's short id and where the code file is. The client passes the
  code to the helper on stdin. Not covered: Minecraft's handshake carries the typed address to the server
  (that's the server the code belongs to), and a code you save with Add Server is stored in `servers.dat` like
  any address (your choice to save it). Nothing else keeps it: the Quick Play log (a launcher's "recently played")
  leaves code joins out, Direct Connection doesn't remember a code as its last address in options.txt, and a
  player report names the server by its redacted form. Join by code's own server entry never holds the code.
- **Blocklists** (Minecraft's AddressCheck) see every name of the server before a helper starts: as typed, the
  canonical code, with `.p2p`, and the endpoint id alone (`<id>` and `<id>.p2p`), which stays the same when the
  token rotates. The remote IPs iroh discovers are not Minecraft addresses; IP blocklists don't apply to them.
- **Join by code** first applies Minecraft's server blocklist to every name of the server (a blocked server
  starts no helper), then reaches the host through the tunnel, which checks the code, then lets Minecraft connect
  over that same connection. So a wrong or old code, or a host that can't be reached, is explained on that screen
  rather than as a bare "connection lost".
- **The player's IP doesn't reach Minecraft.** Tunneled players connect from 127.0.0.1, so IP bans and per-IP
  rules can't see them; ban by name/UUID. `prevent-proxy-connections=true` would reject them (the mod warns).
  Each forward is logged (`P2P peer <id> is connecting to Minecraft from 127.0.0.1:<port>`), and the same port
  appears in Minecraft's login line, so you can tell which peer is which player.
- **The helper executable.** Before **every** start the file is opened, and its owner, permissions and full
  SHA-256 are checked through that open file against the jar's manifest; the process is started while it is
  still held, with the helper's own folder as working directory.
  - The path to it is walked one folder at a time without following links, before anything is created or
    resolved. Any junction or reparse point is refused, and so is any symlink, except on Linux/macOS a root-owned
    one in a root-owned folder (like `/home -> var/home` on Fedora Atomic), which only root can change.
  - Linux/macOS: the folders are 0700 and the player's, and every folder above is theirs or root's and not
    writable by others (sticky /tmp excepted). A copy that fails a check is replaced from the (also
    hash-checked) jar.
  - Windows: the account to trust is the JVM's own (`USERDOMAIN\user`, looked up from the OS), not whoever
    owns the files. `p2pjoin\`, `helpers\`, the version folder and the copy must all be owned by it, and no
    other account may write, add files (a planted DLL), delete or change permissions there. The copy is opened
    without write or delete sharing, so while it's held nobody can change, delete or rename it or any folder
    above it. A copy that fails a check is refused, and the message says which folder to delete; the mod never
    deletes by name on Windows. Not yet run on real Windows machines; see [testing.md](testing.md).
  - `-Dp2pjoin.helper=<path>` skips all of this for development, a JVM-level choice.
- **Secrets** (`server.key`, `access.token`): opened with no-follow and non-blocking, and checked on the open
  file (regular, ours, 0600). The folder must be 0700 and ours, and every folder above it ours or root's and not
  writable by others. Creation is race-free (hard-link publish, so parallel first starts agree on one key).
  Hosting is refused on Windows, where these checks aren't implemented.
- **Clean shutdown and crash reporting.** The helper watches stdin from its first moment and also stops on
  SIGTERM at any time, including startup. The mod closes stdin, then sends SIGTERM, then kills, and waits until
  the process is gone. If the host helper dies on its own, isn't ready within 60 s, sends bad output before it
  is ready, or loses its output pipe, the server logs it, `/p2pjoin status` says FAILED and the code file is
  removed. A code file left by a crashed server is removed at the next start. On the client, a helper that
  exits fails the join at once, without waiting for a timeout.
- **Client side.** At most 4 helper processes at once, counting ones still shutting down. Idle tunnels close
  after 2 minutes, and one handed to Minecraft in the last 15 s is never evicted. "Idle" comes from the helper's
  count of local sockets, which includes sockets still waiting for a dial and is reported in order. Each helper
  serves 16 local sockets at most, dials once at a time, and fails fast during backoff after a failed dial.
  A caller waiting for room looks for its code again on every wake, so one code never gets two helpers, and
  a caller whose code another caller started meanwhile shares that helper.
  `connect` refuses any listen address that isn't loopback.


## What others can see
- **n0's relays** (the fallback when a direct path can't be punched, and the first path of every connection while
  punching happens): both sides' IP addresses and endpoint ids, and when and how much traffic flows. The traffic
  itself is end-to-end encrypted QUIC; the relay can't read it or the access token. Once a direct path works,
  traffic stops going through the relay.
- **n0's discovery** (DNS, so a player can find the server from its endpoint id): the server publishes its
  endpoint id with its relay and addresses, so anyone who knows the id can look them up. The id is the half of the
  code before the dot; it's not secret on its own, but it does lead to the host's IP.
- **The other side**: a direct connection shows each side the other's IP address, as any direct game connection
  does. A player's IP isn't passed on to Minecraft (players appear as 127.0.0.1).
- **Minecraft**: the code is stored in the player's `servers.dat` like any server address, and the handshake
  carries it to the server it belongs to.

## Numbers
Measured 2026-12-05 with 64-byte TCP echo round trips (`bench/rtt.py`), between a Linux desktop behind a double NAT
and a Mac on another ISP:

| Path | p50 | p95 | First byte (connect + 1 RTT) |
|---|---|---|---|
| Direct TCP, loopback | 0.016 ms | 0.021 ms | 1.5 ms |
| Tunnel on one machine (hole-punched, direct after ~1 s) | 0.10 ms | 0.13 ms | ~0.5 s new QUIC conn; 1.6 ms reused |
| Tunnel on one machine, forced relay-only (n0, US east) | 62 ms | 67 ms | 0.5 s |
| **Mac on another ISP → desktop, tunnel (punched direct through the double NAT)** | **48.1 ms** | 127 ms | 0.7 s |
| Same Mac → desktop over a WireGuard VPN, direct (baseline) | 48.2 ms | 129 ms | 0.1 s |

The tunnel adds about 0.08 ms over plain TCP, and over the internet it matches a direct VPN. The relay fallback
costs about two trips to the relay.
