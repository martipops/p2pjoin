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
  <img alt="Minecraft 26.1.2" src="https://img.shields.io/badge/Minecraft-26.1.2-5fa83a">
  <img alt="NeoForge" src="https://img.shields.io/badge/loader-NeoForge-2a3a5c">
  <a href="LICENSE"><img alt="License: GPL-3.0-only" src="https://img.shields.io/badge/license-GPL--3.0--only-blue"></a>
  <!-- Modrinth, once the project exists:
  <a href="https://modrinth.com/mod/p2pjoin"><img alt="Modrinth" src="https://img.shields.io/modrinth/dt/p2pjoin?label=Modrinth"></a>
  -->
</p>

<p>
  <a href="#install">Install</a> ·
  <a href="#host-a-server">Host a server</a> ·
  <a href="#host-a-singleplayer-world">Host a world</a> ·
  <a href="#join">Join</a> ·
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

- Minecraft **26.1.2** with **NeoForge 26.1.2.130** or newer, and Java 25 (what 26.1.2 ships with).
- Download `p2pjoin-<version>+26.1.2-neoforge.jar` from [Releases](https://github.com/martipops/p2pjoin/releases)
  and put it in `mods/`: on the server (or the hosting player), and on every player who joins by code.
- One jar for everyone: it carries the small network helper for Windows, macOS and Linux, on x64 and ARM64.

Players without the mod can still join the server any other way (IP, LAN, a VPN). The mod doesn't change
gameplay, so the server list doesn't flag a mismatch.

## Host a server

1. Your `server.properties` needs `online-mode=true`, `white-list=true` and `enforce-whitelist=true`. The tunnel
   won't start without them, because the code only gets people to the door: **online mode and the whitelist still
   decide who plays**. Whitelist your friends.
2. Start the server (Linux or macOS; hosting a dedicated server from Windows isn't supported yet). The log says
   when the tunnel is ready.
3. Get the code: `/p2pjoin code` in game (click to copy), over RCON, or from `p2pjoin/join-code.txt` in the
   server folder. The code is never written to the log.
4. Send it to your friends privately (a DM, not a public channel). It stays the same across restarts until you
   run `/p2pjoin rotate`.

## Host a singleplayer world

1. Open your world, press Esc, and click **Open to P2P** (next to Open to LAN).
2. The code appears in chat as a click-to-copy link; the button now reads **Copy P2P code**.
3. Send it to your friends privately. It works on Windows, macOS and Linux.

A world has no whitelist, so **the code is the only gate**: anyone who has it can join while the world is open
(with their real Minecraft account). You get a new code every time you open the world, `/p2pjoin rotate` replaces
it, and `/p2pjoin stop` or closing the world ends it. Guests don't get commands; you don't need cheats for the
`/p2pjoin` ones.

## Join

Multiplayer → **Add Server** (or Direct Connection) → paste the whole code, dot included, as the **Server
Address** → Join. The server list shows the MOTD and ping through the same tunnel. The second join is faster.

## Commands

| Command | What it does | Who |
|---|---|---|
| `/p2pjoin` or `/p2pjoin help` | Lists the commands | Anyone |
| `/p2pjoin status` | Is the tunnel READY, starting or FAILED, and why | Server ops (level 2+) · the world's host |
| `/p2pjoin code` | The join code: click to copy in game, plain text over RCON | Server ops (level 3+) · the world's host |
| `/p2pjoin rotate` | A new code; the old one stops working and players who came in with it are disconnected | Server owners (level 4) · the world's host |
| `/p2pjoin stop` | Closes the world to P2P | The world's host |

The server console counts as an op; on the console `/p2pjoin code` points to the code file instead of printing
the code, because the console is logged.

## Settings

`config/p2pjoin-common.toml` (NeoForge rewrites it on first load, so edit it after the first start):

| Setting | Default | |
|---|---|---|
| `host.enabled` | `true` | Dedicated server: open the tunnel on start |
| `host.maxConnections` | `32` | Players admitted through the tunnel at once |
| `host.udpPort` | `0` | UDP port for the tunnel (0 = random each start); the code doesn't depend on it |
| `relayUrl` | empty | Your own relay instead of n0's public ones; must be the same on the server and every player. Discovery still uses n0 |
| `host.allowOpenServer` | `false` | Start even without online mode or an enforced whitelist. Testing only |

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
- **Players' IPs** aren't visible to Minecraft: everyone who joins by code appears as 127.0.0.1, so IP bans don't
  apply. Ban by name. The log notes which tunnel peer became which player.
- **The helper.** The mod runs a small helper program from the jar, copied to your user cache folder (not the
  game folder), checked against the jar's own hash before every start, and stopped when the game exits.

Details, including what the mod does to keep the code out of logs: [docs/how-it-works.md](docs/how-it-works.md).
To report a security problem privately: [SECURITY.md](SECURITY.md).

## FAQ

**Do my friends need the mod?** Yes, to join by code. Without it they can still join any other way you offer.

**Does it work through CGNAT, a phone hotspot or a strict firewall?** Usually, through the relay, with more
latency. The log on the host says whether each player is `direct` or on the `relay`.

**Is it slower than a normal connection?** When direct, no: the tunnel adds well under a millisecond. On the relay
it adds the trip to the relay and back. Numbers are in [docs/how-it-works.md](docs/how-it-works.md#numbers).

**Does it work with modpacks?** It's a single mod with no gameplay changes, so it should; it hasn't been tried on
a large pack yet. Everyone still needs the same pack.

**Why a separate helper program?** If the networking code ever crashed, it would take only the helper down, not
your server. See [docs/how-it-works.md](docs/how-it-works.md).

**Fabric? Other versions?** Not yet: NeoForge 26.1.2 only for now.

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
- **The code is stored where Minecraft keeps addresses:** a player's `servers.dat`.
- **Singleplayer:** a world stays published on 127.0.0.1 after `/p2pjoin stop` (Minecraft can't unpublish; only
  programs on your own computer can reach it). If you Open to LAN first, LAN players can join too.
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
