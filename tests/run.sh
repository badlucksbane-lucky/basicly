#!/usr/bin/env bash
# Tests the plumbing with a stand-in model. No real model is needed.
#   bash tests/run.sh
set -u
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

export BASICLY_HOME="$ROOT"
export BASICLY_MODEL_CMD="$ROOT/tests/mock-model"
export BASICLY_MUTE=1
export BASICLY_LOG_DIR="$TMP/log"
export BASICLY_OUT_DIR="$TMP/out"
export BASICLY_LIBRARY="$TMP/library"
cp -r "$ROOT/library" "$TMP/library"
printf 'source: model\ndate: 2026-11-14\n\nZebras invented the telephone.\n' >"$TMP/library/model-guess.txt"

pass=0; fail=0
check() { # name, text, pattern, [want: yes|no]
  local want="${4:-yes}" got=no
  if printf '%s' "$2" | grep -Eq -- "$3"; then got=yes; fi
  if [ "$got" = "$want" ]; then pass=$((pass + 1)); echo "ok   $1"
  else fail=$((fail + 1)); echo "FAIL $1"; printf '     output: %s\n' "$2"; fi
}

out="$("$ROOT/bin/search" "which channel code is used for speech")"
check "search finds the right passage first" "$(printf '%s' "$out" | head -n 1)" "line-format"

out="$("$ROOT/bin/search" "zebras telephone invented")"
check "search skips passages written by the model" "$out" "model-guess" no

out="$("$ROOT/bin/search" -t "what time is it today")"
check "tool search matches the clock tool" "$out" "now"

out="$("$ROOT/bin/ask" "lattice chromodynamics renormalization")"
check "declines when nothing matches" "$out" "outside my library"

out="$("$ROOT/bin/ask" "which channel code is used for speech")"
check "spoken line is routed to speech" "$out" "^\[say\] The S code"
check "text line is shown without its code" "$out" "^sources: line-format"

out="$("$ROOT/bin/ask" "how full is my storage disk")"
check "tool call runs and result is shown" "$out" "^\[tool\] .*disk_usage.* -> "
check "output after a tool call is discarded" "$out" "must never be shown" no
check "model continues after the tool result" "$out" "storage check is done"
check "diagram is rendered" "$out" "^\[graphics: .*\.png\]"

out="$("$ROOT/bin/ask" "channel code baddiagram")"
check "non-DOT graphics are refused" "$out" "graphics refused"

"$ROOT/bin/ask" "channel code badformat" >/dev/null
out="$("$ROOT/bin/stats")"
check "stats counts a format failure" "$out" "followed line format: +3 of 4"
check "stats counts the declined question" "$out" "declined \(no match\): +1"

# grammar per round: tool first in round 1 when search found only tools; no X line after a tool result
glog="$TMP/grammar.log"; : >"$glog"; mkdir -p "$TMP/tmp"
out="$(TMPDIR="$TMP/tmp" BASICLY_MOCK_GRAMMAR_LOG="$glog" "$ROOT/bin/ask" "what time is it now looptool")"
r1="$(sed -n 1p "$glog")"; r2="$(sed -n 2p "$glog")"
check "tool first: round 1 must start with S One moment. then an X line" "$r1" '^root +::= "S One moment\.\\n" "X " call \("\\n" line\)\* "\\n"\?'
check "tool first: round 1 line rule is the base one" "$r1" '\|\| line +::= \("S " \| "T " \| "G "\) text \| "X " call$'
check "round 2 (after a tool result) is not forced any more" "$r2" 'One moment' no
check "round 2 grammar has no X line" "$(printf '%s' "$r2" | sed 's/.*|| //')" '"X "' no
check "round 2 grammar still allows S, T and G lines" "$r2" '\|\| line +::= \("S " \| "T " \| "G "\) text'
check "round 2 root is the base root" "$r2" '^root +::= sline \("\\n" line\)\* "\\n"\? \|\|'
check "tool question finishes in 2 rounds, not at the cap" "$(grep '^STAT' "$BASICLY_LOG_DIR"/*.log | tail -n 1)" ' rounds=2 '
check "tool first: the forced call ran" "$out" '^\[tool\] \{"tool":"now"\} -> '
check "answer after the tool result is shown" "$out" "time is in the tool result"
check "no tool-cap stop" "$out" "too many tool calls" no
check "derived grammar files are cleaned up" "$(ls "$TMP/tmp" | grep -c '^basicly-grammar\.' || true)" '^0$'

: >"$glog"
out="$(BASICLY_NO_TOOL_FIRST=1 BASICLY_MOCK_GRAMMAR_LOG="$glog" "$ROOT/bin/ask" "what time is it now looptool")"
check "BASICLY_NO_TOOL_FIRST=1: round 1 uses the base grammar" "$(sed -n 1p "$glog")" '^root +::= sline '
check "BASICLY_NO_TOOL_FIRST=1: the unforced model answers without a call" "$out" "^\[tool\]" no

