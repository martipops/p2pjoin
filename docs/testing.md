# Testing checklist

What a single machine can't prove: a second network, other OSes, real launchers, real modpacks. If you try P2P
Join on a setup that isn't covered yet (see "What hasn't been tested" in the README), these are the checks worth
doing, and the results are worth an issue, working or not.

## Before (host)
- [ ] Use a **test server** first, not your real one. Any supported version and loader works (see the README);
      put the matching P2P Join jar in `mods/` (on Fabric, with Fabric API).
- [ ] `server.properties`: `online-mode=true`, `white-list=true`, `enforce-whitelist=true`,
      `prevent-proxy-connections=false` (the default). Whitelist the player. The tunnel refuses to start
      without the first three; the log says why.
- [ ] Start it on Linux or macOS (hosting from Windows is refused). `/p2pjoin status` says READY. Get the
      77-character code (`<52 chars>.<24 chars>`) from `p2pjoin/join-code.txt`, with `/p2pjoin code` in game
      (click to copy) or over RCON. The log banner only says it's ready; the code is never in the log.
- [ ] Send the player the jar and the code privately (DM, not a public channel). It lets them reach the port;
      the whitelist still decides who plays.

## Player
- [ ] Put the matching jar in the instance's `mods/` (same Minecraft version as the server, and its pack).
- [ ] Multiplayer → **Join by code** → paste the whole code → Join. (Also try Add Server with the code as the
      address: the server list should show it.)
- [ ] The server list shows the MOTD and a ping in green bars (not "Can't resolve hostname").
- [ ] **Windows:** no black console window pops up when the list pings or you join.
- [ ] **macOS:** no "p2pjoin-helper can't be opened / unidentified developer" dialog. If one appears, note which
      launcher you use (Prism, CurseForge, FTB App, official).
- [ ] The helper was unpacked to your own folder, not the game folder: `~/Library/Caches/p2pjoin/helpers/`
      (macOS), `~/.cache/p2pjoin/helpers/` (Linux), `%LOCALAPPDATA%\p2pjoin\helpers\` (Windows: its
      Security tab should list only you).
- [ ] Your `logs/latest.log` has no full code: search for the part after the dot; you should only find
      `….<token hidden>`.
- [ ] **Windows ACL check (needs a second Windows account, once):**
  - [ ] As an admin, give a second, standard account Full Control on `%LOCALAPPDATA%\p2pjoin` (yours).
  - [ ] Start the game and join. Expected: the mod refuses (`… can be changed by other accounts`), because
        `p2pjoin` itself now lets another account in. Note the exact log line.
  - [ ] Undo the change, delete `%LOCALAPPDATA%\p2pjoin`, start again: it should work, and
        `p2pjoin\helpers\<version>` must list only you.
  - [ ] Undo the permission change.
- [ ] Join. You spawn in.
- [ ] Play 10+ minutes: walk, break blocks, open chests. Note any rubber-banding.
- [ ] F3: compare the ping to what you see on other servers.
- [ ] Quit to the title screen, join again (should take < 1 s the second time), then close the game completely.
- [ ] Send the host your `logs/latest.log` (search for `p2pjoin`).

## Host, during and after
- [ ] Log shows `P2P peer <id> admitted` then `is now direct`. If it stays `relay`, the player's NAT can't be
      punched (phone hotspot, CGNAT, strict firewall). It still works, just slower.
- [ ] Note the `rtt` in `P2P peer ... is now direct (rtt N ms)`.
- [ ] **Login check with real accounts (online mode), before using the mod on the real server:**
  - [ ] A whitelisted account joins through the code.
  - [ ] An account that is NOT whitelisted, using the right code, is refused with "You are not white-listed".
        (Tested in offline dev mode; it still needs a real-account check.)
- [ ] Each join logs `P2P peer <id> is connecting to Minecraft from 127.0.0.1:<port>`, and the same port shows
      in the login line. That is how you tell players apart; their real IP isn't visible to Minecraft.
- [ ] `/p2pjoin rotate`: the player's saved server stops working; with the new code it works again.
- [ ] Stop the server with `stop`: the log shows `Stopping the P2P tunnel` then `helper stopped (exit 0)`, and no
      `p2pjoin-helper` process stays running (`ps aux | grep p2pjoin-helper`).
- [ ] Restart: the code is the same (until a rotate).

## Singleplayer host (once the server test works)
- [ ] Host (any OS, including Windows): open a singleplayer world → Esc → **Open to P2P**. The P2P screen shows
      the code after a few seconds; **Copy code** and DM it. **Hide code (streaming)** hides it, Copy still works.
- [ ] Player: Multiplayer → **Join by code** → paste → Join. Both accounts are real (online mode). The host's P2P
      screen lists them as direct or relayed, and a toast says they joined.
- [ ] Player: paste a wrong or old code: the Join by code screen says what's wrong in plain words.
- [ ] Host: `/p2pjoin status` says READY; `/p2pjoin rotate` gives a new code and the player's old one stops
      working; `/p2pjoin stop` disconnects them.
- [ ] Host: Save and Quit. The player is disconnected, and no `p2pjoin-helper` process is left on the host.
- [ ] Windows host: note any firewall or antivirus prompt when the world opens.

## Known limits to watch for
- A player behind a symmetric NAT (or both sides behind hard NATs) ends up relayed through n0. Expect roughly
  (host→relay + relay→player) of extra latency. If that is common for you, see [building.md](building.md#your-own-relay).
- n0's public relays and DNS discovery are a free service with no SLA. If they're down, new direct joins can
  still fail, because discovery runs through them.
- Antivirus may flag the unsigned helper on Windows. Note which one if it does.
