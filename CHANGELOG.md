# Changelog

Notable changes per release. The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/); versions
follow [semantic versioning](https://semver.org/). The release workflow copies a version's section into its GitHub
release.

## [Unreleased]

### Added
- A P2P screen for the host (pause menu > Open to P2P, then P2P…): the code shown large with Copy, what to send friends, and who joined by code, direct or relayed, with ping. Close to P2P ends it.
- Hide code (streaming), remembered between sessions.
- Multiplayer > Join by code: paste the code (spaces, line breaks and words around it are fine), with a live check; joining failures are explained in plain words with what to do.
- Toasts for P2P news instead of chat lines, and one-time hints for hosting and joining.
- Server console: one status line when a player joins or leaves by code; /p2pjoin status names who joined.

### Changed
- /p2pjoin help is a few short lines.
- In singleplayer the code is never put in chat; /p2pjoin code points to the P2P screen.

### Security
- A join code is never written to the Quick Play log, to options.txt (Direct Connection's last address) or into a player report.
- Join by code applies Minecraft's server blocklist before contacting the host.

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
- Each jar runs on Windows, macOS and Linux, x64 and ARM64: it carries all six helpers, each hash-checked before it runs.

[Unreleased]: https://github.com/martipops/p2pjoin/compare/v0.1.0...HEAD
[0.1.0]: https://github.com/martipops/p2pjoin/releases/tag/v0.1.0
