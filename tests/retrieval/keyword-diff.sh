#!/usr/bin/env bash
# tests/retrieval/keyword-diff.sh -- proves meaning search left keyword search alone: for every question of
# tests/eval/questions.tsv and tests/retrieval/questions.tsv, in every mode (plain, -t, -f), the output of an
# older bin/search and of this one (both with BASICLY_EMBED_URL unset) must be byte-identical. With
# BASICLY_EMBED_URL set (a live embedder), -t and -f of this bin/search are compared with meaning search ON too.
#
#   git show <old commit>:basicly/bin/search >/tmp/search.old && chmod +x /tmp/search.old
#   bash tests/retrieval/keyword-diff.sh /tmp/search.old
#
# Both run against this tree (BASICLY_HOME = this checkout: same library, tools and guardian). Prints one line
# per difference and a count; exit 1 on any difference.
set -u
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
OLD="${1:?usage: keyword-diff.sh <old bin/search>}"
export BASICLY_HOME="$ROOT"
URL="${BASICLY_EMBED_URL:-}"
IDX="$(mktemp -d "${TMPDIR:-/tmp}/basicly-kwdiff.XXXXXX")"; trap 'rm -rf "$IDX"' EXIT
n=0; diffs=0; non=0
while IFS= read -r q; do
  for m in "" -t -f; do
    a="$(BASICLY_EMBED_URL= "$OLD" $m "$q" | od -c)"
    b="$(BASICLY_EMBED_URL= "$ROOT/bin/search" $m "$q" | od -c)"
    n=$((n + 1))
    [ "$a" = "$b" ] || { diffs=$((diffs + 1)); echo "DIFF (meaning off) ${m:-plain}: $q"; }
    if [ -n "$URL" ] && [ -n "$m" ]; then
      c="$(BASICLY_EMBED_URL="$URL" BASICLY_INDEX_DIR="$IDX" "$ROOT/bin/search" $m "$q" | od -c)"
      non=$((non + 1))
      [ "$a" = "$c" ] || { diffs=$((diffs + 1)); echo "DIFF (meaning on) $m: $q"; }
    fi
  done
done < <(grep -hv '^#' "$ROOT/tests/eval/questions.tsv" "$ROOT/tests/retrieval/questions.tsv" \
         | awk -F '\t' 'NF >= 5 && $1 != "id" { print $5 }' | sort -u)
echo "compared: $n outputs with meaning off (plain, -t, -f), $non -t/-f outputs with meaning on; differences: $diffs"
[ "$diffs" -eq 0 ]
