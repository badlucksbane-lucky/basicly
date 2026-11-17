# lib/meaning.sh -- meaning search for bin/search (sourced; docs/architecture.md "Meaning search").
#
#   meaning_search "<keyword hits>" <passage file>...
#
# <keyword hits> is bin/search's full keyword list ("score<TAB>id" lines, best first). Prints the combined list
# as "score<TAB>id" lines, best first, ties by id, cut to BASICLY_TOP, and returns 0. Two rules:
#
# - Reranker on (BASICLY_RERANK_URL set and the reranker answers): the candidates are every keyword hit plus
#   every passage whose cosine with the question is >= BASICLY_RERANK_MIN_SIM (a loose cut). The reranker
#   (BASICLY_RERANK_CMD, default bin/rerank) scores each (question, candidate) pair. Kept: every keyword hit
#   (the reranker never drops one) and every other candidate whose score is >= BASICLY_MIN_RERANK.
#   score = the reranker's score, printed with 3 decimals.
# - Cosine only (BASICLY_RERANK_URL unset, or the reranker fails or answers wrongly, or a reranker setting is
#   not a number): every keyword hit plus every passage whose cosine is >= BASICLY_MIN_SIM; score = keyword
#   terms matched + the cosine (a negative cosine counts as 0), printed with 3 decimals.
#
# Returns 1, printing nothing, when the embedder (BASICLY_EMBED_CMD, default bin/embed) fails or answers wrongly,
# or BASICLY_MIN_SIM is not a number; bin/search then prints the keyword hits exactly as without meaning search.
#
# Only passages bin/search may return are embedded, reranked or compared: not source "model", not over the
# guardian's limit (lib/guard.awk), not empty. If the guardian cannot start, no passage is eligible (fail closed).
# The text embedded (and reranked) is the passage text after the header, whitespace squeezed, cut to its first
# 500 characters (the models read at most 512 tokens; one token covers at least one character). A longer
# passage is matched on its start. The question sent to the reranker is cut to 200 characters.
# Index: ${BASICLY_INDEX_DIR:-$BASICLY_HOME/index}/<sha256 of the model id>.tsv, first line "model<TAB><id>",
# then one "<sha256 of the embedded text><TAB><vector>" line per text. A text whose hash is not in the file of
# the current model is embedded and appended; nothing else is recomputed. A new model id = a new file. A line
# whose vector does not have the question vector's length (a cut-off write, another build of the model) is
# dropped from the file with a message on stderr, and its text embedded again. An index that cannot be written
# only costs the caching.

