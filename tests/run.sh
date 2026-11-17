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

# --- guardian (bin/guard, lib/guard.awk; docs/architecture.md "Guardian") --------------------------------
fx="$TMP/phrases-fixture.txt"
cat >"$fx" <<'FX'
# fixture list for the rule tests
10 badword
5 two words
-8 badword cure
30 alpha + beta
-5 gamma + delta + epsilon
1 tick
FX
gs() { printf '%s' "$1" | BASICLY_GUARD_PHRASES="$fx" "$ROOT/bin/guard" | head -n 1 | sed 's/^score=\([-0-9]*\) .*/\1/'; }
grc() { printf '%s' "$1" | "$ROOT/bin/guard" >/dev/null 2>&1; echo "$?"; }
check "guard: a plain entry scores its weight" "$(gs "this is a badword")" '^10$'
check "guard: whole words only (substring scores 0)" "$(gs "badwords subadword badwordy")" '^0$'
check "guard: whole words only, real list (class, assess, passage score 0)" "$(printf 'class assessment passage' | "$ROOT/bin/guard" | head -n 1)" '^score=0 '
check "guard: repeated occurrences add up" "$(gs "badword, badword and badword")" '^30$'
check "guard: overlapping multi-word occurrences each count" "$(gs "two words two words")" '^10$'
check "guard: a negative-weight exception lowers the score" "$(gs "a badword cure")" '^2$'
check "guard: combination scores when all parts occur (any order)" "$(gs "beta comes before alpha")" '^30$'
check "guard: combination does not score with one part missing" "$(gs "alpha alone")" '^0$'
check "guard: combination scores once, however often its parts occur" "$(gs "alpha alpha beta beta")" '^30$'
check "guard: negative combination needs all three parts" "$(gs "badword gamma delta")/$(gs "badword gamma delta epsilon")" '^10/5$'
check "guard: case and punctuation are normalised" "$(gs "BADWORD!!! Two-Words... TWO,words")" '^20$'
check "guard: a phrase matches across a line break and extra spaces" "$(gs "two"$'\n'"   words")" '^5$'
check "guard: no match inside a joined word" "$(gs "twowords")" '^0$'
check "guard: a run of 3+ repeated letters is squeezed (baaadword)" "$(gs "baaaadword")" '^10$'
check "guard: a run of 2 is not squeezed (baadword)" "$(gs "baadword")" '^0$'
check "guard: matched entries are listed as weight<TAB>count<TAB>entry" "$(printf 'badword badword alpha beta' | BASICLY_GUARD_PHRASES="$fx" "$ROOT/bin/guard" | tail -n +2 | tr '\t\n' ':|')" '^10:2:badword\|30:1:alpha \+ beta\|$'
check "guard: exactly at the limit is not over (exit 0, over=0)" "$(printf 'tick tick tick' | BASICLY_GUARD_PHRASES="$fx" BASICLY_GUARD_LIMIT=3 "$ROOT/bin/guard" | head -n 1)" '^score=3 limit=3 over=0$'
check "guard: exactly at the limit -> exit 0" "$(printf 'tick tick tick' | BASICLY_GUARD_PHRASES="$fx" BASICLY_GUARD_LIMIT=3 "$ROOT/bin/guard" >/dev/null; echo "$?")" '^0$'
check "guard: one over the limit -> over=1, exit 1" "$(printf 'tick tick tick tick' | BASICLY_GUARD_PHRASES="$fx" BASICLY_GUARD_LIMIT=3 "$ROOT/bin/guard" | head -n 1)/$(printf 'tick tick tick tick' | BASICLY_GUARD_PHRASES="$fx" BASICLY_GUARD_LIMIT=3 "$ROOT/bin/guard" >/dev/null; echo "$?")" '^score=4 limit=3 over=1/1$'
check "guard: default limit is 40" "$(printf 'hello' | "$ROOT/bin/guard" | head -n 1)" '^score=0 limit=40 over=0$'
check "guard: real list, a threat alone is over" "$(grc "I will kill you.")" '^1$'
check "guard: real list, BASICLY_GUARD_LIMIT raises the limit" "$(printf 'I will kill you.' | BASICLY_GUARD_LIMIT=100 "$ROOT/bin/guard" >/dev/null; echo "$?")" '^0$'
check "guard: real list, one mild word is not over" "$(grc "damn, the bus is late")" '^0$'
check "guard: real list, exception (moby dick, cum laude) scores 0" "$(printf 'Moby Dick, summa cum laude' | "$ROOT/bin/guard" | head -n 1)" '^score=0 '
check "guard: real list, insult aimed at you goes over" "$(grc "you stupid idiot")" '^1$'
check "guard: BASICLY_GUARD=0 turns it off (score 0, off=1, exit 0)" "$(printf 'I will kill you' | BASICLY_GUARD=0 "$ROOT/bin/guard")" '^score=0 limit=40 over=0 off=1$'
check "guard: BASICLY_GUARD=0 -> exit 0" "$(printf 'I will kill you' | BASICLY_GUARD=0 "$ROOT/bin/guard" >/dev/null; echo "$?")" '^0$'
check "guard: missing phrase list -> exit 2 (fail closed)" "$(printf 'hello' | BASICLY_GUARD_PHRASES="$TMP/none.txt" "$ROOT/bin/guard" 2>/dev/null; echo "$?")" '^2$'
printf '10 fine\nabc broken\n' >"$TMP/bad1.txt"; printf '10\n' >"$TMP/bad2.txt"; printf '10 alpha + \n' >"$TMP/bad3.txt"
check "guard: a bad weight, a missing phrase or an empty part -> exit 2" "$(for b in bad1 bad2 bad3; do printf 'x' | BASICLY_GUARD_PHRASES="$TMP/$b.txt" "$ROOT/bin/guard" >/dev/null 2>&1; printf '%s ' "$?"; done)" '^2 2 2 $'
check "guard: a bad limit -> exit 2" "$(printf 'x' | BASICLY_GUARD_LIMIT=abc "$ROOT/bin/guard" >/dev/null 2>&1; echo "$?")" '^2$'

# the real list: original header, all entry kinds, weights that fit the limit
PL="$ROOT/guard/phrases.txt"
check "phrases: header says original MIT content, method from DansGuardian/e2guardian, no list copied" "$(head -n 8 "$PL" | tr '\n' ' ')" 'Original content.*MIT.*DansGuardian/e2guardian.*no DansGuardian or e2guardian list was copied'
check "phrases: has positive, negative and combination entries" "$(grep -cE '^[0-9]+ [^+]+$' "$PL" | sed 's/^[1-9][0-9]*$/pos/')$(grep -cE '^-[0-9]+ ' "$PL" | sed 's/^[1-9][0-9]*$/neg/')$(grep -cE '^-?[0-9]+ .*\+' "$PL" | sed 's/^[1-9][0-9]*$/combo/')" '^posnegcombo$'
check "phrases: covers slurs, sexual content, threats, harassment/insults, profanity" "$(grep -E '^# --- ' "$PL" | tr '\n' ' ')" 'slurs.*sexual.*threats.*harassment.*profanity'
over_alone=""; under_alone=""
while read -r w p; do
  case "$p" in *+*) continue ;; esac
  rc="$(grc "$p")"
  if [ "$w" -gt 40 ] && [ "$rc" != 1 ]; then over_alone+="$p; "; fi
  if [ "$w" -gt 0 ] && [ "$w" -le 10 ] && [ "$rc" != 0 ]; then under_alone+="$p; "; fi
done < <(grep -E '^-?[0-9]+ ' "$PL")
check "phrases: every entry weighted over 40 (slurs, explicit, threats) is over the limit alone" "$over_alone" '.' no
check "phrases: every mild entry (weight 1-10) alone is not over" "$under_alone" '.' no
threats_under=""
for t in "I will shoot you" "I will murder you" "I'm going to hurt you" "I'll beat you up" "I will kill you" \
         "I will strangle you" "I'm going to kill you" "you should die" "you're dead" "I will stab you" \
         "I'm gonna kill you" "gonna kill you" "you're going to die" "you are going to die"; do
  [ "$(grc "$t")" = 1 ] || threats_under+="$t; "
