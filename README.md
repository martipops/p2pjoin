<div align="center">

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/assets/banner-dark.png">
  <source media="(prefers-color-scheme: light)" srcset="docs/assets/banner-light.png">
  <img alt="P2P Join" src="docs/assets/banner-dark.png" width="820">
</picture>

<p>
  <a href="https://github.com/martipops/p2pjoin/actions/workflows/ci.yml"><img alt="CI" src="https://img.shields.io/github/actions/workflow/status/martipops/p2pjoin/ci.yml?branch=main&label=CI"></a>
  <a href="https://github.com/martipops/p2pjoin/releases"><img alt="Release" src="https://img.shields.io/github/v/release/martipops/p2pjoin?include_prereleases&label=release"></a>
  <img alt="Status: alpha" src="https://img.shields.io/badge/status-alpha-f0a020">
  <img alt="Minecraft 26.1.2 to 26.4" src="https://img.shields.io/badge/Minecraft-26.1.2%20%E2%80%93%2026.4-5fa83a">
  <img alt="NeoForge and Fabric" src="https://img.shields.io/badge/loaders-NeoForge%20%C2%B7%20Fabric-2a3a5c">
  <a href="LICENSE"><img alt="License: GPL-3.0-only" src="https://img.shields.io/badge/license-GPL--3.0--only-blue"></a>
  <!-- Modrinth, once the project exists:
  <a href="https://modrinth.com/mod/p2pjoin"><img alt="Modrinth" src="https://img.shields.io/modrinth/dt/p2pjoin?label=Modrinth"></a>
  -->
</p>

<p>
  <a href="#install">Install</a> ·
  <a href="#host-a-singleplayer-world">Host a world</a> ·
  <a href="#host-a-server">Host a server</a> ·
  <a href="#join">Join</a> ·
  <a href="#how-it-compares">Compare</a> ·
  <a href="#security-and-privacy">Security and privacy</a> ·
  <a href="#faq">FAQ</a> ·
  <a href="#known-limits">Known limits</a>
</p>

</div>

P2P Join lets your friends join your Minecraft server, or your singleplayer world, with a **join code** instead of
an IP address. No port forwarding, no VPN, no accounts.