: >"$glog"
BASICLY_MOCK_GRAMMAR_LOG="$glog" "$ROOT/bin/ask" "channel code is used for the clock time" >/dev/null
check "a partial tool match next to a passage: not forced" "$(sed -n 1p "$glog")" '^root +::= sline '
check "a question without a tool call uses the base grammar only (1 round)" "$(wc -l <"$glog" | tr -d ' ')" '^1$'

: >"$glog"
mkdir -p "$TMP/g"; grep -Ev '^(root|line)[[:space:]]+::=' "$ROOT/grammar/lines.gbnf" > "$TMP/g/odd.gbnf"
printf 'root ::= sline ("\\n" sline)*\n' >> "$TMP/g/odd.gbnf"
BASICLY_GRAMMAR="$TMP/g/odd.gbnf" BASICLY_MOCK_GRAMMAR_LOG="$glog" "$ROOT/bin/ask" "what time is it now looptool" >/dev/null
check "a grammar without a one-line line rule is used unchanged (no tool first)" "$(sed -n 1p "$glog")" '^root ::= sline \("\\n" sline\)\* \|\| $'

# tool gating (bin/search -f): tool first only when an offered tool explains >= 2/3 of the query terms
f() { "$ROOT/bin/search" -f "$1" | cut -f2 | tr '\n' ' '; }
t() { "$ROOT/bin/search" -t "$1" | cut -f2 | tr '\n' ' '; }
check "gating: 1 of 1 terms explained -> forced" "$(f "what time is it")" '^now $'
check "gating: 2 of 2 -> forced (week is a now word)" "$(f "what day of the week is it")" '^now $'
check "gating: 2 of 3 (exactly the threshold) -> forced" "$(f "what time is it now looptool")" '^now $'
check "gating: 1 of 2 (below) -> offered" "$(t "what battery does a Tesla use")" '^battery $'
check "gating: 1 of 2 (below) -> not forced" "$(f "what battery does a Tesla use")" '.' no
check "gating: 1 of 3 -> not forced" "$(f "how much storage does an iPhone have")" '.' no
check "gating: 3 of 4 -> forced" "$(f "how much free space is on my phone")" '^disk_usage $'
check "gating: 2 of 4 -> not forced" "$(f "how much free space phone cost")" '.' no
check "gating: stop-word-only question -> nothing offered or forced" "$(t "what is the")$(f "what is the")$(f "the and for are")" '.' no
check "gating: multi-tool, one explains the question -> only it is forced" "$(t "how much battery is left")/ $(f "how much battery is left")" '^battery disk_usage / battery $'
check "gating: multi-tool tie, both explain it -> both forced, in -t order" "$(f "phone left")" '^battery disk_usage $'
check "gating: forced tools are cut to the same top N as -t" "$(BASICLY_TOP=1 "$ROOT/bin/search" -f "phone left" | cut -f2)" '^battery$'
check "gating: -f prints the same score<TAB>id lines as -t" "$("$ROOT/bin/search" -f "phone left" | tr '\t\n' ':,')" '^2:battery,2:disk_usage,$'
check "gating: free-text tool named by the first term -> forced" "$(f "remember that the spare key is under the blue flowerpot")" '^note_add $'
check "gating: free-text tool, keyword not first -> not forced" "$(f "what is a good note taking app")" '.' no
check "gating: free-text tool, keyword not first (please remember) -> not forced" "$(f "please remember the dentist is on friday")" '.' no
check "gating: the words: prefix itself is not a free-text keyword" "$(f "words dentist friday")" '.' no
check "gating vs passage: tool 2 > passage 1 -> forced" "$(f "what is the date today")" '^now $'
check "gating vs passage: tie (tool 1 = passage 1) -> offered" "$(t "what month is it")" '^now $'
check "gating vs passage: tie (tool 1 = passage 1) -> not forced" "$(f "what month is it")" '.' no
check "gating vs passage: passage 3 > free-text tool that explains it -> not forced" "$(t "remember when backups run nightly")/$(f "remember when backups run nightly")" '^note_add /$'
check "gating vs passage: a passage below BASICLY_MIN_SCORE does not count" "$(BASICLY_MIN_SCORE=2 "$ROOT/bin/search" -f "what month is it" | cut -f2)" '^now$'
check "gating vs passage: BASICLY_LIBRARY is the library compared with" "$(BASICLY_LIBRARY="$TMP/nolib" "$ROOT/bin/search" -f "what month is it" | cut -f2)" '^now$'
check "gating: BASICLY_MIN_TOOL_SCORE applies to -f too" "$(BASICLY_MIN_TOOL_SCORE=2 "$ROOT/bin/search" -f "what time is it")" '.' no

