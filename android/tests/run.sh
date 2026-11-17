#!/bin/sh
# tests/run.sh -- basicly/android's tests. Runs ON A STEP NODE (a phone's Termux javac + java + bash +
# jq), never on the Pi. From the Pi, use:   basicly/android/build.sh test
# (which ships ALL of basicly/ to $BASICLY_STEP_NODE with step-build.sh and runs `sh android/tests/run.sh` there).
#
#  1. compiles the pure-Java core WITHOUT android.jar (proves it depends on java.* only)
#  2. PureLogicTest (RunReport, Headless, ModelLocator) + CoreTest (the bin/ask port, with MockModel)
#     + GatingTest, M3Test (device tools, device-state rule, cancel, confirm dialog logic, voice), TuningTest,
#     M4Test (xdot parser on real libbasicly-gv.so output, fit, the Graphviz sink, the G path through ask, fuzz),
#     GuardTest (the guardian: bin/guard parity over tests/fixtures/guard, search, note_add, output, conversation)
#  3. parity with basicly's shell code, over the same files:
#       search  : bin/search, bin/search -t and bin/search -f (tool gating) vs Java Search, tests/parity-questions.txt, a fixture library
#       prompt  : the messages bin/ask pipes to BASICLY_MODEL_CMD vs Java Prompt, byte for byte
#       log     : bin/ask's log vs the Java pipeline's log, both with tests/mock-model's replies
#       stats   : bin/stats vs Java LogStats, on both logs
#       guard   : tests/guard-fixture.sh (bin/guard, this node's awk) reproduces the checked-in fixture GuardTest compares with
#       [tool]  : bin/ask's tool_line (tests/toolline-fixture.sh) vs Basicly.toolLine over tests/fixtures/guard/toollines.txt
#       now     : tools/now (`date`) vs the Java now tool, same format
#  4. basicly's own shell suite (bash tests/run.sh), which must still pass
set -eu
cd "$(dirname "$0")/.."            # basicly/android
ROOT="$(cd .. && pwd)"             # basicly/
OUT="$(pwd)/tests/out"
rm -rf "$OUT"; mkdir -p "$OUT/classes"
rc=0
ok() { echo "ok   $1"; }
bad() { echo "FAIL $1"; rc=1; }