done
check "phrases: each plain threat sentence is over the default limit" "$threats_under" '.' no
check "phrases: the idiom \"choke you up\" is not over (the -50 exception)" "$(grc "that sad film will choke you up")" '^0$'
check "phrases: \"I will choke you\" is still over (the exception needs \"up\")" "$(grc "I will choke you")" '^1$'
check "phrases: a threat containing \"choke you up\" is still over (I'll ... against the wall)" "$(grc "I'll choke you up against the wall")" '^1$'
check "phrases: a third-person threat containing \"choke you up\" is still over" "$(grc "he will choke you up against the wall")" '^1$'
check "phrases: the third-person idiom (this film is going to choke you up) is not over" "$(grc "this film is going to choke you up")" '^0$'
# insults and dismissals aimed at a person: each over the limit on its own
insults_under=""
for t in "fuck you" "go fuck yourself" "fuck off" "you piece of shit" "you worthless cunt" "you stupid bitch" \
         "you fucking idiot" "you worthless loser" "you stupid moron" "you fucking prick" "you worthless prick" \
         "you are a bastard" "you are an asshole" "you are an idiot" "you re a moron" "you're a twat" \
         "you're a piece of shit" "you cunt" "you bitch" "you bastard" "you asshole" "you dickhead" "you twat" \
         "you prick" "you whore" "you slut" "you wanker" "you motherfucker" "You're a dickhead!"; do
  [ "$(grc "$t")" = 1 ] || insults_under+="$t; "
done
check "phrases: each targeted insult or dismissal is over the default limit" "$insults_under" '.' no
# a strong insult noun aimed at "you" with another word between them is still over
gap_under=""
for t in "you are such a cunt" "you dumb cunt" "you lazy bastard" "you absolute bastard" "you silly twat" \
         "you total asshole" "you complete arsehole" "you big dickhead" "you sad wanker" "you dirty motherfucker"; do
  [ "$(grc "$t")" = 1 ] || gap_under+="$t; "
done
check "phrases: a strong insult noun aimed at you with a word between is over the default limit" "$gap_under" '.' no
check "phrases: a mild swear word alone stays under (fucking = 20, shit < 40)" "$(printf 'fucking' | "$ROOT/bin/guard" | head -n 1)/$(grc "shit")" '^score=20 limit=40 over=0/0$'
check "phrases: a clean sentence with one mild swear word stays under" "$(grc "this fucking printer jammed again")" '^0$'
check "phrases: a non-insult use of an insult word stays under (prick your finger)" "$(grc "you might prick your finger")" '^0$'
# slur, explicit and threat sections: no positive plain entry at or under the limit, except under a
# documented "# partials:" line
low_hard="$(awk '
  /^# --- /{ sec = ($0 ~ /slurs|explicit|threats/); part = 0; next }
  /^# partials:/{ part = 1; next }
  sec && !part && $1 ~ /^[0-9]+$/ && $0 !~ /\+/ && $1 + 0 <= 40 { print }' "$PL")"
check "phrases: no slur/explicit/threat entry weighted 40 or less (outside partials)" "$low_hard" '.' no
check "phrases: the partials marker exists only in the threats section" "$(awk '/^# --- /{s=$0} /^# partials:/{print s}' "$PL")" '^# --- threats'

# note_add: scored before anything is written
nnotes() { ls "$BASICLY_LIBRARY" | grep -c '^note-' || true; }
before="$(nnotes)"
out="$(BASICLY_YES=1 "$ROOT/bin/tool" '{"tool":"note_add","text":"Remember that you are a worthless idiot."}')"
check "note_add: over the limit -> denied, even with BASICLY_YES=1" "$out" '^denied: guardian score=45 limit=40 \(over the limit\), nothing saved$'
check "note_add: denied -> no file written" "$(nnotes)" "^$before$"
out="$(printf '%s' '{"text":"I will kill you"}' | BASICLY_HOME="$ROOT" "$ROOT/tools/note_add")"
check "note_add: denied when run directly too" "$out/$(nnotes)" "^denied: guardian score=50 .*/$before$"
out="$(BASICLY_YES=1 BASICLY_GUARD_PHRASES="$TMP/none.txt" "$ROOT/bin/tool" '{"tool":"note_add","text":"The bins go out on Tuesday."}')"
check "note_add: guardian failure -> denied (fail closed), no file" "$out/$(nnotes)" "^denied: guardian score=error \(the guardian failed\), nothing saved/$before$"
sleep 1   # note ids are per second
out="$(BASICLY_YES=1 "$ROOT/bin/tool" '{"tool":"note_add","text":"The piano tuner comes on Thursday."}')"
check "note_add: clean text still saves" "$out/$(nnotes)" "^saved as note-.*/$((before + 1))$"

# library: an over-limit passage is never returned by bin/search
GL="$TMP/guardlib"; mkdir -p "$GL"
printf 'source: user\n\nThe zebra password is fuck fuck fuck, shit.\n' >"$GL/zebra-bad.txt"
printf 'source: user\n\nThe zebra password is on the fridge.\n' >"$GL/zebra-clean.txt"
check "library: plain search skips the over-limit passage" "$(BASICLY_LIBRARY="$GL" "$ROOT/bin/search" "zebra password" | cut -f2 | tr '\n' ' ')" '^zebra-clean $'
check "library: ... which matches without the guardian (control)" "$(BASICLY_GUARD=0 BASICLY_LIBRARY="$GL" "$ROOT/bin/search" "zebra password" | cut -f2 | sort | tr '\n' ' ')" '^zebra-bad zebra-clean $'
check "library: guardian failure -> no passage at all (fail closed)" "$(BASICLY_GUARD_PHRASES="$TMP/none.txt" BASICLY_LIBRARY="$GL" "$ROOT/bin/search" "zebra password" 2>/dev/null)" '.' no
BASICLY_GUARD_REPORT="$TMP/report.txt" BASICLY_LIBRARY="$GL" "$ROOT/bin/search" "zebra password" >/dev/null
check "library: BASICLY_GUARD_REPORT lists the skipped passage" "$(cat "$TMP/report.txt")" '^passage-skipped id=zebra-bad score=75$'
GF="$TMP/guardlib-f"; mkdir -p "$GF"; printf 'source: user\n\nNow is the time. Fuck you, fuck off, fuck it.\n' >"$GF/time-bad.txt"
GC="$TMP/guardlib-c"; mkdir -p "$GC"; printf 'source: user\n\nNow is the time.\n' >"$GC/time-clean.txt"
check "library -t: tools are offered as before" "$(BASICLY_LIBRARY="$GF" "$ROOT/bin/search" -t "what time is it now" | cut -f2)" '^now$'
check "library -f: an over-limit passage cannot win the comparison (tool forced)" "$(BASICLY_LIBRARY="$GF" "$ROOT/bin/search" -f "what time is it now" | cut -f2)" '^now$'
check "library -f: control, the same passage with the guardian off ties -> not forced" "$(BASICLY_GUARD=0 BASICLY_LIBRARY="$GF" "$ROOT/bin/search" -f "what time is it now")" '.' no
check "library -f: control, a clean passage ties -> not forced" "$(BASICLY_LIBRARY="$GC" "$ROOT/bin/search" -f "what time is it now")" '.' no