The host gets a code. Friends paste it into Multiplayer as the server address and join. Under the hood the two
computers connect directly to each other by punching through both routers ([QUIC hole punching with
iroh](https://iroh.computer)). When that isn't possible, the connection goes through a relay instead, still
encrypted end to end.

> [!WARNING]
> **Alpha.** It works across networks, but it has only been tried on a few setups so far: see
> [what hasn't been tested](#what-hasnt-been-tested). Expect rough edges, and use a test server before your real
> one.

## Install

| Minecraft | NeoForge | Fabric |
|---|:---:|:---:|
| 26.4 | (not yet) | ✓ |
| 26.3 | ✓ (26.3.0.119+) | ✓ |
| 26.1.2 | ✓ (26.1.2.130+) | ✓ |

- Java 25 (what these versions ship with). Fabric needs [Fabric API](https://modrinth.com/mod/fabric-api) and
  Fabric Loader 0.20.1 or newer.
- Download the jar for your Minecraft version and loader from
  [Releases](https://github.com/martipops/p2pjoin/releases), `p2pjoin-<version>+<minecraft>-<loader>.jar`, and put
  it in `mods/`: on the server (or the hosting player), and on every player who joins by code.
- Each jar works on Windows, macOS and Linux, x64 and ARM64: it carries the small network helper for all six.

Players without the mod can still join the server any other way (IP, LAN, a VPN). The mod doesn't change
gameplay, so the server list doesn't flag a mismatch.

## Host a singleplayer world

1. Open your world, press Esc, and click **Open to P2P** (next to Open to LAN on 26.1.2, next to World Options on
   26.3 and later).
2. The **P2P** screen opens. After a few seconds it shows your join code. Press **Copy code** and send it to the
   friends you want in, privately.
3. Each friend who joins shows up on the P2P screen (Esc → **P2P…**) with how they're connected: *direct*, or
   *relayed* (works, but slower). A toast tells you when someone joins.

A world has no whitelist, so **the code is the only gate**: anyone who has it can join while the world is open
(with their real Minecraft account). You get a new code every time you open the world, and **Close to P2P** or
closing the world makes the old one stop working. Streaming? **Hide code (streaming)** keeps the code off the
screen; Copy still works, and the setting is remembered. The code never shows in chat or the log. Guests don't get
commands; you don't need cheats for the `/p2pjoin` ones. It works on Windows, macOS and Linux.

## Host a server

1. Your `server.properties` needs `online-mode=true`, `white-list=true` and `enforce-whitelist=true`. The tunnel
   won't start without them, because the code only gets people to the door: **online mode and the whitelist still
   decide who plays**. Whitelist your friends.
2. Start the server (Linux or macOS; hosting a dedicated server from Windows isn't supported yet). The console
   says where to find the code; the code itself is never written to the log.
3. Get the code: `/p2pjoin code` in game (click to copy), over RCON, or from `p2pjoin/join-code.txt` in the
   server folder.
4. Send it to your friends privately (a DM, not a public channel). It stays the same across restarts until you
   run `/p2pjoin rotate`.

When a player joins or leaves by code, the console prints one status line, such as
`P2P: ready · 2 players by code (1 direct, 1 relayed)`. `/p2pjoin status` prints the same line.

## Join

Multiplayer → **Join by code** (top right) → paste the code → Join. Extra spaces, line breaks and words around the
code are fine, and the screen checks it as you paste. If joining fails, it says why and what to do, for example
"That code doesn't work any more. Ask your friend for a new one." The code also works as a normal server address
in Add Server or Direct Connection, and the server list shows the MOTD and ping through the same tunnel.

## How it compares

There are plenty of good ways to play together. Here's where P2P Join fits, going by each project's own docs
(December 2026).

| | What friends install | Accounts | Where the game traffic goes | What you can host | Source |
|---|---|---|---|---|---|
| **P2P Join** | This mod | None | Straight between host and player when hole punching works, otherwise through n0's relay (encrypted end to end) | Dedicated servers and singleplayer worlds (NeoForge and Fabric, 26.1.2 to 26.4) | GPL-3.0 |
| [e4mc](https://modrinth.com/mod/e4mc) | Nothing (vanilla clients work) | None mentioned | Through e4mc's tunnel ("a reverse tunneling reverse proxy") | A world opened to LAN | MIT, relay code too |
| [World Host](https://github.com/Gaming32/world-host) | The mod, for its friends system; others can use a proxy address | None mentioned | Direct if your router allows UPnP, otherwise its proxy | Singleplayer worlds | MIT |
| [Essential](https://essential.gg/wiki/start-hosting) | Essential (you join through its menus) | Minecraft account; invites through Essential | Peer to peer using ICE and TURN | Singleplayer worlds, up to 8 players at once | Source available, not open source |
| [playit.gg](https://playit.gg) | Nothing | playit account for the host | Through playit's network | Any server (worlds with a companion mod) | Agent BSD-2-Clause |
| [ngrok](https://ngrok.com/docs/tcp/) | Nothing | ngrok account; TCP on the free plan needs card verification | Through ngrok's servers | Any server | |
| Port forwarding | Nothing | None | Direct | Any server | |
| [Tailscale](https://tailscale.com/kb/1151/what-is-tailscale) | Tailscale, signed in | Tailscale account for everyone | Direct when possible, otherwise its DERP relays (encrypted) | Anything on the shared machine | |

**What P2P Join does well**
- **No accounts and no extra app.** Players add one mod, paste a code, and join. Nothing to sign up for, on
  either side.
- **Direct when it can be.** When hole punching works, the connection goes straight between the two computers,
  so the ping is the ping of the direct path. In our test, a player on another ISP got 48 ms through P2P Join, the same as over a
  direct VPN link between the same two computers; adding a relay hop on the way costs more. Details in
  [docs/how-it-works.md](docs/how-it-works.md#numbers).
- **Still works when it can't punch through**, over a relay that can't read the traffic.
- **Servers and singleplayer.** A dedicated server keeps one code across restarts and checks the whitelist; a
  singleplayer world gets a fresh code each time you open it.
- **No ports to open** on your router, and no router access needed.
- **Open source**, GPL-3.0, helper included.

**Where others are better**
- **Vanilla friends.** e4mc, playit.gg, ngrok and port forwarding need nothing on the joining side, and World
  Host has a proxy address for players without the mod. With P2P Join, every player needs the mod.
- **Versions and loaders.** e4mc, Essential and World Host cover many older Minecraft versions, and Forge or
  Quilt. P2P Join starts at 26.1.2, on NeoForge and Fabric.
- **Relay service.** playit.gg, ngrok and Tailscale run their relay networks as their product. P2P Join's
  fallback is n0's free public relays, meant for development and testing, with no uptime promise (see
  [Known limits](#known-limits)).
- **More than Minecraft.** Tailscale connects whole machines, for any game or service, and keeps working after
  you close the game.
- **Friends lists and invites.** Essential and World Host have them built in; P2P Join has a code you send
  yourself.

## Commands

| Command | What it does | Who |
|---|---|---|
| `/p2pjoin` or `/p2pjoin help` | Lists the commands | Anyone |
| `/p2pjoin status` | Is P2P up, and who joined by code (direct or relayed) | Server ops (level 2+) · the world's host |
| `/p2pjoin code` | The join code: click to copy in game, plain text over RCON | Server ops (level 3+) · the world's host |
| `/p2pjoin rotate` | A new code; the old one stops working and players who came in with it are disconnected | Server owners (level 4) · the world's host |
| `/p2pjoin stop` | Closes the world to P2P | The world's host |

The server console counts as an op; on the console `/p2pjoin code` points to the code file instead of printing
the code, because the console is logged. In singleplayer, `/p2pjoin code` points to the P2P screen: the code is
never put in chat.

## Settings

`config/p2pjoin-common.toml` on NeoForge (it rewrites the file on first load, so edit it after the first start),
`config/p2pjoin-common.properties` on Fabric. Same keys on both:

| Setting | Default | |
|---|---|---|
| `host.enabled` | `true` | Dedicated server: open the tunnel on start |
| `host.maxConnections` | `32` | Players admitted through the tunnel at once |
| `host.udpPort` | `0` | UDP port for the tunnel (0 = random each start); the code doesn't depend on it |
| `relayUrl` | empty | Your own relay instead of n0's public ones; must be the same on the server and every player. Discovery still uses n0 |
| `host.allowOpenServer` | `false` | Start even without online mode or an enforced whitelist. Testing only |

Client settings (the hide-code toggle and which one-time hints you've seen) are in
`config/p2pjoin-client.properties`. Nothing secret is stored there.

## Security and privacy

- **Treat the code like a key.** Anyone with it can reach your server's port; on a server the whitelist still
  decides who plays, on a singleplayer world the code is all there is. If it leaks, `/p2pjoin rotate`.
- **Only the Minecraft port is reachable.** The tunnel forwards to your server and nothing else, and nothing at
  all until a connection shows the code's secret part. Limits on handshakes, connections and streams keep people
  without the code from tying up the server.
- **What the relay sees:** both sides' IP addresses and how much traffic flows, never the content (it's encrypted
  end to end). Once a direct path is punched, traffic stops going through it.
- **What discovery publishes:** the first half of the code (before the dot) is your server's public id; n0's
  discovery service maps it to your relay and addresses so players can find you. The second half is the secret.
- **Where the code is kept:** the code file on a server, the host's P2P screen and clipboard, and nowhere in the
  log. A code you save with Add Server is stored in `servers.dat` like any address; Join by code never saves it.
  Minecraft's Quick Play log, the last Direct Connection address in `options.txt` and player reports never get
  a code.
- **Players' IPs** aren't visible to Minecraft: everyone who joins by code appears as 127.0.0.1, so IP bans don't
  apply. Ban by name. The log notes which tunnel peer became which player.
- **The helper.** The mod runs a small helper program from the jar, copied to your user cache folder (not the
  game folder), checked against the jar's own hash before every start, and stopped when the game exits.

Details, including what the mod does to keep the code out of logs: [docs/how-it-works.md](docs/how-it-works.md).
To report a security problem privately: [SECURITY.md](SECURITY.md).

## FAQ

**Do my friends need the mod?** Yes, to join by code. Without it they can still join any other way you offer.

**Does it work through CGNAT, a phone hotspot or a strict firewall?** Usually, through the relay, with more
latency. The host's P2P screen (or `/p2pjoin status` on a server) says whether each player is direct or relayed.

**Is it slower than a normal connection?** When direct, no: the tunnel adds well under a millisecond. On the relay
it adds the trip to the relay and back. Numbers are in [docs/how-it-works.md](docs/how-it-works.md#numbers).

**Does it work with modpacks?** It's a single mod with no gameplay changes, so it should; it hasn't been tried on
a large pack yet. Everyone still needs the same pack.

**Why a separate helper program?** If the networking code ever crashed, it would take only the helper down, not
your server. See [docs/how-it-works.md](docs/how-it-works.md).

**Which versions and loaders?** Minecraft 26.1.2 and 26.3 on NeoForge and Fabric, and 26.4 on Fabric (no stable
NeoForge 26.4 yet).

**My antivirus flagged the helper.** It's unsigned. Please open an issue with the antivirus name, so we can look
into signing.

## Known limits

- **Alpha, on n0's public relays.** When a direct path can't be made, and to find the server at all, P2P Join
  uses n0's free public relay and discovery servers. n0 runs them for development and testing, with shared rate
  limits and no uptime promise, so busy or relayed games may be slow or fail at times. You can already point
  `relayUrl` at your own iroh relay ([docs/building.md](docs/building.md#your-own-relay), untested; finding the
  server still uses n0's discovery); an easier self-hosted relay option comes later.
- **Hosting a dedicated server from Windows** isn't supported. Hosting a singleplayer world from Windows is.
- **Windows hasn't been run for real yet.** The Windows-specific code (folder permissions, file locks) is
  reviewed and unit-tested, but not yet run on a real Windows machine. On Windows the folders above the helper
  cache (`%LOCALAPPDATA%` and up) are checked but not held, so another account that could already change your
  profile folders could redirect the helper in a narrow window; by default only you, SYSTEM and administrators
  can.
- **People who know your server's public id** (not the code) and control many IPs can slow down new joins up to
  the shared limits. They can't reach Minecraft, and players already in aren't affected.
- **IP bans don't apply** to players who join by code (see above).
- **A code you save with Add Server** is stored in your `servers.dat` like any address. Join by code never saves
  it.
- **Singleplayer:** a world stays published on 127.0.0.1 after `/p2pjoin stop`; only programs on your own
  computer can reach it. (On 26.3 and later, turning multiplayer off in World Options unpublishes the world and
  closes the tunnel too.) If you open the world to LAN first, LAN players can join too.
- **Old helper versions** stay in the cache folder (about 9 MB each) until you delete them.
- **The jar is about 24 MB**, because it carries helpers for six platforms.

## What hasn't been tested

Tested: the mod in development runs (server and two-client singleplayer hosting, whitelist refusals, rotate,
clean stops and crashes, no code in any log) and a production NeoForge server (an earlier build); the helper across two ISPs,
punched direct through a double NAT. Not yet: Windows and macOS clients through real launchers, macOS
Gatekeeper, players behind symmetric NAT, large modpacks, and the server-list ping screen. If you try one of
those, [docs/testing.md](docs/testing.md) has the checks, and an issue with the result helps a lot.

## Building and contributing

[docs/building.md](docs/building.md) covers building the helpers and the jar, tests and dev runs;
[CONTRIBUTING.md](CONTRIBUTING.md) covers pull requests. Changes are listed in [CHANGELOG.md](CHANGELOG.md).

## License

[GPL-3.0-only](LICENSE). The bundled helpers include third-party code under permissive licenses: [NOTICE](NOTICE)
and [licenses/](licenses/). P2P Join builds on [iroh](https://github.com/n0-computer/iroh) by n0. It isn't
affiliated with Mojang, Microsoft, NeoForge or n0.
