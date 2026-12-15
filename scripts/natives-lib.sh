# Shared by build-helpers.sh and test-packaging.sh. Source it from the repo root.
sha() { if command -v sha256sum >/dev/null; then sha256sum "$@"; else shasum -a 256 "$@"; fi; }

# Must match StageNatives.sourceDigest() in build.gradle: sha256 over "<sha256>  <path>" lines of the
# helper's Cargo.toml, Cargo.lock, .cargo/config.toml (build flags) and src/**, sorted by path.
source_digest() {
  (cd helper && find Cargo.toml Cargo.lock .cargo/config.toml src -type f | LC_ALL=C sort | while read -r f; do sha "$f"; done) \
    | sha | cut -d' ' -f1
}

# write_buildinfo <dir> <platform> <target> <file> <source digest>
write_buildinfo() {
  local dir=$1 plat=$2 target=$3 exe=$4 digest size commit dirty
  digest=$(sha "$dir/$exe" | cut -d' ' -f1)
  size=$(wc -c < "$dir/$exe" | tr -d ' ')
  commit=$(git rev-parse HEAD 2>/dev/null || echo unknown)
  dirty=$(git status --porcelain -- helper 2>/dev/null | grep -q . && echo true || echo false)
  cat > "$dir/BUILDINFO.json" <<JSON
{"platform": "$plat", "target": "$target", "file": "$exe", "sha256": "$digest", "size": $size,
 "source_digest": "$5", "commit": "$commit", "dirty": $dirty, "built_on": "$(uname -sm)"}
JSON
}
