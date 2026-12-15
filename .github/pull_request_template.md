## What and why

<!-- What this changes and why. Link the issue: "Fixes #123". -->

## How it was checked

<!-- Tests run, and what you tried in game: server or singleplayer host, OSes, direct or relayed. -->

- [ ] `./gradlew test` passes (every version and loader)
- [ ] `cd helper && cargo test --locked` passes (helper changes)
- [ ] Helper dependency changes: `scripts/gen-notices.sh` rerun, licenses/helper-third-party.html committed
- [ ] No join code, key, token, log or IP address in the change, the tests or the description
- [ ] CHANGELOG.md: a line under Unreleased for anything players notice
