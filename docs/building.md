# Building and developing

Release jars come from CI ([.github/workflows](../.github/workflows)), which builds all six helpers, runs the
tests and builds the jar from a clean checkout. This page is for building and testing your own.

You need Java 25 and a Rust toolchain (stable, edition 2024).

The mod is one source tree built for several Minecraft versions and loaders with
[Stonecutter](https://stonecutter.kikugie.dev): each node, `versions/<minecraft>-<loader>`, makes its own jar, and
`scripts/nodes.sh` lists them (26.1.2 and 26.3 on NeoForge and Fabric, 26.4 on Fabric). Every jar carries the same
six helpers.

## Build
The helpers come from two machines, as in CI: Linux and Windows ones cross-built on Linux, macOS ones on a Mac.
```sh
# On Linux: the four Linux and Windows helpers → natives/<platform>/ + BUILDINFO.json
./scripts/build-helpers.sh linux-x86_64 linux-aarch64 windows-x86_64 windows-aarch64
# On a Mac, from the same commit: the two macOS helpers
./scripts/build-helpers.sh macos-x86_64 macos-aarch64
# Copy the Mac's natives/macos-x86_64 and natives/macos-aarch64 folders (binary + BUILDINFO.json) into natives/,
# then, back on Linux:
./scripts/check-helpers.sh natives    # right formats, no MSVC runtime import, no build-machine folders
./scripts/gen-notices.sh              # only after a Cargo.lock change: licenses/helper-third-party.html
./gradlew build                       # every node's tests and jar:
                                      #   versions/<node>/build/libs/p2pjoin-<version>+<minecraft>-<loader>.jar
./gradlew :26.4-fabric:jar            # one node's jar (likewise :<node>:test)
```
With no platform names, `build-helpers.sh` builds all six and stops at the first macOS one on Linux.
- A jar build fails unless **all six** helpers are present, match their BUILDINFO hash, and were built
  from the current helper source (`source_digest`, which includes `helper/.cargo/config.toml`) and a committed
  tree. Each one is copied first and the copy is checked, and the jar packages exactly that checked output. The
  notices must match the current `Cargo.lock`. The jar carries `natives/manifest.json`,
  `natives/THIRD-PARTY-NOTICES.html`, `META-INF/LICENSE-p2pjoin.txt`, `META-INF/NOTICE-p2pjoin.txt` and
  `META-INF/musl-COPYRIGHT.txt`.
- A test jar without some platforms must be asked for by name, and is named `*-partial.jar`:
  `./gradlew :<node>:jar -PskipPlatforms=macos-x86_64,macos-aarch64`. On a missing platform the mod says so and
  won't run.
- Cross-build tools: rustup targets, `zig` via [mise](https://mise.jdx.dev) (`mise exec zig@0.15`),
  `cargo-zigbuild` (Linux musl), `cargo-xwin` (Windows; ARM64 uses `--cross-compiler clang`, plus pure-Rust
  blake3), `cargo-about --features cli` (notices). macOS links against Apple's SDK frameworks, so build
  `macos-x86_64 macos-aarch64` on a Mac and copy both `natives/macos-*` folders back.
- The helpers link the C runtime statically on Windows (`helper/.cargo/config.toml`), and `build-helpers.sh` maps
  build paths to `/home`, `/cargo` and `/p2pjoin`, so a binary carries no build machine's folders.
  `scripts/check-helpers.sh natives` (or a jar) checks both; CI runs it.

## Tests
```sh
(cd helper && cargo test --locked)    # unit tests, plus end-to-end tests that run the helper binary offline
./gradlew test                        # JUnit on every node (:<node>:test for one): command help, button placement,
                                      # singleplayer wiring, config, executable cache, path walk, ACLs, events,
                                      # lifecycle, pool, policy, redaction
./scripts/test-packaging.sh [node...] # each node's jar refuses missing, altered or stale helpers and stale notices
./scripts/join-test.sh [node...]      # a dev server and a headless client (Xvfb) per node: the client joins by code
```
The helper's end-to-end tests use Unix signals, so on Windows run `cargo test --locked --bins`.

## Dev runs
- Dev runs are per node: `./gradlew :<node>:runServer`, `:<node>:runClient`, and so on. The examples below drop
  the node prefix.
- `./gradlew runServer`: a dev server in the node's run folder. Dev runs are offline mode, so set
  `host.allowOpenServer = true` in its `config/p2pjoin-common.toml` (NeoForge; edit it after the first start, as
  NeoForge rewrites the file on load) or `config/p2pjoin-common.properties` (Fabric). `bench/rcon.py` sends
  commands if you turn RCON on in `server.properties`.
- `./gradlew runClient [-PquickWorld=<save>] [-PjoinCode=<code>]`, and a second client with its own folder and
  name, `./gradlew runClient2 -PjoinCode=<code>`. `-PjoinCode` puts the code on the command line: dev only. Set
  `onboardAccessibility:false` in `run/client/options.txt` first, or the client waits on the welcome screen.
- The dev clients have offline accounts, so `runClient` sets `p2pjoin.dev.offlineWorld`, which switches a world
  it opens to P2P to offline mode (ignored in production). The policy still needs `host.allowOpenServer=true` in
  that client's config. It also sets `p2pjoin.dev.crashHook`: `touch run/client/p2pjoin-dev-crash` crashes the
  integrated server's next tick, to test crash cleanup. Neither hook is registered in production.
- Dev runs read whichever helpers are current from `build/natives-staged` (`-Dp2pjoin.nativesDir`, still
  hash-checked) and skip the rest, with a warning.

## Standalone CLI
```sh
helper/target/release/p2pjoin-helper serve --target 127.0.0.1:25565 --key-file p2pjoin/server.key
helper/target/release/p2pjoin-helper serve --target 127.0.0.1:25565 --ephemeral   # in-memory key and token, new code each run
helper/target/release/p2pjoin-helper connect '<code>' --listen 127.0.0.1:25570   # then join localhost:25570
```
`connect -` reads the code from stdin's first line instead. `--relay-only` (testing) disables direct paths.
`--relay <url>` uses your own relay. Use a real path for the key folder (see the known limits in the README).

## Your own relay
Untested so far; an easier, documented self-hosted option is planned. What it takes today:
- `cargo install iroh-relay --features server` (the same 1.x line as the helper), then
  `iroh-relay --config-path relay.toml`.
- It needs HTTPS (a certificate for your relay's domain: `cert_mode = "LetsEncrypt"`, or Manual behind a reverse
  proxy with TLS passthrough) and UDP 7842 open for QUIC address discovery (`enable_quic_addr_discovery = true`).
- Access control: the relay supports `access` modes (allowlist or denylist of endpoint ids, an HTTP callback, or
  `shared_token`). Client ids are random per launch, so an allowlist doesn't fit, and the helper doesn't send a
  `shared_token` yet.
- Point everyone at it with `relayUrl = "https://relay.example.net./"` in `config/p2pjoin-common.toml` (NeoForge)
  or `relayUrl=https://relay.example.net./` in `config/p2pjoin-common.properties` (Fabric), on the server and every
  player. Server and players must use the same relay.
- `relayUrl` replaces only the relay. Finding the server from its id still goes through n0's discovery (DNS), so
  n0 still sees the server's id with its relay and addresses, and joins still need n0's discovery to be up.
