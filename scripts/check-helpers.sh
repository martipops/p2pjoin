#!/usr/bin/env bash
# Checks built helpers before they ship. Exit 1 on any problem, including a check that couldn't run.
#   scripts/check-helpers.sh natives/            every natives/<platform>/ folder
#   scripts/check-helpers.sh build/libs/x.jar    the helpers inside a jar (all six must be there)
#   scripts/check-helpers.sh --selftest          the checks against stand-in files, clean and broken
#
# - Each helper is the right kind of file for its platform (ELF, Mach-O, PE).
# - Windows helpers import no MSVC or Universal C runtime DLL (VCRUNTIME140.dll, VCRUNTIME140_1.dll, MSVCP*.dll,
#   api-ms-win-crt-*.dll, ucrtbase.dll ...): those aren't on every PC. helper/.cargo/config.toml links the runtime
#   statically. Imports are read from the PE import and delay-import tables (scripts/pe-imports.py).
# - No helper carries a build machine's folders: build-helpers.sh remaps the home folder, the cargo registry and the
#   checkout to /home, /cargo and /p2pjoin, so a user folder (/home/<name>/, /Users/<name>, C:\Users\<name>, ...)
#   means the remap didn't apply.
# Local builds can refuse more words (your own machine names, say) with HELPER_LEAK_EXTRA='word1|word2'; keep such
# words out of the repository and CI.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
PLATS=(linux-x86_64 linux-aarch64 windows-x86_64 windows-aarch64 macos-x86_64 macos-aarch64)
LEAK='/home/[^/.[:space:]][^/[:space:]]*/|/var/home/|/root/|/Users/[^/[:space:]]+|[A-Za-z]:[\\/]+(Users|Documents and Settings)[\\/]|\\Users\\|/mnt/[a-z]/Users/'
LEAK_EXTRA="${HELPER_LEAK_EXTRA:-}"
CRT='^(vcruntime[0-9_]*|msvcp[0-9_a-z]*|msvcr[0-9]*|ucrtbased?|concrt[0-9]*|vccorlib[0-9]*|api-ms-win-crt-.*)(\.dll)?$'

need() { command -v "$1" >/dev/null || { echo "check-helpers: '$1' is missing; can't check" >&2; exit 1; }; }
need strings; need python3; need unzip; need od

# grep -o that tells "no match" (1) from an error (2).
grep_hits() { # pattern file
  local rc=0
  grep -i -o -E -- "$1" "$2" || rc=$?
  [ "$rc" -le 1 ] || { echo "check-helpers: grep failed ($rc) on $2" >&2; exit 1; }
}

check_dir() { # dir -> report lines, then the number of problems as the last line
  local dir="$1" problems=0 p exe f magic want txt imps hits crt
  txt=$(mktemp); imps=$(mktemp)
  for p in "${PLATS[@]}"; do
    exe=p2pjoin-helper; [[ $p == windows-* ]] && exe=p2pjoin-helper.exe
    f="$dir/$p/$exe"
    if [ ! -f "$f" ]; then echo "MISSING $p/$exe"; problems=$((problems + 1)); continue; fi
    magic=$(head -c 4 "$f" | od -An -tx1 | tr -d ' \n')
    case $p in
      linux-*) want='7f454c46' ;;
      macos-*) want='cffaedfe' ;;
      windows-*) want='4d5a' ;;
    esac
    if [[ $magic != "$want"* ]]; then echo "FORMAT $p: starts with $magic, not $want"; problems=$((problems + 1)); continue; fi
    strings -a "$f" > "$txt" || { echo "check-helpers: strings failed on $f" >&2; exit 1; }
    hits=$(grep_hits "$LEAK" "$txt" | sort | uniq -c | sort -rn | head -5)
    if [ -n "$LEAK_EXTRA" ]; then hits+=$(grep_hits "$LEAK_EXTRA" "$txt" | sort | uniq -c | head -5); fi
    if [ -n "$hits" ]; then echo "LEAK $p: $(tr -s ' \n' ' ' <<<"$hits")"; problems=$((problems + 1)); fi
    if [[ $p == windows-* ]]; then
      python3 -I "$HERE/pe-imports.py" "$f" > "$imps" || { echo "check-helpers: can't read the imports of $f" >&2; exit 1; }
      [ -s "$imps" ] || { echo "check-helpers: $f has no imports at all; that can't be right" >&2; exit 1; }
      crt=$(grep_hits "$CRT" "$imps" | sort -u | tr '\n' ' ')
      if [ -n "$crt" ]; then echo "CRT $p imports: $crt"; problems=$((problems + 1)); fi
    fi
    echo "checked $p ($(wc -c < "$f") bytes)"
  done
  rm -f "$txt" "$imps"
  echo "$problems"
}

