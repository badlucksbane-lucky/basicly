#!/bin/bash
# tests/toolline-fixture.sh -- bin/ask's tool_line (the [tool] line shown for a tool call) for every case of
# tests/fixtures/guard/toollines.txt ("<call> TAB <result>" per line), one shown line per case. The functions are
# taken from bin/ask itself (guard_check, tool_line), so this runs the real shell code; the guardian is configured
# from the environment as bin/guard is (BASICLY_GUARD_PHRASES, BASICLY_GUARD_LISTS, BASICLY_GUARD_LIMIT).
#   tests/toolline-fixture.sh [cases-file]
# ParityCli toolline prints the Java side (Basicly.toolLine); android/tests/run.sh compares the two.
set -u
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"          # basicly/
BASICLY_HOME="$ROOT"
FILE="${1:-$HERE/fixtures/guard/toollines.txt}"
eval "$(sed -n -e '/^guard_check() {/,/^}/p' -e '/^tool_line() {/,/^}/p' "$ROOT/bin/ask")"
declare -F guard_check >/dev/null && declare -F tool_line >/dev/null || { echo "toolline-fixture: bin/ask lacks guard_check or tool_line" >&2; exit 2; }
while IFS= read -r line || [ -n "$line" ]; do
  case "$line" in '#'*|'') continue ;; esac
  printf '%s\n' "$(tool_line "${line%%$'\t'*}" "${line#*$'\t'}")"
done < "$FILE"
