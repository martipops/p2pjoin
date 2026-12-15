# Changelog

Notable changes per release. The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/); versions
follow [semantic versioning](https://semver.org/). The release workflow copies a version's section into its GitHub
release.

## [Unreleased]

## [0.1.0] - alpha

First public alpha.

### Added
- Join a server or singleplayer world by a join code: no port forwarding, no account, no VPN.
- Minecraft 26.1.2 and 26.3 on NeoForge and Fabric, 26.4 on Fabric: one jar per version and loader.
- QUIC hole punching through iroh, with a relay fallback when a direct path can't be made.
- Dedicated server: a join code on start, `/p2pjoin code`, `status`, `rotate` and `help`.
- Singleplayer: **Open to P2P** in the pause menu, a new code each time, host commands without cheats.
- Players paste the code as the server address; the server list ping works through the tunnel too.
- Online mode and the whitelist still decide who plays; the tunnel won't start on an open server.
- The code is kept out of logs and process lists, and `/p2pjoin rotate` locks out an old one.
- Rate limits and caps before and after admission, so people without the code can't reach Minecraft.
- One jar for every platform: helpers for Linux, Windows and macOS, x64 and ARM64, each hash-checked before it runs.

[Unreleased]: https://github.com/martipops/p2pjoin/compare/v0.1.0...HEAD
[0.1.0]: https://github.com/martipops/p2pjoin/releases/tag/v0.1.0
