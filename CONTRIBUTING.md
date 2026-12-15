# Contributing to P2P Join

Thanks for helping. P2P Join is in alpha, so the most useful thing right now is reports from real networks, OSes
and launchers: did it connect, was it direct or relayed, and what went wrong.

## Reporting bugs

Use the [issue templates](https://github.com/martipops/p2pjoin/issues/new/choose). Please include:

- the P2P Join version, your OS and launcher, and the modpack if any;
- whether you were hosting a server, hosting a singleplayer world, or joining;
- what you did, what you expected and what happened;
- the `p2pjoin` / `P2P` lines from `logs/latest.log`.

**Never post a join code.** The mod's log lines show only `<first 8 of the id>….<token hidden>`, but check
anything else you paste (screenshots of the server list, `servers.dat`, chat). If a code got out, run
`/p2pjoin rotate`.

Security problems go privately through [SECURITY.md](SECURITY.md), not issues.

## Pull requests

1. Open an issue first for anything bigger than a small fix, so we can agree on the approach.
2. Fork, branch from `main`, keep one logical change per commit, and write short commit subjects (under 72
   characters) with a body for the details.
3. Run the tests (see [docs/building.md](docs/building.md)): `./gradlew test` for the mod on every version and
   loader, and `cd helper && cargo test --locked` for the helper. CI runs both, builds all six helpers and every
   jar on every pull request.
4. Open the pull request against `main` and fill in the template.

### Ground rules for the code

- **The join code is a secret.** Never log it, put it on a command line, or write it anywhere new. Anything new
  the mod logs that could hold an address goes through `LogSafe`.
- **The helper forwards to one fixed target.** A peer must never choose where its streams go.
- **Loader code stays in its folder** (`src/neoforge`, `src/fabric`); shared code goes through `Platform`, and
  version differences through Stonecutter comments. Check every node builds.
- **Pure logic goes in the `core` package** (`net.martipops.p2pjoin.core`, no Minecraft classes), so plain JUnit
  tests it.
- **Helper dependencies** must be under a permissive license on the `helper/about.toml` list; rerun
  `scripts/gen-notices.sh` after any `Cargo.lock` change (the jar build checks it).
- **Named constants** over magic numbers, and comments that say why.

## Code of conduct

Be decent: [CODE_OF_CONDUCT.md](CODE_OF_CONDUCT.md).

## License

By contributing you agree that your contribution is licensed under GPL-3.0-only, this repository's
[LICENSE](LICENSE). Code copied from elsewhere must have a license compatible with it; say where it came from in the
pull request.
