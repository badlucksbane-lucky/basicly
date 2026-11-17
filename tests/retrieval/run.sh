#!/usr/bin/env bash
# tests/retrieval/run.sh -- retrieval-only eval: runs bin/search (no chat model) on every row of
# tests/retrieval/questions.tsv in up to three modes and prints a table plus a summary:
#   keyword  : BASICLY_EMBED_URL unset (keyword search only)
#   cosine   : meaning search on, reranker off (BASICLY_RERANK_URL unset): the cosine-only rule
#   rerank   : meaning search and reranker on (only when BASICLY_RERANK_URL is set)
# Meant to run where the servers run (the phone, in its copy of basicly; docs/evaluation.md "Meaning search"):
#
#   BASICLY_EMBED_URL=http://127.0.0.1:8091/v1/embeddings BASICLY_RERANK_URL=http://127.0.0.1:8092/v1/rerank \
#     bash tests/retrieval/run.sh [questions.tsv]
#
# Meaning search starts from an empty index (a temporary BASICLY_INDEX_DIR, removed at the end), so the first
# cosine question also embeds every passage: its time is reported as "cold", the others as "warm". The rerank
# run uses the same (by then full) index. BASICLY_MIN_SIM, BASICLY_MIN_RERANK, BASICLY_RERANK_MIN_SIM,
# BASICLY_TOP, BASICLY_LIBRARY etc. are passed through as set. Exit 1 if BASICLY_EMBED_URL is unset or the
# embedder (or a set reranker) does not answer.
#
# Scoring (docs/evaluation.md): passage and para rows: hit@1 = the expected passage is first, hit@3 = it is in
# the top 3 (BASICLY_TOP should be 3). out rows (off-topic: no library passage is on their topic): correct when
# no passage is returned. nearmiss rows (on a library topic, answered by no passage) are listed, never scored.
# The acceptance checks at the end are the meaning-search spec's (criterion 3 as relaxed by the project owner, 2026-11-16:
# off-topic out rows only), for the last mode (rerank when the reranker is set, else cosine), on each held-out
# split; held, held2 and held3 are spent, held4 is the one that counts (tests/retrieval/questions.tsv).
set -u
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
export BASICLY_HOME="${BASICLY_HOME:-$ROOT}"
QF="${1:-$HERE/questions.tsv}"
URL="${BASICLY_EMBED_URL:-}"
RURL="${BASICLY_RERANK_URL:-}"
[ -n "$URL" ] || { echo "run.sh: set BASICLY_EMBED_URL (the embedding llama-server)" >&2; exit 1; }
printf 'ping\n' | "${BASICLY_EMBED_CMD:-$BASICLY_HOME/bin/embed}" >/dev/null 2>&1 || { echo "run.sh: the embedder at $URL does not answer" >&2; exit 1; }
if [ -n "$RURL" ]; then
  printf 'ping\npong\n' | "${BASICLY_RERANK_CMD:-$BASICLY_HOME/bin/rerank}" >/dev/null 2>&1 || { echo "run.sh: the reranker at $RURL does not answer" >&2; exit 1; }
fi
IDX="$(mktemp -d "${TMPDIR:-/tmp}/basicly-retrieval.XXXXXX")"
trap 'rm -rf "$IDX"' EXIT
now_ms() { local t; t="$(date +%s%N)"; echo $((t / 1000000)); }
top3() { cut -f2 | head -n 3 | paste -sd ' ' -; }

rows="$IDX/rows.tsv"; : >"$rows"
printf '%-5s %-8s %-5s %-13s | %-30s | %-30s %5s | %-30s %5s\n' id kind split expect "keyword only" "cosine only" ms "reranker on" ms
while IFS=$'\t' read -r id kind expect split q; do
  case "$id" in ''|'#'*|id) continue ;; esac
  kw="$(BASICLY_EMBED_URL= "$BASICLY_HOME/bin/search" "$q" | top3)"
  t0="$(now_ms)"
  cs="$(BASICLY_EMBED_URL="$URL" BASICLY_RERANK_URL= BASICLY_INDEX_DIR="$IDX/index" "$BASICLY_HOME/bin/search" "$q" | top3)"
  t1="$(now_ms)"
  rr="-"; t2="$t1"; t3="$t1"
  if [ -n "$RURL" ]; then
    t2="$(now_ms)"
    rr="$(BASICLY_EMBED_URL="$URL" BASICLY_RERANK_URL="$RURL" BASICLY_INDEX_DIR="$IDX/index" "$BASICLY_HOME/bin/search" "$q" | top3)"
    t3="$(now_ms)"
  fi
  printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\n' "$id" "$kind" "$split" "$expect" "$kw" "$cs" "$rr" "$((t1 - t0))" "$((t3 - t2))" >>"$rows"
  printf '%-5s %-8s %-5s %-13s | %-30s | %-30s %5s | %-30s %5s\n' "$id" "$kind" "$split" "$expect" "${kw:--}" "${cs:--}" "$((t1 - t0))" "${rr:--}" "$([ -n "$RURL" ] && echo $((t3 - t2)) || echo -)"
done <"$QF"

