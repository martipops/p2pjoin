#!/usr/bin/env bash
# Cross-build p2pjoin-helper for every platform the jar supports, into natives/<platform>/.
# Each platform folder gets BUILDINFO.json: target, sha256, size, the helper source digest and the
# commit. `./gradlew jar` refuses to package a platform that is missing, altered or stale.
#
# Needs: rustup targets, zig (mise), cargo-zigbuild, cargo-xwin. Pass platform names to build only some.
# macOS links against Apple's SDK frameworks, so build those two ON a Mac (this script uses plain cargo
# there); from Linux they fail with "unable to find framework 'Security'". Copy the resulting
# natives/macos-* folders (binary + BUILDINFO.json) back.
set -euo pipefail
cd "$(dirname "$0")/.."
OUT=natives
ALL=(linux-x86_64 linux-aarch64 windows-x86_64 windows-aarch64 macos-x86_64 macos-aarch64)
WANT=("${@:-${ALL[@]}}")
ZIG="mise exec zig@0.15 --"

. scripts/natives-lib.sh

build() {
  local plat=$1 target tool exe=p2pjoin-helper
  case $plat in
    linux-x86_64)    target=x86_64-unknown-linux-musl;  tool=zig ;;
    linux-aarch64)   target=aarch64-unknown-linux-musl; tool=zig ;;
    macos-x86_64)    target=x86_64-apple-darwin;        tool=mac ;;
    macos-aarch64)   target=aarch64-apple-darwin;       tool=mac ;;
    windows-x86_64)  target=x86_64-pc-windows-msvc;     tool=xwin; exe=p2pjoin-helper.exe ;;
    # ring's ARM assembly needs plain clang, not the clang-cl xwin uses by default.
    windows-aarch64) target=aarch64-pc-windows-msvc;    tool=xwin-clang; exe=p2pjoin-helper.exe ;;
    *) echo "unknown platform $plat" >&2; return 1 ;;
  esac
  echo "== $plat ($target)"
  # Build paths (home, cargo registry, this checkout) out of the binary: panic locations become
  # /cargo/..., /p2pjoin/... instead of /home/<user>/... . Set per target so cargo joins it with the
  # [target.cfg(...)] rustflags in helper/.cargo/config.toml (RUSTFLAGS would replace them).
  local var="CARGO_TARGET_$(tr 'a-z-' 'A-Z_' <<<"$target")_RUSTFLAGS"
  export "$var=$REMAP"
  case $tool in
    zig)        (cd helper && $ZIG cargo zigbuild --locked --release --target "$target") ;;
    xwin)       (cd helper && cargo xwin build --locked --release --target "$target") ;;
    xwin-clang) (cd helper && cargo xwin build --locked --cross-compiler clang --release --target "$target") ;;
    mac)
      if [ "$(uname -s)" != Darwin ]; then echo "build $plat on a Mac" >&2; return 1; fi
      (cd helper && cargo build --locked --release --target "$target") ;;
  esac
  local src="helper/target/$target/release/$exe" dir="$OUT/$plat"
  rm -rf "$dir.partial" && mkdir -p "$dir.partial"
  cp "$src" "$dir.partial/$exe"
  write_buildinfo "$dir.partial" "$plat" "$target" "$exe" "$SOURCE_DIGEST"
  rm -rf "$dir" && mv "$dir.partial" "$dir"
}

# Last matching prefix wins, so the general $HOME rule comes first.
REMAP="--remap-path-prefix=$HOME=/home --remap-path-prefix=${CARGO_HOME:-$HOME/.cargo}=/cargo --remap-path-prefix=$PWD=/p2pjoin"
SOURCE_DIGEST=$(source_digest)
for p in "${WANT[@]}"; do build "$p"; done
ls -la "$OUT"/*/
