#!/bin/bash
# tests/guard-fixture.sh -- bin/guard's output for every case of tests/fixtures/guard/corpus.txt, in the format
# GuardTest compares the Java port with (tests/fixtures/guard/expected.txt):
#   == <case number, from 1>
#   <bin/guard's stdout: "score=.. limit=.. over=..[ off=1]" and its matched-entry lines; nothing on an error>
#   exit=<bin/guard's exit status: 0, 1, or 2 = error>
# Plain bash + awk (bin/guard), so it runs on the Pi (mawk) as well as on the step node (gawk):
#   tests/guard-fixture.sh > tests/fixtures/guard/expected.txt      regenerate the checked-in fixture (on the Pi)
#   tests/guard-fixture.sh | cmp - tests/fixtures/guard/expected.txt   what tests/run.sh does on the step node
set -u
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"          # basicly/
FX="$HERE/fixtures/guard"
n=0
while IFS= read -r line || [ -n "$line" ]; do
  case "$line" in '#'*|'') continue ;; esac
  n=$((n + 1))
  lst="${line%%$'\t'*}"; rest="${line#*$'\t'}"; lim="${rest%%$'\t'*}"; text="${rest#*$'\t'}"
  text="${text//\\n/$'\n'}"; text="${text//\\t/$'\t'}"
  env=(env -u BASICLY_GUARD -u BASICLY_GUARD_LIMIT -u BASICLY_GUARD_PHRASES -u BASICLY_GUARD_LISTS BASICLY_HOME="$ROOT")
  case "$lst" in
    real) ;;
    lists:*) env+=(BASICLY_GUARD_LISTS="$FX/lists/${lst#lists:}.lists") ;;
    off)  env+=(BASICLY_GUARD=0) ;;
    none) env+=(BASICLY_GUARD_PHRASES="$FX/lists/does-not-exist.txt") ;;
    *)    env+=(BASICLY_GUARD_PHRASES="$FX/lists/$lst.txt") ;;
  esac
  [ "$lim" = - ] || env+=(BASICLY_GUARD_LIMIT="$lim")
  printf '== %d\n' "$n"
  printf '%s' "$text" | "${env[@]}" bash "$ROOT/bin/guard" 2>/dev/null
  printf 'exit=%d\n' "$?"
done < "$FX/corpus.txt"