run() { # natives dir or jar
  local src="$1" dir tmp="" out n
  if [ -f "$src" ]; then
    tmp=$(mktemp -d)
    unzip -q "$src" 'natives/*' -d "$tmp" || { echo "check-helpers: can't unpack $src" >&2; rm -rf "$tmp"; exit 1; }
    dir="$tmp/natives"
  elif [ -d "$src" ]; then
    dir="$src"
  else
    echo "check-helpers: no such file or folder: $src" >&2; exit 1
  fi
  out=$(check_dir "$dir")
  [ -z "$tmp" ] || rm -rf "$tmp"
  n=$(tail -1 <<<"$out")
  sed '$d' <<<"$out"
  [ "$n" -eq 0 ] || { echo "check-helpers: $n problem(s)"; return 1; }
  echo "check-helpers: all ${#PLATS[@]} helpers clean"
}

selftest() {
  local t pass=0 dll path
  t=$(mktemp -d)
  python3 -I "$HERE/pe-imports.py" --selftest >/dev/null
  fake() { # dir: six clean stand-ins
    rm -rf "$1"; local p
    for p in "${PLATS[@]}"; do
      mkdir -p "$1/$p"
      case $p in
        linux-*) printf '\177ELF /p2pjoin/src/main.rs /cargo/registry/x.rs /home/.rustup/x\n' > "$1/$p/p2pjoin-helper" ;;
        macos-*) printf '\317\372\355\376 /rustc/abc/library/std/src/io.rs\n' > "$1/$p/p2pjoin-helper" ;;
        windows-*) python3 -I "$HERE/pe-imports.py" --fixture "$1/$p/p2pjoin-helper.exe" 'KERNEL32.dll,ws2_32.dll,bcrypt.dll' ;;
      esac
    done
  }
  expect() { # wanted-exit what  (run in a subshell: a refused check exits)
    local rc=0; ( run "$t/n" ) >/dev/null 2>&1 || rc=$?
    [ "$rc" = "$1" ] || { echo "selftest FAIL: $2 (exit $rc, wanted $1)"; rm -rf "$t"; exit 1; }
    pass=$((pass + 1))
  }
  fake "$t/n"; expect 0 "clean stand-ins pass"
  for dll in VCRUNTIME140.dll VCRUNTIME140_1.dll MSVCP140.dll api-ms-win-crt-runtime-l1-1-0.dll ucrtbase.dll; do
    fake "$t/n"; python3 -I "$HERE/pe-imports.py" --fixture "$t/n/windows-aarch64/p2pjoin-helper.exe" "kernel32.dll,$dll"
    expect 1 "a $dll import"
  done
  for path in /home/first.last/src/x.rs /home/runner/work/x.rs /var/home/me/x /root/.cargo/x /Users/someone/x \
              'C:\Users\someone\x' 'D:/Users/me/x'; do
    fake "$t/n"; printf '\177ELF %s\n' "$path" > "$t/n/linux-aarch64/p2pjoin-helper"
    expect 1 "the path $path"
  done
  fake "$t/n"; rm "$t/n/macos-x86_64/p2pjoin-helper"; expect 1 "a missing helper"
  fake "$t/n"; printf 'MZ not really a PE' > "$t/n/windows-x86_64/p2pjoin-helper.exe"; expect 1 "an unreadable PE"
  fake "$t/n"; printf '\177ELF' > "$t/n/macos-aarch64/p2pjoin-helper"; expect 1 "a helper of the wrong format"
  rm -rf "$t"
  echo "check-helpers selftest: $pass cases ok"
}

case "${1:?usage: check-helpers.sh <natives dir | jar> | --selftest}" in
  --selftest) selftest ;;
  *) run "$1" ;;
esac