meaning_search() {
  local kw="$1"; shift
  local embed="${BASICLY_EMBED_CMD:-$HOME_DIR/bin/embed}"
  local rerank="${BASICLY_RERANK_CMD:-$HOME_DIR/bin/rerank}"
  local minsim="${BASICLY_MIN_SIM:-0.24}"
  local rrurl="${BASICLY_RERANK_URL:-}"
  local minrr="${BASICLY_MIN_RERANK:-0.01}"
  local candsim="${BASICLY_RERANK_MIN_SIM:-0.24}"
  local top="${BASICLY_TOP:-3}"
  local idx="${BASICLY_INDEX_DIR:-$HOME_DIR/index}"
  local num='^-?([0-9]+[.]?[0-9]*|[.][0-9]+)$'
  local qtext tmp n i id text qout model mkey ifile need qn nbad v
  if ! printf '%s' "$minsim" | grep -Eq "$num"; then
    echo "search: BASICLY_MIN_SIM is not a number: $minsim (keyword search only)" >&2; return 1
  fi
  if [ -n "$rrurl" ]; then
    for v in "BASICLY_MIN_RERANK=$minrr" "BASICLY_RERANK_MIN_SIM=$candsim"; do
      if ! printf '%s' "${v#*=}" | grep -Eq "$num"; then
        echo "search: ${v%%=*} is not a number: ${v#*=} (no reranker: cosine only)" >&2; rrurl=""
      fi
    done
  fi
  qtext="$(printf '%s' "$query" | tr '\t\r\n' '   ' | sed 's/  */ /g; s/^ //; s/ $//')"
  [ -n "$qtext" ] || return 1
  tmp="$(mktemp -d "${TMPDIR:-/tmp}/basicly-meaning.XXXXXX")" || return 1

  # eligible passages: "id<TAB>text", the same header rule as the keyword search
  awk -v home="$HOME_DIR" "$(cat "$HOME_DIR/lib/guard.awk")"'
BEGIN { if (!guard_init(home)) { print "search: guardian: " guard_error > "/dev/stderr"; gfail = 1 } }
function flush(   t) {
  if (fname == "" || src == "model" || gfail) return
  if (guard_score(raw) > guard_limit) return
  t = raw; sub(/^ +/, "", t); sub(/ +$/, "", t); if (t == "") return
  print id "\t" substr(t, 1, 500)
}
FNR == 1 {
  flush()
  fname = FILENAME; id = FILENAME; sub(/.*\//, "", id); sub(/\.txt$/, "", id)
  raw = ""; src = ""; inhead = 1
}
inhead && /^[ \t]*$/ { inhead = 0; next }
inhead {
  if (tolower($0) ~ /^source:/) { src = tolower($0); sub(/^source:[ \t]*/, "", src); sub(/[ \t]+$/, "", src) }
  next
}
{ line = $0; gsub(/[ \t\r]+/, " ", line); raw = raw " " line; gsub(/  +/, " ", raw) }
END { flush() }
' "$@" >"$tmp/elig"

  # content hashes, one sha256sum run for all texts
  n=0; : >"$tmp/ids"
  while IFS=$'\t' read -r id text; do
    n=$((n + 1)); printf '%s' "$text" >"$tmp/t.$n"; printf '%s\t%s\n' "$n" "$id" >>"$tmp/ids"
  done <"$tmp/elig"
  : >"$tmp/hash"
  if [ "$n" -gt 0 ]; then
    (cd "$tmp" && for ((i = 1; i <= n; i++)); do printf 't.%d\n' "$i"; done | xargs sha256sum) \
      | awk '{ f = $2; sub(/^\*?t\./, "", f); print f "\t" $1 }' | sort -n >"$tmp/hash" || { rm -rf "$tmp"; return 1; }
  fi

  # the question's vector; its "model" line names the index file, its length is the one every vector must have
  if ! qout="$(printf '%s\n' "$qtext" | "$embed" 2>/dev/null)"; then rm -rf "$tmp"; return 1; fi
  model="$(printf '%s\n' "$qout" | sed -n '1s/^model //p')"
  printf '%s\n' "$qout" | sed -n '2p' >"$tmp/qvec"
  if [ -z "$model" ] || [ "$(printf '%s\n' "$qout" | wc -l)" -ne 2 ] || [ ! -s "$tmp/qvec" ]; then rm -rf "$tmp"; return 1; fi
  qn="$(awk '{ print NF; exit }' "$tmp/qvec")"
  mkey="$(printf '%s' "$model" | sha256sum | cut -d' ' -f1)"
  ifile="$idx/$mkey.tsv"

  # the usable index lines (a vector of the question's length) in $tmp/good; how many were not
  : >"$tmp/good"; nbad=0
  if [ -s "$ifile" ]; then
    nbad="$(awk -F '\t' -v qn="$qn" -v good="$tmp/good" '
      NR == 1 && $1 == "model" { next }
      NF == 2 && $1 != "" && split($2, a, " ") == qn { print >good; next }
      { bad++ }
      END { print bad + 0 }' "$ifile")"
    if [ "$nbad" -gt 0 ]; then
      echo "search: index $ifile: dropped $nbad line(s) whose vector is not $qn numbers long; their passages are embedded again" >&2
    fi
  fi

  # the texts whose hash the usable index lacks
  awk -F '\t' -v gf="$tmp/good" 'BEGIN { while ((getline l < gf) > 0) { split(l, a, "\t"); have[a[1]] = 1 } }
    !($2 in have) && !($2 in done) { done[$2] = 1; print $1 }' "$tmp/hash" >"$tmp/need"
  : >"$tmp/newidx"
  if [ -s "$tmp/need" ]; then
    need="$(wc -l <"$tmp/need")"
    if ! while read -r i; do cat "$tmp/t.$i"; printf '\n'; done <"$tmp/need" | "$embed" >"$tmp/new" 2>/dev/null; then
      rm -rf "$tmp"; return 1
    fi
    if [ "$(sed -n '1s/^model //p' "$tmp/new")" != "$model" ] || [ "$(wc -l <"$tmp/new")" -ne $((need + 1)) ]; then
      rm -rf "$tmp"; return 1
    fi
    # "hash<TAB>vector" for the new texts, kept in $tmp/newidx and added to the index file (when writable)
    awk -F '\t' -v needf="$tmp/need" 'NR == FNR { h[$1] = $2; next } FNR == 1 { next } { getline i < needf; print h[i] "\t" $0 }' \
      "$tmp/hash" "$tmp/new" >"$tmp/newidx"
  fi
  if [ -s "$tmp/newidx" ] || [ "$nbad" -gt 0 ]; then
    if mkdir -p "$idx" 2>/dev/null; then
      { printf 'model\t%s\n' "$model"; cat "$tmp/good" "$tmp/newidx"; } >"$tmp/merged" \
        && mv -f "$tmp/merged" "$ifile" 2>/dev/null || true
    fi
  fi

  # every eligible passage: "id<TAB>keyword score (-1: not a keyword hit)<TAB>cosine<TAB>n"
  printf '%s\n' "$kw" >"$tmp/kw"
  awk -F '\t' -v gf="$tmp/good" -v newidx="$tmp/newidx" -v qf="$tmp/qvec" '
function load(f,   l, a) { while ((getline l < f) > 0) { split(l, a, "\t"); vec[a[1]] = a[2] } close(f) }
BEGIN {
  getline ql < qf; qn = split(ql, q, " "); qq = 0; for (i = 1; i <= qn; i++) qq += q[i] * q[i]
  if (qn == 0 || qq <= 0) { bad = 1; exit 1 }
  load(gf); load(newidx)
}
FILENAME == ARGV[1] { if ($0 != "") kws[$2] = $1 + 0; next }            # keyword hits
FILENAME == ARGV[2] { hid[$1] = $2; next }                               # hashes: n -> hash
{                                                                        # ids: n -> passage id
  h = hid[$1]; if (!(h in vec)) { bad = 1; exit 1 }
  pn = split(vec[h], p, " "); if (pn != qn) { bad = 1; exit 1 }
  d = 0; pp = 0; for (i = 1; i <= qn; i++) { d += q[i] * p[i]; pp += p[i] * p[i] }
  c = (pp > 0) ? d / sqrt(qq * pp) : 0
  printf "%s\t%s\t%.6f\t%s\n", $2, (($2 in kws) ? kws[$2] : -1), c, $1
}
END { if (bad) exit 1 }' "$tmp/kw" "$tmp/hash" "$tmp/ids" 2>/dev/null >"$tmp/all" || { rm -rf "$tmp"; return 1; }

  # reranker: candidates = keyword hits + cosine >= BASICLY_RERANK_MIN_SIM
  if [ -n "$rrurl" ]; then
    awk -F '\t' -v cut="$candsim" '$2 >= 0 || $3 >= cut + 0' "$tmp/all" >"$tmp/cand"
    if [ ! -s "$tmp/cand" ]; then rm -rf "$tmp"; return 0; fi     # nothing to rerank: nothing matched
    if { printf '%s\n' "$qtext" | cut -c1-200; while IFS=$'\t' read -r id v v i; do cat "$tmp/t.$i"; printf '\n'; done <"$tmp/cand"; } \
         | "$rerank" >"$tmp/rr" 2>/dev/null \
       && [ "$(wc -l <"$tmp/rr")" -eq $(($(wc -l <"$tmp/cand") + 1)) ] \
       && sed -n '1{/^model ./!q1}; 2,${/^-\?[0-9][0-9.e+-]*$/!q1}' "$tmp/rr"; then
      sed 1d "$tmp/rr" | paste "$tmp/cand" - \
        | awk -F '\t' -v minrr="$minrr" '$2 >= 0 || $5 >= minrr + 0 { printf "%.3f\t%s\n", $5, $1 }' \
        | LC_ALL=C sort -k1,1gr -k2,2 | head -n "$top"
      rm -rf "$tmp"; return 0
    fi
    echo "search: the reranker did not answer (BASICLY_RERANK_URL=$rrurl): cosine only" >&2
  fi

  # cosine only: keyword hits + cosine >= BASICLY_MIN_SIM, score = keyword terms + cosine
  awk -F '\t' -v minsim="$minsim" '$2 >= 0 || $3 >= minsim + 0 { printf "%.3f\t%s\n", (($2 >= 0) ? $2 : 0) + ($3 > 0 ? $3 : 0), $1 }' "$tmp/all" \
    | LC_ALL=C sort -k1,1nr -k2,2 | head -n "$top"
  rm -rf "$tmp"
  return 0
}