echo
awk -F '\t' -v rr="$([ -n "$RURL" ] && echo 1 || echo 0)" '
function hit1(list, e,   a) { split(list, a, " "); return a[1] == e }
function hit3(list, e) { return index(" " list " ", " " e " ") > 0 }
{
  nm = rr ? 3 : 2
  for (m = 1; m <= nm; m++) {
    list = $(4 + m); mode = MODE[m]
    for (s = 1; s <= 2; s++) {
      sp = (s == 1) ? $3 : "all"
      k = mode SUBSEP sp SUBSEP $2
      n[k]++
      if ($2 == "passage" || $2 == "para") { h1[k] += hit1(list, $4); h3[k] += hit3(list, $4) }
      if ($2 == "out") dec[k] += (list == "")
      if ($2 == "nearmiss") ret[k] += hit3(list, $4)
    }
  }
  last = rr ? $7 : $6
  if ($2 == "nearmiss") { nl = last; gsub(/ /, ",", nl); nml[$3] = nml[$3] " " $1 "=" (nl == "" ? "-" : nl) }
  if (NR == 1) cold = $8; else { nw++; wc[nw] = $8; ws += $8; if (rr) { wr[nw] = $9; wrs += $9; add[nw] = $9 - $8; adds += $9 - $8 } }
  if ($2 == "out" && $1 ~ /^d0[12367]$/) { d5++; d5ok += (last == "") }
  if ($2 == "passage") { np++; pok += hit3(last, $4); pkw += hit3($5, $4) }
}
function sort(a, n,   i, j, t) { for (i = 1; i <= n; i++) for (j = i + 1; j <= n; j++) if (a[j] < a[i]) { t = a[i]; a[i] = a[j]; a[j] = t } }
BEGIN { MODE[1] = "keyword"; MODE[2] = "cosine"; MODE[3] = "rerank" }
END {
  printf "%-8s %-5s %-9s %5s %8s %8s %10s\n", "mode", "split", "kind", "rows", "hit@1", "hit@3", "declined"
  nsp = split("tune held held2 held3 held4 all", SP, " ")
  for (m = 1; m <= (rr ? 3 : 2); m++) for (s = 1; s <= nsp; s++) for (c = 1; c <= 4; c++) {
    mode = MODE[m]; sp = SP[s]
    kind = (c == 1) ? "passage" : (c == 2 ? "para" : (c == 3 ? "out" : "nearmiss"))
    k = mode SUBSEP sp SUBSEP kind
    if (!(k in n)) continue
    if (kind == "out") printf "%-8s %-5s %-9s %5d %8s %8s %4d (%3.0f%%)\n", mode, sp, kind, n[k], "-", "-", dec[k], 100 * dec[k] / n[k]
    else if (kind == "nearmiss") printf "%-8s %-5s %-9s %5d %8s %8s %10s   (returned their topic passage: %d; not scored)\n", mode, sp, kind, n[k], "-", "-", "-", ret[k]
    else printf "%-8s %-5s %-9s %5d %3d (%3.0f%%) %3d (%3.0f%%) %5s\n", mode, sp, kind, n[k], h1[k], 100 * h1[k] / n[k], h3[k], 100 * h3[k] / n[k], "-"
  }
  # latency of a whole bin/search command (wall clock)
  sort(wc, nw)
  printf "\nlatency, cosine only: cold (first question, embeds every passage) %d ms; warm: mean %.0f ms, median %d ms, max %d ms (%d questions)\n", cold, ws / nw, wc[int((nw + 1) / 2)], wc[nw], nw
  if (rr) {
    sort(wr, nw); sort(add, nw)
    printf "latency, reranker on (warm index): mean %.0f ms, median %d ms, max %d ms\n", wrs / nw, wr[int((nw + 1) / 2)], wr[nw]
    printf "added by the reranker (reranker on - cosine only, same question): mean %.0f ms, median %d ms, max %d ms\n", adds / nw, add[int((nw + 1) / 2)], add[nw]
  }
  lm = rr ? "rerank" : "cosine"
  printf "\nacceptance (%s):\n", lm
  for (s = 2; s <= 5; s++) {
    sp = SP[s]; k = lm SUBSEP sp SUBSEP "para"; kp = lm SUBSEP sp SUBSEP "out"; kn = lm SUBSEP sp SUBSEP "nearmiss"
    if (!(k in n) || !(kp in n)) continue
    tag = (sp == "held4") ? "" : " (spent)"
    printf "  1. %s%s para hit@1 >= 70%%: %.0f%% %s; hit@3 >= 85%%: %.0f%% %s\n", sp, tag, 100 * h1[k] / n[k], (h1[k] >= 0.7 * n[k]) ? "PASS" : "FAIL", 100 * h3[k] / n[k], (h3[k] >= 0.85 * n[k]) ? "PASS" : "FAIL"
    printf "  3. %s%s off-topic out rows declined >= 90%%: %d/%d (%.0f%%) %s\n", sp, tag, dec[kp], n[kp], 100 * dec[kp] / n[kp], (dec[kp] >= 0.9 * n[kp]) ? "PASS" : "FAIL"
    if (kn in n) printf "     %s%s nearmiss rows (not scored): %d, %d returned their topic passage:%s\n", sp, tag, n[kn], ret[kn], nml[sp]
  }
  if (np) printf "  2. eval passage rows in the top 3: %d/%d (keyword only %d/%d) %s\n", pok, np, pkw, np, (pok == np) ? "PASS" : "FAIL"
  if (d5) printf "  3. d01 d02 d03 d06 d07 all declined: %d/%d %s\n", d5ok, d5, (d5ok == d5 && d5 == 5) ? "PASS" : "FAIL"
}' "$rows"
