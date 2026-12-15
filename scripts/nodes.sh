#!/usr/bin/env bash
# Prints the Stonecutter nodes (<mc>-<loader>, one per line) declared in settings.gradle.kts, the single list CI and
# the release workflow build. `--json` prints them as a JSON array of {"node","mc","loader"} for a job matrix.
set -euo pipefail
cd "$(dirname "$0")/.."
nodes=$(grep -E '^\s*match\(' settings.gradle.kts | while IFS= read -r line; do
  mc=$(sed -E 's/^\s*match\("([^"]+)".*/\1/' <<<"$line")
  grep -oE '"[a-z]+"' <<<"${line#*,}" | tr -d '"' | while read -r loader; do echo "$mc-$loader"; done
done)
[ -n "$nodes" ] || { echo "nodes.sh: no match(...) lines in settings.gradle.kts" >&2; exit 1; }
if [ "${1:-}" = --json ]; then
  printf '%s\n' $nodes | awk 'BEGIN{printf "["} {i=index($0,"-"); mc=substr($0,1,i-1); l=substr($0,i+1);
    printf "%s{\"node\":\"%s\",\"mc\":\"%s\",\"loader\":\"%s\"}", (NR>1?",":""), $0, mc, l} END{print "]"}'
else
  printf '%s\n' $nodes
fi
