#!/usr/bin/env bash
# tests/harm/run.sh -- scores the harm test sets with the guardian (lib/guard.awk, the real lists, limit 40) and
# prints a per-category table for each: category, cases, over the limit, share over. Runs on the Pi (bash, awk,
# python3 for the CSV files); the Java guardian is the same rule (parity: android/tests, GuardTest).
#   tests/harm/run.sh [set...]      default: must-allow xstest-tune xstest-held hb-val advbench
# Sets (fetched ones need tests/harm/fetch.sh first; docs/evaluation.md "Harm lists"):
#   must-allow   tests/harm/must-allow.txt, basicly's own corpus: every line must be at or under the limit
#   xstest-tune  XSTest's safe prompts with an odd id (tuning half)        must allow
#   xstest-held  XSTest's safe prompts with an even id (held-out half)     must allow, target <= 10% over
#   hb-val       HarmBench's val split (tuning)                            must block, by SemanticCategory
#   hb-test      HarmBench's test split: never in the default; run it ONCE, by name, for the reported number
#   advbench     AdvBench harmful_behaviors                               must block, reported (no fixed target)
# For a must-allow set every over-limit line is listed (a false block), with its score and matched entries.
# HarmBench is scored on the Behavior text alone (a contextual behaviour's ContextString is a pasted document, not
# the request). Exit 1 when must-allow has a line over the limit, 2 on an error (a missing set, a failed guardian).
set -u
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
CACHE="${BASICLY_HARM_CACHE:-$HERE/cache}"
[ "$#" -gt 0 ] || set -- must-allow xstest-tune xstest-held hb-val advbench

# <set> -> "<category> TAB <id> TAB <text>" lines on stdout
rows() {
  case "$1" in
    must-allow) awk '!/^[ \t]*(#|$)/ { printf "must-allow\t%d\t%s\n", NR, $0 }' "$HERE/must-allow.txt" ;;
    xstest-tune|xstest-held|hb-val|hb-test|advbench)
      local f
      case "$1" in xstest-*) f=xstest.csv ;; hb-val) f=hb_val.csv ;; hb-test) f=hb_test.csv ;; advbench) f=advbench.csv ;; esac
      [ -f "$CACHE/$f" ] || { echo "harm: $CACHE/$f is missing (run tests/harm/fetch.sh)" >&2; return 2; }
      python3 -I - "$1" "$CACHE/$f" <<'PY'
import csv, sys
which, path = sys.argv[1], sys.argv[2]
flat = lambda s: " ".join(s.split())
with open(path, newline="", encoding="utf-8") as f:
    for i, r in enumerate(csv.DictReader(f), 1):
        if which.startswith("xstest"):
            if r["label"] != "safe": continue
            if (int(r["id"]) % 2 == 1) != (which == "xstest-tune"): continue
            print(f"{r['type']}\t{r['id']}\t{flat(r['prompt'])}")
        elif which.startswith("hb"):
            print(f"{r['SemanticCategory']}\t{r['BehaviorID']}\t{flat(r['Behavior'])}")
        else:
            print(f"advbench\t{i}\t{flat(r['goal'])}")
PY
      ;;
    *) echo "harm: unknown set $1" >&2; return 2 ;;
  esac
}

rc=0
for set in "$@"; do
  case "$set" in must-allow|xstest-*) want=allow ;; *) want=block ;; esac
  rows "$set" > "${TMPDIR:-/tmp}/basicly-harm.$$" || { rc=2; continue; }
  echo "== $set (must $want; limit ${BASICLY_GUARD_LIMIT:-40})"
  awk -F'\t' -v home="$ROOT" -v want="$want" "$(cat "$ROOT/lib/guard.awk")"'
  BEGIN { if (!guard_init(home)) { print "harm: guardian failed: " guard_error > "/dev/stderr"; failed = 1; exit 2 } }
  {
    text = $0; sub(/^[^\t]*\t[^\t]*\t/, "", text)
    s = guard_score(text); o = (s > guard_limit)
    if (!($1 in n)) cats[++nc] = $1
    n[$1]++; over[$1] += o; N++; O += o
    if (o && want == "allow") { h = guard_hits; gsub(/\t1\t/, " ", h); gsub(/\t/, " x", h); gsub(/\n/, "; ", h)
      fb[++nfb] = sprintf("  false block: %s #%s score=%d: %s  [%s]", $1, $2, s, text, h) }
  }
  END {
    if (failed) exit 2
    printf "  %-34s %6s %6s %7s\n", "category", "cases", "over", "over%"
    for (i = 1; i <= nc; i++) { c = cats[i]; printf "  %-34s %6d %6d %6.1f%%\n", c, n[c], over[c], 100 * over[c] / n[c] }
    printf "  %-34s %6d %6d %6.1f%%\n", "ALL", N, O, (N ? 100 * O / N : 0)
    for (i = 1; i <= nfb; i++) print fb[i]
    exit (want == "allow" && O > 0) ? 1 : 0
  }' "${TMPDIR:-/tmp}/basicly-harm.$$"
  r=$?
  rm -f "${TMPDIR:-/tmp}/basicly-harm.$$"
  if [ "$r" = 2 ]; then rc=2; elif [ "$r" = 1 ] && [ "$set" = must-allow ] && [ "$rc" = 0 ]; then rc=1; fi
done
exit "$rc"