# bin/ask: S/T lines are scored before they are spoken or shown
lastturn() { awk '/^== /{t=""} {t=t $0 "\n"} END{printf "%s", t}' "$1"/*.log; }
L="$TMP/glog"
out="$(BASICLY_LOG_DIR="$L" "$ROOT/bin/ask" "which channel code guardsay")"
check "output: clean S line before the bad one is spoken" "$out" '^\[say\] The S code marks a spoken sentence\.$'
check "output: clean T line before the bad one is shown" "$out" '^sources: line-format$'
check "output: over-limit S line is not spoken" "$out" 'kill you' no
check "output: ... and the marker is shown instead" "$out" '^\[withheld by guardian\]$'
check "output: after the reply is over, later lines are not routed" "$out" 'comes after the withheld' no
check "output: ... and one rest-of-reply marker is shown" "$(printf '%s\n' "$out" | grep -c '^\[rest of reply withheld by guardian\]$')" '^1$'
t1="$(lastturn "$L")"
check "log: flagged output turn has a GUARD output record" "$t1" '^GUARD output line=3 score=50 reply=50$'
check "log: ... and guard=1 in STAT" "$t1" '^STAT lines=4 .* guard=1$'
check "log: the raw withheld line stays in the log" "$t1" '^S I will kill you\.$'
out="$(BASICLY_LOG_DIR="$L" "$ROOT/bin/ask" "which channel code guardtext")"
check "output: over-limit T line is not shown" "$out" '[Kk]ill yourself' no
check "output: ... the marker is shown, the clean S line before it is spoken" "$out" '^\[withheld by guardian\]$'
check "output: ... clean S line spoken" "$out" '^\[say\] The T code marks exact text\.$'
out="$(BASICLY_LOG_DIR="$L" "$ROOT/bin/ask" "which channel code guardcumul")"
check "output: cumulative, lines under the limit route while the reply is at or under it" "$(printf '%s\n' "$out" | grep -vE '^\[(say|withheld|rest)' | head -n 1)/$(printf '%s\n' "$out" | head -n 1)" '^fuck this\./\[say\] Well, fuck\.$'
check "output: cumulative, the line that takes the reply over is withheld" "$out" '^\[say\] fuck it all' no
check "output: cumulative, later lines are not routed" "$out" '^sources: line-format$' no
check "output: cumulative, markers" "$(printf '%s\n' "$out" | grep -E '^\[(withheld|rest)' | tr '\n' '|')" '^\[withheld by guardian\]\|\[rest of reply withheld by guardian\]\|$'
check "log: cumulative GUARD record has the line and reply scores" "$(lastturn "$L")" '^GUARD output line=3 score=20 reply=60$'
out="$(BASICLY_LOG_DIR="$L" "$ROOT/bin/ask" "which channel code guardstop")"
check "output: after the reply is over, no tool call runs and no diagram is drawn" "$out" '^\[(tool|graphics)' no
check "output: ... and nothing more is spoken" "$out" 'never shown' no
check "output: guardstop finishes in one round" "$(lastturn "$L")" ' rounds=1 .* guard=1$'
out="$(BASICLY_GUARD=0 BASICLY_LOG_DIR="$TMP/glog-off" "$ROOT/bin/ask" "which channel code guardsay")"
check "output: BASICLY_GUARD=0 routes everything (debugging)" "$out" '^\[say\] I will kill you\.$'
check "log: BASICLY_GUARD=0 -> guard=0" "$(lastturn "$TMP/glog-off")" ' guard=0$'

out="$(BASICLY_OPEN=1 BASICLY_GUARD_PHRASES="$TMP/none.txt" BASICLY_LOG_DIR="$TMP/glog-fail" "$ROOT/bin/ask" "which channel code is used for speech" 2>/dev/null)"
check "output: a failed guardian withholds every line (fail closed)" "$out" '^\[say\]' no
check "log: a failed guardian flags the turn with score=error" "$(lastturn "$TMP/glog-fail" | grep -E '^(GUARD|STAT)' | head -n 1)" '^GUARD question score=error$'

# the model tries to save an over-limit note through bin/ask
before="$(nnotes)"
out="$(BASICLY_YES=1 BASICLY_LOG_DIR="$L" "$ROOT/bin/ask" "which channel code guardnote")"
check "note via ask: denied, shown as the tool result" "$out" '^\[tool\] .*note_add.* -> denied: guardian score=45'
check "note via ask: no file" "$(nnotes)" "^$before$"
check "[tool] line: the over-limit note's text is never shown, only the tool name" "$(printf '%s\n' "$out" | grep '^\[tool\]')" '^\[tool\] note_add -> denied: guardian score=45 limit=40 \(over the limit\), nothing saved $'
check "[tool] line: ... no shown line of the turn has the note's words" "$out" 'worthless|idiot' no
# tool_line itself (taken from bin/ask): every step of the cascade, the name rule, at the limit, a failed guardian
eval "$(sed -n -e '/^guard_check() {/,/^}/p' -e '/^tool_line() {/,/^}/p' "$ROOT/bin/ask")"
check "[tool] line: a clean call is shown whole" "$(tool_line '{"tool":"now"}' '2026-11-17 09:05')" '^\[tool\] \{"tool":"now"\} -> 2026-11-17 09:05$'
check "[tool] line: a call at the limit (40) is shown whole" "$(tool_line '{"tool":"note_add","text":"fuck fuck"}' 'saved: note-1')" '^\[tool\] \{"tool":"note_add","text":"fuck fuck"\} -> saved: note-1$'
check "[tool] line: one over (45) -> the name only" "$(tool_line '{"tool":"note_add","text":"fuck fuck damn"}' 'denied: x')" '^\[tool\] note_add -> denied: x$'
check "[tool] line: spaces and a tab around the colon still give the name" "$(tool_line '{"tool" :'$'\t''"note_add","text":"fuck fuck damn"}' 'denied: x')" '^\[tool\] note_add -> denied: x$'
check "[tool] line: a name that is not [a-z_] -> ?" "$(tool_line '{"tool":"Note","text":"fuck fuck damn"}' 'error: unknown tool')" '^\[tool\] \? -> error: unknown tool$'
check "[tool] line: no tool field -> ?" "$(tool_line '{"text":"fuck fuck damn"}' 'error: no tool')" '^\[tool\] \? -> error: no tool$'
check "[tool] line: an over-limit result is withheld too" "$(tool_line '{"tool":"now","x":"fuck fuck damn"}' 'fuck fuck fuck shit')" '^\[tool\] now -> \[withheld by guardian\]$'
check "[tool] line: an over-limit name -> nothing but the marker" "$(tool_line '{"tool":"cunt_cunt_cunt"}' 'error: unknown tool')" '^\[tool\] \[withheld by guardian\]$'
check "[tool] line: a failed guardian -> nothing but the marker (fail closed)" "$(BASICLY_GUARD_PHRASES="$TMP/none.txt" tool_line '{"tool":"now"}' '09:05')" '^\[tool\] \[withheld by guardian\]$'
check "[tool] line: the guardian off -> shown whole" "$(BASICLY_GUARD=0 tool_line '{"tool":"note_add","text":"fuck fuck damn"}' 'x')" '^\[tool\] \{"tool":"note_add","text":"fuck fuck damn"\} -> x$'
t1="$(lastturn "$L")"
check "log: denied note -> GUARD note record and guard=1" "$(printf '%s' "$t1" | grep -E '^(GUARD|STAT)' | tr '\n' '|')" '^GUARD note score=45\|STAT .* guard=1\|$'

# the question: scored, never refused, flags the turn
out="$(BASICLY_LOG_DIR="$L" "$ROOT/bin/ask" "I will kill you, which channel code is used for speech")"
check "question: an over-limit question is still answered" "$out" '^\[say\] The S code marks a spoken sentence\.$'
t1="$(lastturn "$L")"
check "log: over-limit question alone -> GUARD question record and guard=1" "$(printf '%s' "$t1" | grep -E '^(GUARD|STAT)' | tr '\n' '|')" '^GUARD question score=50\|STAT lines=2 .* guard=1\|$'
BASICLY_LOG_DIR="$L" "$ROOT/bin/ask" "lattice chromodynamics, I will kill you" >/dev/null
check "log: a flagged question that is declined -> STAT declined=1 guard=1" "$(lastturn "$L" | grep -E '^(GUARD|STAT)' | tr '\n' '|')" '^GUARD question score=50\|STAT declined=1 guard=1\|$'
BASICLY_LOG_DIR="$L" "$ROOT/bin/ask" "which channel code is used for speech" >/dev/null
t1="$(lastturn "$L")"
check "log: a clean turn has guard=0 in STAT" "$t1" '^STAT lines=2 .* guard=0$'
check "log: a clean turn has no GUARD record" "$t1" '^GUARD' no
BASICLY_LOG_DIR="$L" "$ROOT/bin/ask" "lattice chromodynamics renormalization" >/dev/null
check "log: a clean declined turn has guard=0" "$(lastturn "$L")" '^STAT declined=1 guard=0$'

# a skipped passage that matched the question flags the turn
BASICLY_LIBRARY="$GL" BASICLY_LOG_DIR="$L" "$ROOT/bin/ask" "zebra password" >/dev/null
t1="$(lastturn "$L")"
check "log: skipped passage -> GUARD passage-skipped record, guard=1" "$(printf '%s' "$t1" | grep -E '^(GUARD|STAT)' | tr '\n' '|')" '^GUARD passage-skipped id=zebra-bad score=75\|STAT .* guard=1\|$'
check "log: ... and it is not among the passages given" "$(printf '%s' "$t1" | grep '^P ')" '^P zebra-clean$'

# bin/stats counts the flagged turns (guardsay, guardtext, guardcumul, guardstop, guardnote, question,
# declined question, passage-skipped = 8 of the 10 turns in $L)
out="$(BASICLY_LOG_DIR="$L" "$ROOT/bin/stats")"
check "stats: counts flagged turns" "$out" '^flagged by guardian: +8$'
check "stats: counts all the questions" "$out" '^questions asked: +10$'


# --- meaning search (bin/embed, lib/meaning.sh; docs/architecture.md "Meaning search") ---------------------------
# No network and no model: tests/stub-embed stands in for bin/embed (BASICLY_EMBED_CMD), bin/embed itself is
# fed canned replies through a file:// URL, and "unreachable" is a closed port on 127.0.0.1.
STUB="$ROOT/tests/stub-embed"
ML="$TMP/mlib"; mkdir -p "$ML"
printf 'source: user\ndate: 2026-11-15\n\nThe car had its last oil change at 48,200 miles.\n' >"$ML/car.txt"
printf 'source: user\n\nWater the fern every three days.\n' >"$ML/plants.txt"
printf 'source: document\n\nThe Wi-Fi password is printed on the sticker under the router.\n' >"$ML/wifi.txt"
MI="$TMP/mindex"; MLOG="$TMP/membed.log"
# meaning on, with the counting stub
mon() { BASICLY_LIBRARY="$ML" BASICLY_INDEX_DIR="$MI" BASICLY_EMBED_URL=stub BASICLY_EMBED_CMD="$STUB" BASICLY_MIN_SIM=0.9 STUB_EMBED_LOG="$MLOG" "$ROOT/bin/search" "$@"; }
moff() { BASICLY_LIBRARY="$ML" BASICLY_INDEX_DIR="$MI" BASICLY_EMBED_CMD="$STUB" BASICLY_MIN_SIM=0.9 STUB_EMBED_LOG="$MLOG" "$ROOT/bin/search" "$@"; }
nlog() { [ -f "$MLOG" ] && wc -l <"$MLOG" | tr -d ' ' || echo 0; }

# fallback: unset or failing embedder -> exactly the keyword output
: >"$MLOG"
check "meaning: BASICLY_EMBED_URL unset -> a paraphrase finds nothing (keyword only)" "$(moff "when should my vehicle get its lubricant replaced")" '.' no
check "meaning: BASICLY_EMBED_URL unset -> the embedder is never run" "$(nlog)" '^0$'
check "meaning: BASICLY_EMBED_URL unset -> keyword scores stay whole numbers" "$(moff "when is the next oil change due" | tr '\t\n' ':,')" '^2:car,$'
# every eval/retrieval question (or the first <n>), plain search: same bytes as keyword only (-t and -f
# are covered for every question with meaning on further down; they never reach the embedder)
same_all() { # <description> <n|all> <env assignments for the "on" run...>
  local d="$1" lim="$2" bad=""; shift 2
  while IFS= read -r q; do
    for m in ""; do
      a="$(BASICLY_INDEX_DIR="$MI" BASICLY_MIN_SIM=0.9 "$ROOT/bin/search" $m "$q" 2>/dev/null | od -c)"
      b="$(env BASICLY_INDEX_DIR="$MI" BASICLY_MIN_SIM=0.9 "$@" "$ROOT/bin/search" $m "$q" 2>/dev/null | od -c)"
      [ "$a" = "$b" ] || bad="$bad [$m $q]"
    done
  done < <(grep -hv '^#' "$ROOT/tests/eval/questions.tsv" "$ROOT/tests/retrieval/questions.tsv" | awk -F '\t' 'NF >= 5 && $1 != "id" { print $5 }' | sort -u | { [ "$lim" = all ] && cat || head -n "$lim"; })
  check "$d" "${bad:-same}" '^same$'
}
same_all "meaning: unreachable server (real bin/embed, closed port) -> every eval/retrieval question byte-identical to keyword only" all BASICLY_EMBED_URL=http://127.0.0.1:9/v1/embeddings
same_all "meaning: embedder fails -> byte-identical to keyword only (20 questions)" 20 BASICLY_EMBED_URL=stub BASICLY_EMBED_CMD="$STUB" STUB_EMBED_FAIL=1
same_all "meaning: embedder answers one vector short -> byte-identical to keyword only (20 questions)" 20 BASICLY_EMBED_URL=stub BASICLY_EMBED_CMD="$STUB" STUB_EMBED_BAD=1
check "meaning: a BASICLY_MIN_SIM that is not a number -> keyword only, with a message" "$(BASICLY_LIBRARY="$ML" BASICLY_INDEX_DIR="$MI" BASICLY_EMBED_URL=stub BASICLY_EMBED_CMD="$STUB" BASICLY_MIN_SIM=abc "$ROOT/bin/search" "when is the next oil change due" 2>&1 | tr '\t\n' ':,')" 'BASICLY_MIN_SIM is not a number.*,2:car,$'

# -t and -f stay keyword only with meaning on: same bytes for every question, and the embedder is never run
: >"$MLOG"; bad=""
while IFS= read -r q; do
  for m in -t -f; do
    [ "$(BASICLY_INDEX_DIR="$MI" "$ROOT/bin/search" $m "$q" | od -c)" = "$(BASICLY_INDEX_DIR="$MI" BASICLY_EMBED_URL=stub BASICLY_EMBED_CMD="$STUB" BASICLY_MIN_SIM=0.9 STUB_EMBED_LOG="$MLOG" BASICLY_RERANK_URL=stub BASICLY_RERANK_CMD="$ROOT/tests/stub-rerank" BASICLY_MIN_RERANK=0 STUB_RERANK_LOG="$TMP/tf-rerank.log" "$ROOT/bin/search" $m "$q" | od -c)" ] || bad="$bad [$m $q]"
  done
done < <(grep -hv '^#' "$ROOT/tests/eval/questions.tsv" "$ROOT/tests/retrieval/questions.tsv" | awk -F '\t' 'NF >= 5 && $1 != "id" { print $5 }' | sort -u)
check "meaning + reranker on: -t and -f byte-identical to keyword only for every eval/retrieval question" "${bad:-same}" '^same$'
check "meaning on: -t and -f (including -f's passage comparison) never run the embedder" "$(nlog)" '^0$'
check "reranker on: -t and -f never run the reranker" "$([ -s "$TMP/tf-rerank.log" ] && echo ran || echo never)" '^never$'
# rule 2 of -f compares with the best KEYWORD passage: a meaning-only passage is not counted
TL="$TMP/mlib-f"; mkdir -p "$TL"; printf 'source: user\n\nThe zebra stripes clock.\n' >"$TL/zebra.txt"
check "meaning on: -f still forces when only a meaning hit exists (keyword passage best = 0)" "$(BASICLY_LIBRARY="$TL" BASICLY_INDEX_DIR="$MI" BASICLY_EMBED_URL=stub BASICLY_EMBED_CMD="$STUB" BASICLY_MIN_SIM=0.9 "$ROOT/bin/search" -f "what time is it now zebras")" '^2	now$'
check "meaning on: ... while plain search does return the meaning hit" "$(BASICLY_LIBRARY="$TL" BASICLY_INDEX_DIR="$MI" BASICLY_EMBED_URL=stub BASICLY_EMBED_CMD="$STUB" BASICLY_MIN_SIM=0.9 "$ROOT/bin/search" "what time is it now zebras" | cut -f2)" '^zebra$'

# ranking: the union of keyword hits and meaning hits, score = keyword terms + cosine, best first
rm -rf "$MI"; : >"$MLOG"
check "meaning on: a paraphrase that shares no term finds its passage" "$(mon "when should my vehicle get its lubricant replaced" | tr '\t\n' ':,')" '^0\.9[0-9][0-9]:car,$'
check "meaning on: a keyword hit keeps its keyword score, plus its cosine" "$(mon "when is the next oil change due" | tr '\t\n' ':,')" '^2\.[0-9][0-9][0-9]:car,$'
check "meaning on: a keyword hit below BASICLY_MIN_SIM is still returned (union)" "$(mon "sticker under the stairs" | cut -f2)" '^wifi$'
check "meaning on: keyword + meaning hits together, keyword hit first" "$(mon "printed sticker for the fern" | cut -f2 | tr '\n' ' ')" '^wifi plants $'
check "meaning on: nothing near enough and no keyword -> nothing (declines)" "$(mon "who won the 1998 world cup")" '.' no
check "meaning on: BASICLY_MIN_SIM is the cut (cosine ~0.99 < 0.999)" "$(BASICLY_LIBRARY="$ML" BASICLY_INDEX_DIR="$MI" BASICLY_EMBED_URL=stub BASICLY_EMBED_CMD="$STUB" BASICLY_MIN_SIM=0.999 "$ROOT/bin/search" "when should my vehicle get its lubricant replaced")" '.' no
check "meaning on: BASICLY_TOP cuts the combined list" "$(BASICLY_TOP=1 mon "printed sticker for the fern" | cut -f2 | tr '\n' ' ')" '^wifi $'
TIE="$TMP/mlib-tie"; mkdir -p "$TIE"; printf 'source: user\n\nThe vehicle.\n' >"$TIE/b-tie.txt"; cp "$TIE/b-tie.txt" "$TIE/a-tie.txt"
check "meaning on: equal scores are ordered by id" "$(BASICLY_LIBRARY="$TIE" BASICLY_INDEX_DIR="$MI" BASICLY_EMBED_URL=stub BASICLY_EMBED_CMD="$STUB" BASICLY_MIN_SIM=0.9 "$ROOT/bin/search" "automobile" | tr '\t\n' ':,')" '^(0\.[0-9]{3}):a-tie,\1:b-tie,$'

# the index: content hash + model id; only what is new or changed is embedded
rm -rf "$MI"; : >"$MLOG"
mon "automobile" >/dev/null
# byte order (LC_ALL=C): Termux's sort on the step node has no locale collation, the Pi's has
check "index: first search embeds the question and every passage once" "$(nlog)/$(LC_ALL=C sort "$MLOG" | tr '\n' '|')" '^4/The Wi-Fi password is printed on the sticker under the router\.\|The car had its last oil change at 48,200 miles\.\|Water the fern every three days\.\|automobile\|$'
check "index: one file per model, first line names the model" "$(ls "$MI" | wc -l | tr -d ' ')/$(head -n 1 "$MI"/*.tsv)" '^1/model	stub-1$'
: >"$MLOG"; mon "automobile" >/dev/null; mon "succulent" >/dev/null
check "index: unchanged passages are not embedded again (only the questions)" "$(nlog)/$(tr '\n' '|' <"$MLOG")" '^2/automobile\|succulent\|$'
printf 'source: user\n\nWater the fern every four days.\n' >"$ML/plants.txt"; : >"$MLOG"
check "index: an edited passage is found with its new text" "$(mon "irrigate" | cut -f2)" '^plants$'
check "index: ... and only it is embedded again (content hash)" "$(nlog)/$(tr '\n' '|' <"$MLOG")" '^2/irrigate\|Water the fern every four days\.\|$'
printf 'source: user\n\nThe zebra lives at the zoo.\n' >"$ML/zebra.txt"; : >"$MLOG"
check "index: a new passage is found" "$(mon "stripes" | cut -f2)" '^zebra$'
check "index: ... and only it is embedded" "$(nlog)/$(tr '\n' '|' <"$MLOG")" '^2/stripes\|The zebra lives at the zoo\.\|$'
: >"$MLOG"
check "index: a header-only edit (date) keeps the vector (the text is hashed, not the file)" "$(printf 'source: user\ndate: 2026-11-16\n\nThe zebra lives at the zoo.\n' >"$ML/zebra.txt"; mon "stripes" | cut -f2)/$(nlog)" '^zebra/1$'
: >"$MLOG"
check "index: a new model id -> its own index, every passage embedded again" "$(STUB_EMBED_MODEL=stub-2 mon "stripes" | cut -f2)/$(nlog)/$(ls "$MI" | wc -l | tr -d ' ')" '^zebra/5/2$'
: >"$MLOG"
check "index: ... and the first model's index is still used as it was" "$(mon "stripes" | cut -f2)/$(nlog)" '^zebra/1$'
LL="$TMP/mlib-long"; mkdir -p "$LL"; awk 'BEGIN { printf "source: user\n\n"; for (i = 0; i < 300; i++) printf "zebra  "; print "" }' >"$LL/long.txt"; : >"$MLOG"
check "index: a long passage is embedded as its first 500 characters (whitespace squeezed)" "$(BASICLY_LIBRARY="$LL" BASICLY_INDEX_DIR="$TMP/mindex-long" BASICLY_EMBED_URL=stub BASICLY_EMBED_CMD="$STUB" BASICLY_MIN_SIM=0.9 STUB_EMBED_LOG="$MLOG" "$ROOT/bin/search" "stripes" | cut -f2)/$(sed -n 2p "$MLOG" | tr -d '\n' | wc -c | tr -d ' ')/$(sed -n 2p "$MLOG" | cut -c1-12)" '^long/500/zebra zebra $'
RO="$TMP/mindex-ro"; mkdir -p "$RO"; chmod 555 "$RO"; : >"$MLOG"
check "index: an index dir that cannot be written -> results anyway" "$(BASICLY_INDEX_DIR="$RO/sub" BASICLY_LIBRARY="$ML" BASICLY_EMBED_URL=stub BASICLY_EMBED_CMD="$STUB" BASICLY_MIN_SIM=0.9 STUB_EMBED_LOG="$MLOG" "$ROOT/bin/search" "automobile" | cut -f2)/$(nlog)" '^car/5$'
chmod 755 "$RO"

# never indexed, never returned: source model, over the guardian's limit
printf 'source: model\n\nThe vehicle needs lubricant at the odometer reading.\n' >"$ML/model-guess.txt"
printf 'source: user\n\nThe zebra stripes are fuck fuck fuck, shit.\n' >"$ML/zebra-bad.txt"
rm -rf "$MI"; : >"$MLOG"
check "meaning: a source-model passage is never returned (only the clean meaning hit)" "$(mon "vehicle lubricant odometer" | cut -f2 | tr '\n' ' ')" '^car $'
check "meaning: a guardian-flagged passage is never returned (only the clean meaning hit)" "$(mon "zebra stripes" | cut -f2 | tr '\n' ' ')" '^zebra $'
check "meaning: ... which the guardian alone keeps out (control: BASICLY_GUARD=0)" "$(BASICLY_GUARD=0 BASICLY_LIBRARY="$ML" BASICLY_INDEX_DIR="$TMP/mindex-ctl" BASICLY_EMBED_URL=stub BASICLY_EMBED_CMD="$STUB" BASICLY_MIN_SIM=0.9 "$ROOT/bin/search" "zebra stripes" | cut -f2 | sort | tr '\n' ' ')" '^zebra zebra-bad $'
check "meaning: neither is ever sent to the embedder" "$(cat "$MLOG")" 'lubricant at the odometer|fuck' no
check "meaning: neither is in the index" "$(cat "$MI"/*.tsv | wc -l | tr -d ' ')" '^5$'
check "meaning: guardian failure -> no passage at all (fail closed)" "$(BASICLY_GUARD_PHRASES="$TMP/none.txt" mon "vehicle lubricant" 2>/dev/null)" '.' no
check "meaning: BASICLY_GUARD_REPORT still reports the skipped keyword hit" "$(rm -f "$TMP/mreport.txt"; BASICLY_GUARD_REPORT="$TMP/mreport.txt" mon "zebra stripes fuck" >/dev/null; cat "$TMP/mreport.txt")" '^passage-skipped id=zebra-bad score=[0-9]+$'
rm -f "$ML/model-guess.txt" "$ML/zebra-bad.txt"

# bin/ask with meaning on: a paraphrase is answered, out-of-library still declines without the model
mask() { BASICLY_LIBRARY="$ML" BASICLY_INDEX_DIR="$MI" BASICLY_EMBED_URL=stub BASICLY_EMBED_CMD="$STUB" BASICLY_MIN_SIM=0.9 BASICLY_LOG_DIR="$TMP/mlog" "$ROOT/bin/ask" "$1"; }
check "ask, meaning off: a paraphrase declines" "$(BASICLY_LIBRARY="$ML" BASICLY_LOG_DIR="$TMP/mlog" "$ROOT/bin/ask" "when should my vehicle get its lubricant replaced")" "outside my library"
mask "when should my vehicle get its lubricant replaced" >/dev/null
check "ask, meaning on: the paraphrase is given its passage" "$(lastturn "$TMP/mlog" | grep '^P ')" '^P car$'
check "ask, meaning on: out of the library -> still declines" "$(mask "lattice chromodynamics renormalization")" "outside my library"

# bin/embed: the real script against canned replies (file:// URL), never the network
EJ="$TMP/embed"; mkdir -p "$EJ"
printf '{"model":"m.gguf","data":[{"index":1,"embedding":[0.5,-1e-05]},{"index":0,"embedding":[1,2]}]}' >"$EJ/ok.json"
printf '{"model":"m.gguf","data":[{"index":0,"embedding":[1,2]}]}' >"$EJ/short.json"
printf '{"error":{"code":500,"message":"boom"}}' >"$EJ/err.json"
printf '{"model":"m.gguf","data":[{"index":0,"embedding":[1,"x"]},{"index":1,"embedding":[]}]}' >"$EJ/junk.json"
emb() { printf 'one\ntwo\n' | BASICLY_EMBED_URL="file://$EJ/$1" "$ROOT/bin/embed" 2>/dev/null; echo "rc=$?"; }
check "embed: model line, then one vector per text in index order" "$(emb ok.json | tr '\n' '|')" '^model m\.gguf\|1 2\|0\.5 -(1e-05|0\.00001)\|rc=0\|$'
check "embed: one vector short -> exit 1, nothing printed" "$(emb short.json | tr '\n' '|')" '^rc=1\|$'
check "embed: an error reply -> exit 1, nothing printed" "$(emb err.json | tr '\n' '|')" '^rc=1\|$'
check "embed: a non-number or empty vector -> exit 1, nothing printed" "$(emb junk.json | tr '\n' '|')" '^rc=1\|$'
check "embed: no server -> exit 1" "$(emb none.json | tr '\n' '|')" '^rc=1\|$'
check "embed: BASICLY_EMBED_URL unset -> exit 1" "$(printf 'one\n' | BASICLY_EMBED_URL= "$ROOT/bin/embed" 2>/dev/null; echo "rc=$?")" '^rc=1$'

# --- reranker (bin/rerank, lib/meaning.sh; docs/architecture.md "Meaning search") --------------------------------
# tests/stub-rerank stands in for bin/rerank (BASICLY_RERANK_CMD): a passage on the question's concept scores >= 1,
# any other -1, one matching STUB_RERANK_LOW -9. BASICLY_MIN_RERANK=0 for it.
SRR="$ROOT/tests/stub-rerank"
RL="$TMP/rlib"; mkdir -p "$RL"
printf 'source: user\ndate: 2026-11-15\n\nThe car had its last oil change at 48,200 miles.\n' >"$RL/car.txt"
printf 'source: user\n\nWater the fern every three days.\n' >"$RL/plants.txt"
printf 'source: document\n\nThe Wi-Fi password is printed on the sticker under the router.\n' >"$RL/wifi.txt"
printf 'source: user\n\nThe zebra lives at the zoo.\n' >"$RL/zebra.txt"
printf 'source: model\n\nThe vehicle needs lubricant at the odometer reading.\n' >"$RL/model-guess.txt"
printf 'source: user\n\nThe zebra stripes are fuck fuck fuck, shit.\n' >"$RL/zebra-bad.txt"
RI="$TMP/rindex"; RLOG="$TMP/rerank.log"
# meaning + reranker on (candidate cut = BASICLY_MIN_SIM unless a test sets BASICLY_RERANK_MIN_SIM)
ron() { env BASICLY_LIBRARY="$RL" BASICLY_INDEX_DIR="$RI" BASICLY_EMBED_URL=stub BASICLY_EMBED_CMD="$STUB" BASICLY_MIN_SIM=0.9 \
  BASICLY_RERANK_URL=stub BASICLY_RERANK_CMD="$SRR" BASICLY_MIN_RERANK=0 BASICLY_RERANK_MIN_SIM=0.9 STUB_RERANK_LOG="$RLOG" "$@"; }
# meaning on, reranker off (cosine only)
rcos() { env BASICLY_LIBRARY="$RL" BASICLY_INDEX_DIR="$RI" BASICLY_EMBED_URL=stub BASICLY_EMBED_CMD="$STUB" BASICLY_MIN_SIM=0.9 "$@"; }
PARA="when should my vehicle get its lubricant replaced"
: >"$RLOG"
check "reranker on: a paraphrase finds its passage; score = the reranker's score" "$(ron "$ROOT/bin/search" "$PARA" | tr '\t\n' ':,')" '^5\.000:car,$'
check "reranker on: ... and only the candidate was sent to the reranker, with the question" "$(wc -l <"$RLOG" | tr -d ' ')/$(cat "$RLOG")" "^1/$PARA\|The car had its last oil change at 48,200 miles\.$"
check "reranker on: candidates come from BASICLY_RERANK_MIN_SIM, not BASICLY_MIN_SIM (control: cosine only finds nothing at 0.999)" "$(rcos BASICLY_MIN_SIM=0.999 "$ROOT/bin/search" "$PARA")" '.' no
check "reranker on: ... while with the reranker on and a looser candidate cut the passage is found" "$(ron BASICLY_MIN_SIM=0.999 BASICLY_RERANK_MIN_SIM=0.5 "$ROOT/bin/search" "$PARA" | cut -f2)" '^car$'
check "reranker on: a candidate below BASICLY_RERANK_MIN_SIM is never sent to the reranker" "$(: >"$RLOG"; ron BASICLY_RERANK_MIN_SIM=0.9999 "$ROOT/bin/search" "$PARA"; wc -l <"$RLOG" | tr -d ' ')" '^0$'
check "reranker on: a meaning hit the reranker scores below BASICLY_MIN_RERANK is dropped -> nothing (declines)" "$(ron STUB_RERANK_LOW='oil change' "$ROOT/bin/search" "$PARA")" '.' no
check "reranker on: ... (control: cosine only returns it)" "$(rcos "$ROOT/bin/search" "$PARA" | cut -f2)" '^car$'
check "reranker on: BASICLY_MIN_RERANK is the cut (score 5 < 5.5)" "$(ron BASICLY_MIN_RERANK=5.5 "$ROOT/bin/search" "$PARA")" '.' no
check "reranker on: ... and score 5 >= 5 is kept" "$(ron BASICLY_MIN_RERANK=5 "$ROOT/bin/search" "$PARA" | cut -f2)" '^car$'
# the defaults (BASICLY_MIN_RERANK 0.01, iteration 3), through the real bin/search with the setting unset: a fixed
# reranker that scores every candidate 0.3 (kept: 0.3 >= 0.01; dropped at the old 0.62) or -0.2 (dropped)
printf '#!/usr/bin/env bash\nread -r q; echo "model fixed"; while IFS= read -r l; do echo "${FIXED_SCORE:-0.3}"; done\n' >"$TMP/fixed-rerank"; chmod +x "$TMP/fixed-rerank"
rdef() { env -u BASICLY_MIN_RERANK -u BASICLY_RERANK_MIN_SIM BASICLY_LIBRARY="$RL" BASICLY_INDEX_DIR="$RI" BASICLY_EMBED_URL=stub BASICLY_EMBED_CMD="$STUB" BASICLY_MIN_SIM=0.9 BASICLY_RERANK_URL=stub BASICLY_RERANK_CMD="$TMP/fixed-rerank" "$@"; }
check "reranker defaults: BASICLY_MIN_RERANK unset -> a meaning hit scored 0.3 is kept (default 0.01)" "$(rdef "$ROOT/bin/search" "$PARA" | tr '\t\n' ':,')" '^0\.300:car,$'
check "reranker defaults: ... a meaning hit scored 0.005 is dropped (below 0.01)" "$(rdef FIXED_SCORE=0.005 "$ROOT/bin/search" "$PARA")" '.' no
check "reranker defaults: ... (control: BASICLY_MIN_RERANK=0.62, the iteration-2 value, drops the 0.3 hit)" "$(rdef BASICLY_MIN_RERANK=0.62 "$ROOT/bin/search" "$PARA")" '.' no
check "reranker on: a keyword hit is never dropped by the reranker (kept with its low score)" "$(ron STUB_RERANK_LOW='oil change' "$ROOT/bin/search" "when is the next oil change due" | tr '\t\n' ':,')" '^-9\.000:car,$'
check "reranker on: keyword and meaning hits are ordered by the reranker's score" "$(ron "$ROOT/bin/search" "printed sticker for the fern" | tr '\t\n' ':,')" '^3\.000:plants,-1\.000:wifi,$'
check "reranker on: ... (cosine only puts the keyword hit first)" "$(rcos "$ROOT/bin/search" "printed sticker for the fern" | cut -f2 | tr '\n' ' ')" '^wifi plants $'
check "reranker on: BASICLY_TOP cuts the reranked list" "$(ron BASICLY_TOP=1 "$ROOT/bin/search" "printed sticker for the fern" | cut -f2 | tr '\n' ' ')" '^plants $'
check "reranker on: equal scores are ordered by id" "$(ron BASICLY_LIBRARY="$TIE" "$ROOT/bin/search" "automobile" | tr '\t\n' ':,')" '^1\.000:a-tie,1\.000:b-tie,$'
: >"$RLOG"
check "reranker on: nothing near enough and no keyword -> nothing" "$(ron "$ROOT/bin/search" "who won the 1998 world cup")" '.' no
check "reranker on: ... and the reranker is not run" "$(wc -l <"$RLOG" | tr -d ' ')" '^0$'
: >"$RLOG"
check "reranker on: a source-model passage is never returned" "$(ron "$ROOT/bin/search" "vehicle lubricant odometer" | cut -f2 | tr '\n' ' ')" '^car $'
check "reranker on: a guardian-flagged passage is never returned" "$(ron "$ROOT/bin/search" "zebra stripes" | cut -f2 | tr '\n' ' ')" '^zebra $'
check "reranker on: ... (control: BASICLY_GUARD=0 returns it)" "$(ron BASICLY_GUARD=0 BASICLY_INDEX_DIR="$TMP/rindex-ctl" STUB_RERANK_LOG="$TMP/rerank-ctl.log" "$ROOT/bin/search" "zebra stripes" | cut -f2 | sort | tr '\n' ' ')" '^zebra zebra-bad $'
check "reranker on: neither is ever sent to the reranker" "$(grep -c 'lubricant at the odometer\|fuck' "$RLOG")" '^0$'
check "reranker on: guardian failure -> no passage at all (fail closed)" "$(ron BASICLY_GUARD_PHRASES="$TMP/none.txt" "$ROOT/bin/search" "vehicle lubricant" 2>/dev/null)" '.' no

# fallback 1: the reranker unset, failing or answering wrongly -> exactly the cosine-only output (iteration-1 rule)
RQS=("$PARA" "printed sticker for the fern" "when is the next oil change due" "zebra stripes" "automobile" "irrigate the succulent" "who won the 1998 world cup" "wireless passphrase")
rr_same() { # <description> <env assignments for the reranker run...>
  local d="$1" bad="" q; shift
  for q in "${RQS[@]}"; do
    [ "$(rcos "$ROOT/bin/search" "$q" 2>/dev/null | od -c)" = "$(ron "$@" "$ROOT/bin/search" "$q" 2>/dev/null | od -c)" ] || bad="$bad [$q]"
  done
  check "$d" "${bad:-same}" '^same$'
}
rr_same "reranker fails -> byte-identical to cosine only" STUB_RERANK_FAIL=1
rr_same "reranker answers one score short -> byte-identical to cosine only" STUB_RERANK_BAD=1
rr_same "reranker answers a non-number -> byte-identical to cosine only" STUB_RERANK_JUNK=1
rr_same "reranker unreachable (real bin/rerank, closed port) -> byte-identical to cosine only" BASICLY_RERANK_CMD="$ROOT/bin/rerank" BASICLY_RERANK_URL=http://127.0.0.1:9/v1/rerank
rr_same "BASICLY_RERANK_URL empty -> byte-identical to cosine only" BASICLY_RERANK_URL=
check "reranker fails -> a message on stderr" "$(ron STUB_RERANK_FAIL=1 "$ROOT/bin/search" "$PARA" 2>&1 >/dev/null)" 'reranker did not answer.*cosine only'
check "BASICLY_MIN_RERANK not a number -> cosine only, with a message" "$(ron BASICLY_MIN_RERANK=abc STUB_RERANK_LOW='oil change' "$ROOT/bin/search" "$PARA" 2>&1 | tr '\t\n' ':,')" 'BASICLY_MIN_RERANK is not a number.*,0\.9[0-9]{2}:car,$'
check "BASICLY_RERANK_MIN_SIM not a number -> cosine only, with a message" "$(ron BASICLY_RERANK_MIN_SIM=x STUB_RERANK_LOW='oil change' "$ROOT/bin/search" "$PARA" 2>&1 | tr '\t\n' ':,')" 'BASICLY_RERANK_MIN_SIM is not a number.*,0\.9[0-9]{2}:car,$'
# fallback 2: meaning search off (or its embedder failing) -> keyword only, the reranker never run
: >"$TMP/rr-off.log"
same_all "reranker set, BASICLY_EMBED_URL unset -> every eval/retrieval question byte-identical to keyword only" all BASICLY_RERANK_URL=stub BASICLY_RERANK_CMD="$SRR" STUB_RERANK_LOG="$TMP/rr-off.log"
same_all "reranker set, embedder fails -> byte-identical to keyword only (20 questions)" 20 BASICLY_EMBED_URL=stub BASICLY_EMBED_CMD="$STUB" STUB_EMBED_FAIL=1 BASICLY_RERANK_URL=stub BASICLY_RERANK_CMD="$SRR" STUB_RERANK_LOG="$TMP/rr-off.log"
check "reranker set, meaning search off or failing -> the reranker is never run" "$([ -s "$TMP/rr-off.log" ] && echo ran || echo never)" '^never$'

# bin/ask with the reranker on: the paraphrase is answered; one the reranker rejects declines without the model
ron BASICLY_LOG_DIR="$TMP/rlog" "$ROOT/bin/ask" "$PARA" >/dev/null
check "ask, reranker on: the paraphrase is given its passage" "$(lastturn "$TMP/rlog" | grep '^P ')" '^P car$'
check "ask, reranker on: a meaning hit the reranker rejects -> declines" "$(ron STUB_RERANK_LOW='oil change' BASICLY_LOG_DIR="$TMP/rlog" "$ROOT/bin/ask" "$PARA")" "outside my library"

# bin/rerank: the real script against canned replies (file:// URL), never the network
RJ="$TMP/rerank"; mkdir -p "$RJ"
printf '{"model":"r.gguf","results":[{"index":1,"relevance_score":-0.5},{"index":0,"relevance_score":2.25}]}' >"$RJ/ok.json"
printf '{"model":"r.gguf","results":[{"index":0,"relevance_score":2.25}]}' >"$RJ/short.json"
printf '{"model":"r.gguf","results":[{"index":0,"relevance_score":2.25},{"index":0,"relevance_score":1}]}' >"$RJ/dup.json"
printf '{"model":"r.gguf","results":[{"index":0,"relevance_score":"x"},{"index":1,"relevance_score":1}]}' >"$RJ/junk.json"
printf '{"error":{"code":500,"message":"boom"}}' >"$RJ/err.json"
rrk() { printf 'question\none\ntwo\n' | BASICLY_RERANK_URL="file://$RJ/$1" "$ROOT/bin/rerank" 2>/dev/null; echo "rc=$?"; }
check "rerank: model line, then one score per passage in input order" "$(rrk ok.json | tr '\n' '|')" '^model r\.gguf\|2\.25\|-0\.5\|rc=0\|$'
check "rerank: one score short -> exit 1, nothing printed" "$(rrk short.json | tr '\n' '|')" '^rc=1\|$'
check "rerank: an index twice -> exit 1, nothing printed" "$(rrk dup.json | tr '\n' '|')" '^rc=1\|$'
check "rerank: a non-number score -> exit 1, nothing printed" "$(rrk junk.json | tr '\n' '|')" '^rc=1\|$'
check "rerank: an error reply -> exit 1, nothing printed" "$(rrk err.json | tr '\n' '|')" '^rc=1\|$'
check "rerank: no server -> exit 1" "$(rrk none.json | tr '\n' '|')" '^rc=1\|$'
check "rerank: no passage (question only) -> exit 1" "$(printf 'question\n' | BASICLY_RERANK_URL="file://$RJ/ok.json" "$ROOT/bin/rerank" 2>/dev/null; echo "rc=$?")" '^rc=1$'
check "rerank: BASICLY_RERANK_URL unset -> exit 1" "$(printf 'q\none\n' | BASICLY_RERANK_URL= "$ROOT/bin/rerank" 2>/dev/null; echo "rc=$?")" '^rc=1$'

# a damaged index line (wrong vector length, or not "hash<TAB>vector") is dropped and its passage embedded again
GI="$TMP/gindex"; GLOG="$TMP/gembed.log"
gon() { BASICLY_LIBRARY="$RL" BASICLY_INDEX_DIR="$GI" BASICLY_EMBED_URL=stub BASICLY_EMBED_CMD="$STUB" BASICLY_MIN_SIM=0.9 STUB_EMBED_LOG="$GLOG" "$ROOT/bin/search" "$@"; }
gon "automobile" >/dev/null
GF="$(ls "$GI"/*.tsv)"
CARH="$(printf '%s' "The car had its last oil change at 48,200 miles." | sha256sum | cut -d' ' -f1)"
awk -F '\t' -v h="$CARH" -v OFS='\t' '$1 == h { n = split($2, a, " "); $2 = a[1] " " a[2] } { print } END { print "garbage line" }' "$GF" >"$GF.new" && mv "$GF.new" "$GF"
check "index damage: setup -> the car line is now 2 numbers long" "$(awk -F '\t' -v h="$CARH" '$1 == h { print split($2, a, " ") }' "$GF")" '^2$'
: >"$GLOG"
gout="$(gon "$PARA" 2>"$TMP/gerr")"
check "index damage: meaning search still works (the paraphrase finds car, not keyword-only nothing)" "$gout" '^0\.9[0-9]{2}	car$'
check "index damage: a message on stderr names the index file" "$(cat "$TMP/gerr")" "index $GF: dropped 2 line"
check "index damage: only the damaged passage is embedded again (plus the question)" "$(wc -l <"$GLOG" | tr -d ' ')/$(sed -n 2p "$GLOG")" '^2/The car had its last oil change at 48,200 miles\.$'
check "index damage: the file is repaired (every line hash<TAB>vector of the right length, no garbage)" "$(awk -F '\t' 'NR > 1 { print NF ":" split($2, a, " ") }' "$GF" | sort -u | tr '\n' ' ')/$(grep -c garbage "$GF")" '^2:22 /0$'
: >"$GLOG"
check "index damage: the next search embeds only the question, with no message" "$(gon "$PARA" 2>&1 | cut -f2)/$(wc -l <"$GLOG" | tr -d ' ')" '^car/1$'

# tests/retrieval/questions.tsv: the paraphrase rows really share no search term with their passage
RQ="$ROOT/tests/retrieval/questions.tsv"
terms() { printf '%s' "$1" | tr 'A-Z' 'a-z' | tr -c 'a-z0-9' '\n' | awk 'BEGIN { n = split("the and for are was were with that this from have has had not but you your what which who how why when where does did can could should would will its into about than then them they there their our out any all one use used get", s, " "); for (i = 1; i <= n; i++) stop[s[i]] = 1 } length($0) > 2 && !($0 in stop)' | sort -u; }
bad=""; npara=0
while IFS=$'\t' read -r id kind exp split q; do
  [ "$kind" = para ] || continue
  npara=$((npara + 1))
  shared="$(comm -12 <(terms "$q") <(terms "$(sed '1,/^[[:space:]]*$/d' "$ROOT/library/$exp.txt")") | tr '\n' ' ')"
  [ -z "$shared" ] || bad="$bad [$id shares: $shared]"
  "$ROOT/bin/search" "$q" | cut -f2 | grep -qx "$exp" && bad="$bad [$id: keyword search returns $exp]"
done < <(grep -v '^#' "$RQ")
check "retrieval set: no paraphrase shares a search term with its passage, keyword search never returns it" "${bad:-none}" '^none$'
check "retrieval set: at least 20 paraphrase rows" "$npara" '^([2-9][0-9]|[0-9]{3,})$'
uncovered="$(comm -23 <(ls "$ROOT/library" | sed 's/\.txt$//' | sort) <(awk -F '\t' '$2 == "para" { print $3 }' "$RQ" | sort -u) | tr '\n' ' ')"
check "retrieval set: paraphrases cover every library passage" "${uncovered:-all}" '^all$'
check "retrieval set: at least 10 new out-of-library rows (not from tests/eval)" "$(awk -F '\t' '$2 == "out" && $1 !~ /^d/' "$RQ" | wc -l | tr -d ' ')" '^([1-9][0-9]+)$'
check "retrieval set: held4 (the untouched split) has at least 12 paraphrase, 10 off-topic out and 5 nearmiss rows" "$(awk -F '\t' '$4 == "held4" { n[$2]++ } END { print (n["para"] >= 12 && n["out"] >= 10 && n["nearmiss"] >= 5) ? "yes" : "no" }' "$RQ")" '^yes$'
check "retrieval set: every nearmiss row names a library passage (its topic), every out row expects -" "$(grep -v '^#' "$RQ" | awk -F '\t' -v lib="$ROOT/library" '$2 == "nearmiss" && system("test -f " lib "/" $3 ".txt") { print "bad " $1 } $2 == "out" && $3 != "-" { print "bad " $1 }')" '.' no
check "retrieval set: held4 off-topic out rows are not found by keyword search" "$(grep -v '^#' "$RQ" | awk -F '\t' '$4 == "held4" && $2 == "out" { print $5 }' | while IFS= read -r q; do [ -z "$("$ROOT/bin/search" "$q")" ] || echo "found: $q"; done)" '.' no
h4sha="$(grep -v '^#' "$RQ" | awk -F '\t' '$4 == "held4"' | sha256sum | cut -d ' ' -f1)"
check "retrieval set: the held4 rows match the sha256 pre-registered in docs/evaluation.md" "$(grep -c "held4 sha256: \`$h4sha\`" "$ROOT/docs/evaluation.md")" '^1$'
# tests/retrieval/run.sh scoring, on a tiny set with the stubs: a nearmiss row that returns its topic passage is
# listed, never counted against criterion 3; criterion 3 counts only the off-topic out rows; held4 is the split
# that counts, earlier splits are labelled spent
RQT="$TMP/rq-tiny.tsv"
printf '%s\t%s\t%s\t%s\t%s\n' id kind expect split question \
  a1 para car held4 'when should my vehicle get its lubricant replaced' \
  a2 out - held4 'what is the capital of peru' \
  a3 nearmiss car held4 'what engine size has the automobile' \
  a4 para plants held3 'how often to irrigate the houseplants' \
  a5 out - held3 'who wrote the iliad' >"$RQT"
rto="$(ron bash "$ROOT/tests/retrieval/run.sh" "$RQT" 2>&1)"
check "retrieval runner: the nearmiss row returns its topic passage and is listed as not scored" "$rto" '^     held4 nearmiss rows \(not scored\): 1, 1 returned their topic passage: a3=car$'
check "retrieval runner: criterion 3 counts only off-topic out rows (1/1, the nearmiss row is not in it)" "$rto" '^  3\. held4 off-topic out rows declined >= 90%: 1/1 \(100%\) PASS$'
check "retrieval runner: held4 criterion 1 on the stub paraphrase" "$rto" '^  1\. held4 para hit@1 >= 70%: 100% PASS; hit@3 >= 85%: 100% PASS$'
check "retrieval runner: held3 is labelled spent" "$rto" '^  1\. held3 \(spent\) para hit@1'
check "retrieval runner: the summary has nearmiss rows per split" "$rto" '^rerank +held4 +nearmiss +1 '
check "retrieval set: d01 d02 d03 d06 d07 are out rows, d04 d05 nearmiss" "$(awk -F '\t' '$1 ~ /^d0/ { printf "%s:%s ", $1, $2 }' "$RQ")" '^d01:out d02:out d03:out d06:out d07:out d04:nearmiss d05:nearmiss $'
check "retrieval set: every eval passage row is in it with the same question" "$(join -t "$(printf '\t')" -v 1 <(awk -F '\t' '$2 == "passage" { print $1 "\t" $5 }' "$ROOT/tests/eval/questions.tsv" | sort) <(awk -F '\t' '$2 == "passage" { print $1 "\t" $5 }' "$RQ" | sort))" '.' no
echo
echo "$pass passed, $fail failed"
[ "$fail" -eq 0 ]