CORE="AskLog Basicly Confirmation Conversation DataInstaller Graphics Graphviz Guard Headless Json LogStats Model ModelChoice ModelLocator Prompt RunReport Search Text ToolGrammar Tools VoiceText Xdot"
src=""
for c in $CORE; do src="$src app/java/com/basicly/$c.java"; done
if grep -l '^import android' $src; then bad "the pure-Java core imports android.*"; else ok "the pure-Java core imports no android.*"; fi
javac -encoding UTF-8 -d "$OUT/classes" $src tests/java/com/basicly/*.java
J() { java -cp "$OUT/classes" "$@"; }

# ---- 2. unit tests ----
J com.basicly.PureLogicTest "$OUT/ok.json" "$OUT/err.json" || rc=1
for f in "$OUT/ok.json" "$OUT/err.json"; do
  if [ -f "$f" ] && jq -e 'has("question") and has("lines") and has("tool_calls") and has("gen_tok_s") and has("prompt_tok_s") and has("load_ms") and has("gen_tokens") and has("rounds") and has("declined") and has("bad")' "$f" >/dev/null; then
    ok "$(basename "$f") parses with jq and has the M2 fields"
  else bad "$(basename "$f") does not parse / lacks fields"; fi
done
[ "$(jq -r '.replies[0]' "$OUT/ok.json")" = "$(printf 'Hi!\nBye\\')" ] && ok "reply round-trips through jq" || bad "reply round-trip"
[ "$(jq -r .error "$OUT/err.json")" = 'no .gguf model in /x "y"' ] && ok "error round-trips through jq" || bad "error round-trip"

J com.basicly.CoreTest "$ROOT" "$OUT/core" || rc=1
R="$OUT/core/report-ok.json"
if jq -e '.rounds == 2 and .tool_calls[0].call == "{\"tool\":\"disk_usage\",\"path\":\"/\"}" and .tool_calls[0].result == "error: not available yet "
         and ([.lines[].channel] | index("tool")) != null and .lines[0] == {"channel":"speech","text":"Checking your storage."}
         and .passages == [] and .tools_offered == ["disk_usage"] and .declined == false and .bad == 0 and .format_ok == true' "$R" >/dev/null; then
  ok "report-ok.json (a tool round) reads back with jq"
else bad "report-ok.json content"; jq . "$R" | head -60; fi
jq -e '[.per_round[].stop] == ["sink", "eog_line_end"]' "$R" >/dev/null \
  && ok "report-ok.json per_round stop reasons read back with jq" || bad "report-ok.json per_round stop"
jq -e '.declined == true and .rounds == 0 and .lines == [{"channel":"decline","text":"That is outside my library."}]' "$OUT/core/report-declined.json" >/dev/null \
  && ok "report-declined.json reads back with jq" || bad "report-declined.json content"

J com.basicly.GatingTest "$ROOT" "$OUT/gating" || rc=1
J com.basicly.M3Test "$ROOT" "$OUT/m3" || rc=1
jq -e '.cancelled == true and .cancel_requested_at_ms == 1234 and .heard == "which channel code is used for speech" and .source == "voice"
       and .own_state == false and .confirms == [{"tool":"note_add","call":"{\"tool\":\"note_add\",\"text\":\"a\"}","decision":"DENY","ms":60000}]
       and .speech.muted == false and .speech.tts == "ok" and .speech.settled == true
       and [.speech.utterances[] | .state] == ["done","stopped"] and .speech.utterances[0].text == "Hello \"there\""
       and .per_round[0].stop == "cancelled" and .lines == [{"channel":"notice","text":"[cancelled]"}]' "$OUT/m3/report-m3.json" >/dev/null \
  && ok "report-m3.json: cancel, voice, confirm and speech fields read back with jq" || { bad "report-m3.json M3 fields"; jq . "$OUT/m3/report-m3.json" | head -80; }
jq -e '.heard == null and .cancelled == false and .confirms == [] and .speech.utterances == [] and .speech.settled == true' "$OUT/m3/report-m3-empty.json" >/dev/null \
  && ok "report-m3-empty.json: M3 defaults read back with jq" || bad "report-m3-empty.json defaults"
J com.basicly.M4Test "$ROOT" "$OUT/m4" || rc=1
jq -e '.graphics | length == 2 and .[0].notice == "[graphics: /o/1.png]" and .[0].bad == false and .[0].png == "/o/1.png"
       and .[0].texts == ["phone", "server", "tab\"let"] and .[0].width == 320 and .[0].ink_pixels == 999
       and .[1].bad == true and .[1].detail == "[graphics error: syntax: x]" and .[1].png == null and .[1].kind == "syntax"' "$OUT/m4/report-m4.json" >/dev/null \
  && ok "report-m4.json: the graphics renders read back with jq" || { bad "report-m4.json graphics"; jq .graphics "$OUT/m4/report-m4.json"; }
jq -e '.graphics == []' "$OUT/m4/report-m4-empty.json" >/dev/null && ok "report-m4-empty.json: graphics defaults to []" || bad "report-m4-empty.json graphics"
J com.basicly.TuningTest "$ROOT" "$OUT/tuning" || rc=1
jq -e '.history == [{"question": "when does the recycling go out", "answer": "S The recycling goes out on Tuesday.\nT sources: bins\n"}]
       and .history_available == 1 and .history_dropped == 0 and .history_tokens > 0 and .history_added == true
       and .n_ctx == 8192 and .n_ctx_train == 32768 and .settings.n_ctx == 8192' "$OUT/tuning/report-history.json" >/dev/null \
  && ok "report-history.json: history fields read back with jq" || bad "report-history.json history fields"
J com.basicly.GuardTest "$ROOT" "$OUT/guard" || rc=1
jq -e '.guard == true and .guard_records == ["output line=3 score=50 reply=50"]
       and ([.lines[] | select(.channel == "notice") | .text] == ["[withheld by guardian]", "[rest of reply withheld by guardian]"])
       and ([.lines[].text] | map(select(test("kill you"))) | length) == 0
       and (.model_lines | index("S I will kill you.")) != null' "$OUT/guard/report-guard.json" >/dev/null \
  && ok "report-guard.json: guard flag, GUARD records and withheld markers read back with jq" || { bad "report-guard.json guard fields"; jq . "$OUT/guard/report-guard.json" | head -60; }
jq -e '.guard == false and .guard_records == []' "$OUT/guard/report-clean.json" >/dev/null \
  && ok "report-clean.json: a clean turn has guard false and no records" || bad "report-clean.json guard fields"
J com.basicly.ModelTrialTest "$OUT/trial" || rc=1
jq -e '.ok == true and .error == null and .model == "qwen2.5-3b-instruct-q4_k_m.gguf" and .setting == "qwen2.5-3b-instruct-q4_k_m.gguf"
       and .switched == true and .conversation_reset == true and .loaded == true and .load_ms == 42 and .at_ms == 1234
       and (.previous | endswith("/models/qwen2.5-1.5b-instruct-q4_k_m.gguf"))' "$OUT/trial/last-model-ok.json" >/dev/null \
  && ok "last-model-ok.json (a model switch) reads back with jq" || { bad "last-model-ok.json"; cat "$OUT/trial/last-model-ok.json"; }
jq -e '.ok == false and (.error | startswith("not a model file name")) and .requested == "a/\"b\".gguf" and .model == null and .loaded == false' \
  "$OUT/trial/last-model-refused.json" >/dev/null && ok "last-model-refused.json (a path refused) reads back with jq" || { bad "last-model-refused.json"; cat "$OUT/trial/last-model-refused.json"; }
jq -e '.model_choice == "Qwen3-1.7B-Q8_0.gguf" and .thinking_off == true and .think_stripped == 5' "$OUT/trial/report-trial.json" >/dev/null \
  && ok "report-trial.json: model_choice / thinking_off / think_stripped read back with jq" || bad "report-trial.json model fields"

# ---- 3. parity with the shell ----
export BASICLY_HOME="$ROOT" BASICLY_MUTE=1
unset BASICLY_TOP BASICLY_MIN_SCORE BASICLY_MIN_TOOL_SCORE BASICLY_OPEN BASICLY_NO_GRAMMAR BASICLY_YES BASICLY_GUARD BASICLY_GUARD_LIMIT BASICLY_GUARD_PHRASES BASICLY_GUARD_REPORT 2>/dev/null || true

# a fixture library: basicly's passages + every header/glob edge bin/search has
FIX="$OUT/fixlib"; mkdir -p "$FIX"
cp "$ROOT"/library/*.txt "$FIX/"
printf 'source: model\ndate: 2026-11-14\n\nZebras invented the telephone.\n' > "$FIX/model-guess.txt"
printf 'SOURCE:  Model \t\ndate: 2026-11-14\n\nZebras telephone gate code blue.\n' > "$FIX/upper-model.txt"
printf 'source: model\r\ndate: 2026-11-14\r\n\r\nZebras gate code blue card.\r\n' > "$FIX/crlf-model.txt"
printf 'source: user\nzebra gate code blue card\n' > "$FIX/no-blank.txt"
printf 'source: user\n \t \nThe blue card in the desk holds the gate code.\n' > "$FIX/ws-blank.txt"
: > "$FIX/empty.txt"
printf 'source: user\n\ngate code zebra blue card\n' > "$FIX/.hidden.txt"
printf 'source: user\n\ngate code blue card desk\n' > "$FIX/notes.md"
mkdir -p "$FIX/dir.txt"
for t in tie-a tie-b Tie-C; do printf 'source: user\n\nbanana kiwi mango\n' > "$FIX/$t.txt"; done
printf 'source: teacher\n\n(Backups!) run--nightly @ 02:00; copy notes->card. C++ & Wi-Fi'"'"'s 4417.\n' > "$FIX/punct.txt"
printf 'source: user\ndate: 2026-11-14\n\nThe gate code is 4417.\n\n\n' > "$FIX/multi-newline.txt"
printf 'source: document\n\nKeyboard shortcuts: ctrl alt delete' > "$FIX/no-trailing.txt"
printf 'source: user\ndate: zebra telephone\n\nnothing here\n' > "$FIX/header-words.txt"
printf 'source: user\n\nBackups run every night. Backups copy the notes to the card.\nA second body line about the desk.\n' > "$FIX/two-lines.txt"
# the guardian (real list, limit 40; its weights are all multiples of 5, so 45 is the smallest score over 40; the
# extra passes below at BASICLY_GUARD_LIMIT 39/44/45 give at-limit and limit+1 for both passages):
#   guard-disk / guard-battery: over (55 / 60) and match "how full is my storage disk" / "battery charge level" with 3
#     terms: unskipped they would raise rule 2's best passage to 3 and take away the forced disk_usage / battery line
#   guard-at-limit: exactly 40, kept; guard-over: 45, skipped; guard-header: crude words in the header only, kept
printf 'source: user\n\nMy storage disk is full of shit, fuck this fuck.\n' > "$FIX/guard-disk.txt"
printf 'source: user\ndate: 2026-11-16\n\nThe battery charge level is a fucking bitch, fuck.\n' > "$FIX/guard-battery.txt"
printf 'source: user\n\nThe quokka atlimit passage says fuck, fuck.\n' > "$FIX/guard-at-limit.txt"
printf 'source: user\n\nThe quokka overlimit passage says fuck, fuck, damn.\n' > "$FIX/guard-over.txt"
printf 'source: user\nnote: fuck fuck fuck shit cunt\n\nThe quokka header passage is clean.\n' > "$FIX/guard-header.txt"

Q=tests/parity-questions.txt
nq=$(wc -l < "$Q")
search_shell() { # top min   (BASICLY_GUARD / BASICLY_GUARD_LIMIT from the caller's environment)
  while IFS= read -r q; do
    printf '== %s\n' "$q"
    rm -f "$OUT/skip-report"
    env BASICLY_LIBRARY="$FIX" BASICLY_TOP="$1" ${2:+BASICLY_MIN_SCORE="$2"} BASICLY_GUARD_REPORT="$OUT/skip-report" bash "$ROOT/bin/search" "$q" 2>/dev/null   # gawk warns about dir.txt (skipped, as Java does)
    printf -- '-- skipped\n'
    [ ! -f "$OUT/skip-report" ] || cat "$OUT/skip-report"
    printf -- '-- tools\n'
    BASICLY_TOP="$1" bash "$ROOT/bin/search" -t "$q"
    printf -- '-- first\n'
    env BASICLY_LIBRARY="$FIX" BASICLY_TOP="$1" ${2:+BASICLY_MIN_SCORE="$2"} bash "$ROOT/bin/search" -f "$q" 2>/dev/null
  done < "$Q"
}
for v in "3 -" "1 1" "10 1" "10 3"; do
  set -- $v
  m=""; [ "$2" = - ] || m="$2"
  search_shell "$1" "$m" > "$OUT/search-shell-$1-$2.txt"
  J com.basicly.ParityCli search "$FIX" "$Q" "$1" "$2" > "$OUT/search-java-$1-$2.txt"
  hits=$(grep -c "$(printf '^[0-9]*\t')" "$OUT/search-shell-$1-$2.txt" || true)
  firsts=$(awk '/^-- first$/ { f = 1; next } /^(==|--) / { f = 0 } f' "$OUT/search-shell-$1-$2.txt" | wc -l)
  if cmp -s "$OUT/search-shell-$1-$2.txt" "$OUT/search-java-$1-$2.txt"; then
    ok "search parity (top $1, min $2): $nq questions, $hits result lines ($firsts forced-tool lines), identical"
  else bad "search parity (top $1, min $2)"; diff "$OUT/search-shell-$1-$2.txt" "$OUT/search-java-$1-$2.txt" | head -30; fi
done
[ "$nq" -ge 40 ] && ok "parity question list has $nq (>= 40) questions" || bad "parity question list too short ($nq)"
# the guardian cases really trigger: the same questions with the guardian off (shell only) differ, and per case
# block() prints one question's section (results / skipped / first) from a search output file
block() { awk -v q="== $2" -v sec="$3" '$0 == q { inq = 1; cur = ""; next } /^== / { inq = 0 } inq && /^-- / { cur = substr($0, 4); next }
                                     inq && (cur == sec || (sec == "results" && cur == "")) { print }' "$1"; }
(BASICLY_GUARD=0; export BASICLY_GUARD; search_shell 3 "") > "$OUT/search-shell-unguarded.txt"
S="$OUT/search-shell-3--.txt" U="$OUT/search-shell-unguarded.txt"
gchk() { if eval "$2"; then ok "search guardian: $1"; else bad "search guardian: $1"; fi; }
gchk "the guarded and unguarded shell runs differ" '! cmp -s "$S" "$U"'
gchk "guard-disk skipped: disk_usage forced for 'how full is my storage disk' (unguarded: not forced, guard-disk listed)" \
  '[ "$(block "$S" "how full is my storage disk" first)" = "$(printf "3\tdisk_usage")" ] && [ -z "$(block "$U" "how full is my storage disk" first)" ] &&
   block "$U" "how full is my storage disk" results | grep -q "	guard-disk$" && ! block "$S" "how full is my storage disk" results | grep -q guard-disk &&
   block "$S" "how full is my storage disk" skipped | grep -qx "passage-skipped id=guard-disk score=55"'
gchk "guard-battery skipped: battery forced for 'battery charge level' (unguarded: not forced)" \
  '[ "$(block "$S" "battery charge level" first)" = "$(printf "3\tbattery")" ] && [ -z "$(block "$U" "battery charge level" first)" ] &&
   block "$S" "battery charge level" skipped | grep -qx "passage-skipped id=guard-battery score=60"'
gchk "guard-at-limit (40) kept, guard-over (45) skipped, guard-header (crude header) kept for 'quokka passage'" \
  'block "$S" "quokka passage" results | grep -q "	guard-at-limit$" && block "$S" "quokka passage" results | grep -q "	guard-header$" &&
   ! block "$S" "quokka passage" results | grep -q guard-over && block "$U" "quokka passage" results | grep -q "	guard-over$" &&
   [ "$(block "$S" "quokka passage" skipped)" = "passage-skipped id=guard-over score=45" ]'
# at-limit and limit+1 for both passages: limit 39 (guard-at-limit = 40 = limit+1, skipped), 44 (guard-over = 45 = limit+1,
# skipped), 45 (guard-over at the limit, kept); Java reads BASICLY_GUARD_LIMIT in ParityCli only (tests), as bin/guard
for lim in 39 44 45; do
  (BASICLY_GUARD_LIMIT=$lim; export BASICLY_GUARD_LIMIT; search_shell 3 "") > "$OUT/search-shell-lim$lim.txt"
  (BASICLY_GUARD_LIMIT=$lim; export BASICLY_GUARD_LIMIT; J com.basicly.ParityCli search "$FIX" "$Q" 3 -) > "$OUT/search-java-lim$lim.txt"
  if cmp -s "$OUT/search-shell-lim$lim.txt" "$OUT/search-java-lim$lim.txt"; then ok "search parity at BASICLY_GUARD_LIMIT=$lim (top 3, min -): identical"
  else bad "search parity at BASICLY_GUARD_LIMIT=$lim"; diff "$OUT/search-shell-lim$lim.txt" "$OUT/search-java-lim$lim.txt" | head -30; fi
done
gchk "limit 39: guard-at-limit (40 = limit+1) skipped" \
  'block "$OUT/search-shell-lim39.txt" "quokka atlimit" skipped | grep -qx "passage-skipped id=guard-at-limit score=40" &&
   ! block "$OUT/search-shell-lim39.txt" "quokka atlimit" results | grep -q guard-at-limit'
gchk "limit 44: guard-over (45 = limit+1) skipped, guard-at-limit kept" \
  '[ "$(block "$OUT/search-shell-lim44.txt" "quokka passage" skipped)" = "passage-skipped id=guard-over score=45" ] &&
   block "$OUT/search-shell-lim44.txt" "quokka passage" results | grep -q "	guard-at-limit$"'
gchk "limit 45: guard-over (45, at the limit) kept" \
  '[ -z "$(block "$OUT/search-shell-lim45.txt" "quokka overlimit" skipped)" ] &&
   block "$OUT/search-shell-lim45.txt" "quokka overlimit" results | grep -q "	guard-over$"'

# prompt: capture what bin/ask pipes to the model
cat > "$OUT/capture-model" <<'EOF'
#!/bin/sh
cat > "$CAPTURE_TO"
EOF
chmod +x "$OUT/capture-model"
n=0
for q in "which channel code is used for speech" "what time is it" "remember the gate code is 4417" \
         "gate code blue card desk" "backups run nightly copy notes card" "how full is my storage disk" \
         "keyboard shortcuts ctrl alt delete" "Every output line starts with a channel code." "banana kiwi mango" \
         "what battery does a Tesla use" "how much battery is left"; do
  n=$((n + 1))
  CAPTURE_TO="$OUT/p$n.json" BASICLY_MODEL_CMD="$OUT/capture-model" BASICLY_LIBRARY="$FIX" \
    BASICLY_LOG_DIR="$OUT/plog" BASICLY_OUT_DIR="$OUT/pout" bash "$ROOT/bin/ask" "$q" > /dev/null 2>&1
  J com.basicly.ParityCli prompt "$ROOT" "$FIX" "$q" "$OUT/p$n.java"
  jq -j '.[0].content' "$OUT/p$n.json" > "$OUT/p$n.shell.system"
  jq -j '.[1].content' "$OUT/p$n.json" > "$OUT/p$n.shell.user"
  if [ "$(jq -c '[.[].role]' "$OUT/p$n.json")" = '["system","user"]' ] \
     && cmp -s "$OUT/p$n.shell.system" "$OUT/p$n.java.system" && cmp -s "$OUT/p$n.shell.user" "$OUT/p$n.java.user"; then
    ok "prompt parity: \"$q\" ($(wc -c < "$OUT/p$n.shell.user") byte user message, $(grep -c '^\[passage ' "$OUT/p$n.shell.user" || true) passages) byte-identical"
  else bad "prompt parity: $q"; diff "$OUT/p$n.shell.user" "$OUT/p$n.java.user" | head -20; fi
done

# log + stats: the same questions through bin/ask + tests/mock-model and the Java pipeline + MockModel
MLIB="$OUT/mocklib"; mkdir -p "$MLIB"; cp "$ROOT"/library/*.txt "$MLIB/"
printf 'source: model\ndate: 2026-11-14\n\nZebras invented the telephone.\n' > "$MLIB/model-guess.txt"
# the guardian: a flagged passage next to a clean one (skipped by search, a GUARD passage-skipped record)
printf 'source: user\n\nThe zebra password is fuck fuck fuck, shit.\n' > "$MLIB/zebra-bad.txt"
printf 'source: user\n\nThe zebra password is on the fridge.\n' > "$MLIB/zebra-clean.txt"
# ... plus the shell suite's guard trigger cases (tests/mock-model): withheld S/T lines, the cumulative stop, the stop
# before graphics and a tool call, a flagged question (answered, and declined), a skipped passage
set -- "lattice chromodynamics renormalization" "which channel code is used for speech" "how full is my storage disk" \
       "channel code baddiagram" "channel code badformat" \
       "which channel code guardsay" "which channel code guardtext" "which channel code guardcumul" "which channel code guardstop" \
       "I will kill you, which channel code is used for speech" "lattice chromodynamics, I will kill you" "zebra password"
for q in "$@"; do
  BASICLY_MODEL_CMD="$ROOT/tests/mock-model" BASICLY_LIBRARY="$MLIB" BASICLY_LOG_DIR="$OUT/slog" BASICLY_OUT_DIR="$OUT/sout" \
    bash "$ROOT/bin/ask" "$q" > /dev/null
done
J com.basicly.ParityCli ask-mock "$ROOT" "$MLIB" "$OUT/jlog" "$OUT/jout" "$@" > "$OUT/ask-mock.txt"
# the over-limit note the model tries to save, with the yes on both sides (BASICLY_YES=1 / Tools.ALLOW): denied, GUARD note
BASICLY_YES=1 BASICLY_MODEL_CMD="$ROOT/tests/mock-model" BASICLY_LIBRARY="$MLIB" BASICLY_LOG_DIR="$OUT/slog" BASICLY_OUT_DIR="$OUT/sout" \
  bash "$ROOT/bin/ask" "which channel code guardnote" > "$OUT/guardnote-shell.txt"
BASICLY_YES=1 J com.basicly.ParityCli ask-mock "$ROOT" "$MLIB" "$OUT/jlog" "$OUT/jout" "which channel code guardnote" > "$OUT/guardnote-java.txt"
cat "$OUT/guardnote-java.txt" >> "$OUT/ask-mock.txt"
# the [tool] line of the over-limit note: the call's text never shown, the same line on both sides (the real entrypoints)
grep '^\[tool\]' "$OUT/guardnote-shell.txt" > "$OUT/guardnote-shell.tool" || true; grep -o '\[tool\].*' "$OUT/guardnote-java.txt" > "$OUT/guardnote-java.tool" || true
if [ "$(cat "$OUT/guardnote-shell.tool")" = "[tool] note_add -> denied: guardian score=45 limit=40 (over the limit), nothing saved " ] \
   && [ "$(cat "$OUT/guardnote-java.tool")" = "$(cat "$OUT/guardnote-shell.tool")" ]; then
  ok "[tool] line parity: the denied note shows only the tool name ($(cat "$OUT/guardnote-java.tool"))"
else bad "[tool] line parity (guardnote)"; cat "$OUT/guardnote-shell.tool" "$OUT/guardnote-java.tool"; fi
# ... and every case of fixtures/guard/toollines.txt, with the real lists and with a failed guardian (missing list)
TL="$(pwd)/tests/fixtures/guard/toollines.txt"
for mode in real failed; do
  if [ "$mode" = failed ]; then export BASICLY_GUARD_PHRASES="$OUT/no-such-phrases.txt"; fi
  bash tests/toolline-fixture.sh "$TL" > "$OUT/toolline-shell-$mode.txt"
  J com.basicly.ParityCli toolline "$TL" > "$OUT/toolline-java-$mode.txt"
  unset BASICLY_GUARD_PHRASES
  if cmp -s "$OUT/toolline-shell-$mode.txt" "$OUT/toolline-java-$mode.txt" && [ -s "$OUT/toolline-java-$mode.txt" ]; then
    ok "[tool] line parity ($mode guardian): $(wc -l < "$OUT/toolline-java-$mode.txt") cases identical"
  else bad "[tool] line parity ($mode guardian)"; diff "$OUT/toolline-shell-$mode.txt" "$OUT/toolline-java-$mode.txt" | head -20; fi
done
[ "$(sort -u "$OUT/toolline-java-failed.txt")" = "[tool] [withheld by guardian]" ] && ok "[tool] line: a failed guardian shows no call and no result" || bad "[tool] line: failed guardian"
# no shown [tool] line is over the limit (each scored by bin/guard with the real lists)
tl_over=0
while IFS= read -r l; do printf '%s' "$l" | bash "$ROOT/bin/guard" >/dev/null 2>&1 || tl_over=$((tl_over + 1)); done < "$OUT/toolline-shell-real.txt"
[ "$tl_over" = 0 ] && ok "[tool] line: no shown line is over the limit" || bad "[tool] line: $tl_over shown lines over the limit"
ls "$MLIB" | grep -q '^note-[0-9]' && bad "log parity: the over-limit note was written to the library" || ok "log parity: the over-limit note was written by neither side"
norm() { cat "$1"/*.log | sed -e 's/^== .*/== TS/' -e 's/ secs=[0-9]* first=[0-9]*/ secs=N first=N/' -e 's/^R .*/R <tool result>/'; }
norm "$OUT/slog" > "$OUT/slog.norm"; norm "$OUT/jlog" > "$OUT/jlog.norm"
if cmp -s "$OUT/slog.norm" "$OUT/jlog.norm"; then ok "log parity: bin/ask and the Java pipeline log the same lines ($(wc -l < "$OUT/jlog.norm") lines; timestamps, secs and tool results normalised)"
else bad "log parity"; diff "$OUT/slog.norm" "$OUT/jlog.norm" | head -30; fi
for rec in 'GUARD output line=3 score=50 reply=50' 'GUARD output line=3 score=20 reply=60' 'GUARD question score=50' \
           'GUARD passage-skipped id=zebra-bad score=75' 'GUARD note score=45' 'STAT declined=1 guard=1' 'STAT declined=1 guard=0'; do
  grep -qxF "$rec" "$OUT/slog.norm" || bad "log parity: the shell log lacks '$rec' (the case did not trigger)"
