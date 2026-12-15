# Security

## Reporting a vulnerability

Please don't open a public issue for a security problem. Report it privately through GitHub:
**Security > Report a vulnerability** on this repository (a private security advisory). You'll get an answer as
soon as the maintainer can; this is a hobby project, so give it a few days.

Useful to include: the P2P Join version, your OS, what an attacker can do, and how to reproduce it. Never include a
live join code; make a fresh one for the report and rotate it afterwards (`/p2pjoin rotate`).

## What counts

P2P Join opens a way into a Minecraft server from the internet and runs a native helper on players' machines, so
these matter most:

- reaching anything other than the Minecraft port through the tunnel, or reaching it without the join code's token;
- getting past online mode or the whitelist through the tunnel;
- a join code (or its token) showing up in logs, process lists, crash reports or files other than the ones
  [docs/how-it-works.md](docs/how-it-works.md) lists;
- making the mod run a helper other than the one in its jar (swapped files, links, folder permissions);
- crashing or freezing a server, or keeping players out, from the network without the token, beyond the documented
  limits;
- the helper staying alive after the game exits.

Known and documented limits are in the README and [docs/how-it-works.md](docs/how-it-works.md); a report that
shows one is worse than described is welcome.

## Supported versions

Only the latest release gets fixes during the alpha.