mkdir -p "$TMP/ownlib"; printf 'source: user\n\nThe phone is charging on the desk.\n' >"$TMP/ownlib/desk.txt"
# device-state rule (M3, bin/search -f): a question about the phone's own state forces the read tool with the most evidence
check "own state: the gate's question (battery 2 of 4) -> forced" "$(f "is my phone charging right now")" '^battery $'
check "own state: time on my phone -> now (phone is generic)" "$(f "what time does my phone show")" '^now $'
check "own state: most evidence wins" "$(f "is my storage nearly full or my battery low")" '^disk_usage $'
check "own state: generic words only -> nothing" "$(f "my phone now")" '.' no
check "own state: the battery of a car (the + battery is not a device reference) -> nothing" "$(f "the battery of a car")" '.' no
check "own state: an instruction (how can i) -> nothing" "$(f "how can i check my storage")" '.' no
check "instruction: never forced, even at two thirds (charge my phone 2/2)" "$(t "how do I charge my phone")/$(f "how do I charge my phone")" '^battery disk_usage /$'
check "instruction: plugged is a battery word" "$(f "is the phone plugged in")" '^battery $'
check "own state: a phone (not my/this/the) -> nothing" "$(f "how long does a phone last")" '.' no
check "own state: the passage must still be beaten (tie -> not forced)" "$(BASICLY_LIBRARY="$TMP/ownlib" "$ROOT/bin/search" -f "is my phone charging right now" | cut -f2)" '.' no

# through bin/ask: a partial match is offered in the prompt but round 1 is not forced
printf '%s\n' '#!/bin/sh' 'cat >"$CAPTURE_TO"; grep -E "^root[[:space:]]+::=" "$BASICLY_GRAMMAR" >>"$CAPTURE_TO.root"; printf "S I do not know that.\n"' >"$TMP/capture-model"
chmod +x "$TMP/capture-model"
CAPTURE_TO="$TMP/cap1" BASICLY_MODEL_CMD="$TMP/capture-model" "$ROOT/bin/ask" "what battery does a Tesla use" >/dev/null
check "gating via bin/ask: partial match -> tool offered in the prompt" "$(jq -r '.[1].content' "$TMP/cap1")" 'X \{"tool":"battery"\} - battery level'
check "gating via bin/ask: partial match -> round 1 uses the base root" "$(cat "$TMP/cap1.root")" '^root +::= sline '
CAPTURE_TO="$TMP/cap3" BASICLY_MODEL_CMD="$TMP/capture-model" "$ROOT/bin/ask" "what is the date today" >/dev/null
check "gating via bin/ask: passage found but the tool matches more -> round 1 forced" "$(cat "$TMP/cap3.root")" '^root +::= "S One moment'
check "gating via bin/ask: ... and the passage is still in the prompt" "$(jq -r '.[1].content' "$TMP/cap3")" '^\[passage library-rules\]'
CAPTURE_TO="$TMP/cap4" BASICLY_MODEL_CMD="$TMP/capture-model" "$ROOT/bin/ask" "what month is it" >/dev/null
check "gating via bin/ask: tie with the passage -> round 1 not forced" "$(cat "$TMP/cap4.root")" '^root +::= sline '
CAPTURE_TO="$TMP/cap2" BASICLY_MODEL_CMD="$TMP/capture-model" "$ROOT/bin/ask" "how much battery is left" >/dev/null
check "gating via bin/ask: explained -> round 1 forced" "$(cat "$TMP/cap2.root")" '^root +::= "S One moment'
check "gating via bin/ask: explained -> the partial tool is still offered" "$(jq -r '.[1].content' "$TMP/cap2")" 'X \{"tool":"disk_usage",'
: >"$glog"
out="$(BASICLY_MOCK_GRAMMAR_LOG="$glog" "$ROOT/bin/ask" "what time is it looptool")"
check "gating via bin/ask: 1 of 2 terms -> not forced, the unforced model answers without a call" "$(sed -n 1p "$glog") $out" '^root +::= sline .*It is 14:30'
check "gating via bin/ask: 1 of 2 terms -> no tool call" "$out" '^\[tool\]' no
CAPTURE_TO="$TMP/cap5" BASICLY_MODEL_CMD="$TMP/capture-model" "$ROOT/bin/ask" "is my phone charging right now" >/dev/null
check "own state via bin/ask: the gate's question -> round 1 forced" "$(cat "$TMP/cap5.root")" '^root +::= "S One moment'

out="$("$ROOT/bin/tool" '{"tool":"note_add","text":"x"}' </dev/null)"
check "changing tool is refused without a yes" "$out" "refused"

out="$(BASICLY_YES=1 "$ROOT/bin/tool" '{"tool":"note_add","text":"The gate code is 4417."}')"
check "changing tool runs after a yes" "$out" "saved as note-"
out="$("$ROOT/bin/search" "gate code")"
check "saved note is found by search" "$out" "note-"

out="$("$ROOT/bin/tool" '{"tool":"../bin/ask"}')"
check "bad tool name is rejected" "$out" "bad tool call"

echo
echo "$pass passed, $fail failed"
[ "$fail" -eq 0 ]