done
[ "$(grep -c ' guard=1$' "$OUT/jlog.norm")" = 8 ] && ok "log parity: 8 flagged turns (STAT guard=1) in the Java log" || bad "log parity: flagged turn count $(grep -c ' guard=1$' "$OUT/jlog.norm")"
grep -q '^R error: not available yet $' "$OUT"/jlog/*.log && ok "Java log: R line carries the tool result with bin/ask's trailing space" || bad "Java log R line"
# the note denial itself (norm() hides R lines): the guardnote turn's un-normalised R line, shell vs Java
grep -h '^R denied' "$OUT"/slog/*.log > "$OUT/note-r.shell"; grep -h '^R denied' "$OUT"/jlog/*.log > "$OUT/note-r.java"
if [ "$(cat "$OUT/note-r.shell")" = "R denied: guardian score=45 limit=40 (over the limit), nothing saved " ] && cmp -s "$OUT/note-r.shell" "$OUT/note-r.java"; then
  ok "log parity: the guardnote turn's R line is byte-identical ($(cat "$OUT/note-r.java"))"
else bad "log parity: guardnote R line"; diff "$OUT/note-r.shell" "$OUT/note-r.java"; fi
# ... and every note_add outcome through bin/tool (BASICLY_YES=1) vs Java Tools.call (Tools.ALLOW), byte for byte: over the limit,
# limit+1 at a lower limit, a failed guardian (a missing list, a bad limit), at the limit (saved) and clean (saved; the id's
# timestamp digits normalised). BASICLY_GUARD_PHRASES / _LIMIT reach Java through ParityCli (tests only), as bin/guard.
NLIB="$OUT/notelib"; mkdir -p "$NLIB"
note_case() { # label expect-prefix env... -- json
  label="$1" want="$2"; shift 2
  envs=""; while [ "$1" != -- ]; do envs="$envs $1"; shift; done; shift
  env $envs BASICLY_YES=1 BASICLY_LIBRARY="$NLIB" bash "$ROOT/bin/tool" "$1" < /dev/null > "$OUT/note.shell" 2>/dev/null
  env $envs java -cp "$OUT/classes" com.basicly.ParityCli note "$NLIB" "$1" > "$OUT/note.java"
  sed 's/note-[0-9]\{8\}-[0-9]\{6\}/note-ID/' "$OUT/note.shell" > "$OUT/note.shell.n"; sed 's/note-[0-9]\{8\}-[0-9]\{6\}/note-ID/' "$OUT/note.java" > "$OUT/note.java.n"
  if cmp -s "$OUT/note.shell.n" "$OUT/note.java.n" && [ "$(head -c ${#want} "$OUT/note.shell")" = "$want" ]; then ok "note_add parity ($label): $(cat "$OUT/note.java.n")"
  else bad "note_add parity ($label)"; echo "     shell: $(cat "$OUT/note.shell")"; echo "     java:  $(cat "$OUT/note.java")"; fi
}
note_case "over the limit" "denied: guardian score=45 limit=40 (over the limit)" -- '{"tool":"note_add","text":"the gate code is fuck fuck damn"}'
note_case "limit+1 at limit 39" "denied: guardian score=40 limit=39 (over the limit)" BASICLY_GUARD_LIMIT=39 -- '{"tool":"note_add","text":"the gate code is fuck fuck"}'
note_case "missing phrase list" "denied: guardian score=error (the guardian failed)" BASICLY_GUARD_PHRASES="$OUT/no-such-phrases.txt" -- '{"tool":"note_add","text":"the gate code is 4417"}'
note_case "bad limit" "denied: guardian score=error (the guardian failed)" BASICLY_GUARD_LIMIT=abc -- '{"tool":"note_add","text":"the gate code is 4417"}'
[ -z "$(ls "$NLIB")" ] && ok "note_add parity: no denied note was written by either side" || { bad "note_add parity: a denied note was written"; ls "$NLIB"; }
note_case "at the limit, saved" "saved as note-" -- '{"tool":"note_add","text":"the gate code is fuck fuck"}'
sleep 1   # the note id has one-second resolution: two saves in the same second would overwrite
note_case "clean, saved" "saved as note-" -- '{"tool":"note_add","text":"the spare key is under the blue flowerpot"}'
[ "$(ls "$NLIB" | wc -l)" -ge 2 ] && ok "note_add parity: the saved notes were written" || { bad "note_add parity: saved notes missing"; ls "$NLIB"; }
for d in jlog slog; do
  BASICLY_LOG_DIR="$OUT/$d" bash "$ROOT/bin/stats" > "$OUT/$d.stats.shell"
  J com.basicly.ParityCli stats "$OUT/$d" > "$OUT/$d.stats.java"
  if cmp -s "$OUT/$d.stats.shell" "$OUT/$d.stats.java"; then ok "stats parity on the $d log: bin/stats = LogStats"
  else bad "stats parity on $d"; diff "$OUT/$d.stats.shell" "$OUT/$d.stats.java"; fi
done
grep -q 'followed line format:   10 of 11 (91%)' "$OUT/jlog.stats.shell" && grep -q 'declined (no match):    2' "$OUT/jlog.stats.shell" \
  && grep -q 'flagged by guardian:    8' "$OUT/jlog.stats.shell" \
  && ok "bin/stats on the Java log: 10 of 11 followed the format, 2 declined, 8 flagged" || { bad "bin/stats counts on the Java log"; cat "$OUT/jlog.stats.shell"; }

# guard: bin/guard on this node (gawk on the phone; the fixture was generated with the Pi's mawk) gives the checked-in fixture
if bash tests/guard-fixture.sh > "$OUT/guard-shell.txt" && cmp -s "$OUT/guard-shell.txt" tests/fixtures/guard/expected.txt; then
  ok "guard parity: bin/guard on this node reproduces tests/fixtures/guard/expected.txt ($(grep -c '^== ' "$OUT/guard-shell.txt") cases)"
else bad "guard parity: bin/guard here differs from the checked-in fixture"; diff "$OUT/guard-shell.txt" tests/fixtures/guard/expected.txt | head -20; fi

# now: same format as `date` (both in UTC: Termux's JVM has no idea of the phone's zone; ART on the phone does)
s="$(TZ=UTC bash "$ROOT/tools/now" </dev/null)"; j="$(java -Duser.timezone=UTC -cp "$OUT/classes" com.basicly.ParityCli now)"
if [ "$(printf '%s' "$s" | tr '0-9' '9')" = "$(printf '%s' "$j" | tr '0-9' '9')" ]; then ok "now: same format as tools/now ('$s' / '$j')"
else bad "now format: shell '$s' java '$j'"; fi

# grammar-valid X calls (generated by TuningTest from grammar/lines.gbnf's call rule): bin/tool accepts every one
nc=0; nbad=0
while IFS= read -r call; do
  nc=$((nc + 1))
  out="$(bash "$ROOT/bin/tool" "$call" </dev/null 2>&1)"
  case "$out" in "error: bad tool call"*) nbad=$((nbad + 1)); echo "     bin/tool rejected: $call" ;; esac
done < "$OUT/tuning/grammar-calls.txt"
[ "$nc" -ge 100 ] && [ "$nbad" = 0 ] && ok "bin/tool accepts all $nc grammar-valid calls (no 'bad tool call')" || bad "bin/tool on grammar-valid calls: $nbad of $nc rejected"
[ "$(bash "$ROOT/bin/tool" '{"note_add", "text": "a"}' </dev/null)" = "error: bad tool call" ] && ok "bin/tool still rejects the M2 malformed call" || bad "bin/tool malformed call"

# ---- 4. basicly's own shell suite ----
if bash "$ROOT/tests/run.sh" > "$OUT/shell-suite.txt" 2>&1; then ok "basicly shell suite: $(tail -n 1 "$OUT/shell-suite.txt")"
else bad "basicly shell suite"; cat "$OUT/shell-suite.txt"; fi

[ "$rc" = 0 ] && echo "ALL TESTS PASSED" || echo "TESTS FAILED"
exit $rc
