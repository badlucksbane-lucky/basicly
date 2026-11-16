#!/bin/sh
# tests/run.sh -- basicly/android's tests. Runs ON A STEP NODE (a phone's Termux javac + java + bash +
# jq), never on the Pi. From the Pi, use:   basicly/android/build.sh test
# (which ships ALL of basicly/ to $BASICLY_STEP_NODE with step-build.sh and runs `sh android/tests/run.sh` there).
#
#  1. compiles the pure-Java core WITHOUT android.jar (proves it depends on java.* only)
#  2. PureLogicTest (RunReport, Headless, ModelLocator) + CoreTest (the bin/ask port, with MockModel)
#     + GatingTest, M3Test (device tools, device-state rule, cancel, confirm dialog logic, voice), TuningTest,
#     M4Test (xdot parser on real libbasicly-gv.so output, fit, the Graphviz sink, the G path through ask, fuzz)
#  3. parity with basicly's shell code, over the same files:
#       search  : bin/search, bin/search -t and bin/search -f (tool gating) vs Java Search, tests/parity-questions.txt, a fixture library
#       prompt  : the messages bin/ask pipes to BASICLY_MODEL_CMD vs Java Prompt, byte for byte
#       log     : bin/ask's log vs the Java pipeline's log, both with tests/mock-model's replies
#       stats   : bin/stats vs Java LogStats, on both logs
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

CORE="AskLog Basicly Confirmation Conversation DataInstaller Graphics Graphviz Headless Json LogStats Model ModelChoice ModelLocator Prompt RunReport Search Text ToolGrammar Tools VoiceText Xdot"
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
unset BASICLY_TOP BASICLY_MIN_SCORE BASICLY_MIN_TOOL_SCORE BASICLY_OPEN BASICLY_NO_GRAMMAR BASICLY_YES 2>/dev/null || true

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

Q=tests/parity-questions.txt
nq=$(wc -l < "$Q")
search_shell() { # top min
  while IFS= read -r q; do
    printf '== %s\n' "$q"
    env BASICLY_LIBRARY="$FIX" BASICLY_TOP="$1" ${2:+BASICLY_MIN_SCORE="$2"} bash "$ROOT/bin/search" "$q" 2>/dev/null   # gawk warns about dir.txt (skipped, as Java does)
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
set -- "lattice chromodynamics renormalization" "which channel code is used for speech" "how full is my storage disk" \
       "channel code baddiagram" "channel code badformat"
for q in "$@"; do
  BASICLY_MODEL_CMD="$ROOT/tests/mock-model" BASICLY_LIBRARY="$MLIB" BASICLY_LOG_DIR="$OUT/slog" BASICLY_OUT_DIR="$OUT/sout" \
    bash "$ROOT/bin/ask" "$q" > /dev/null
done
J com.basicly.ParityCli ask-mock "$ROOT" "$MLIB" "$OUT/jlog" "$OUT/jout" "$@" > "$OUT/ask-mock.txt"
norm() { cat "$1"/*.log | sed -e 's/^== .*/== TS/' -e 's/ secs=[0-9]* first=[0-9]*/ secs=N first=N/' -e 's/^R .*/R <tool result>/'; }
norm "$OUT/slog" > "$OUT/slog.norm"; norm "$OUT/jlog" > "$OUT/jlog.norm"
if cmp -s "$OUT/slog.norm" "$OUT/jlog.norm"; then ok "log parity: bin/ask and the Java pipeline log the same lines ($(wc -l < "$OUT/jlog.norm") lines; timestamps, secs and tool results normalised)"
else bad "log parity"; diff "$OUT/slog.norm" "$OUT/jlog.norm" | head -30; fi
grep -q '^R error: not available yet $' "$OUT"/jlog/*.log && ok "Java log: R line carries the tool result with bin/ask's trailing space" || bad "Java log R line"
for d in jlog slog; do
  BASICLY_LOG_DIR="$OUT/$d" bash "$ROOT/bin/stats" > "$OUT/$d.stats.shell"
  J com.basicly.ParityCli stats "$OUT/$d" > "$OUT/$d.stats.java"
  if cmp -s "$OUT/$d.stats.shell" "$OUT/$d.stats.java"; then ok "stats parity on the $d log: bin/stats = LogStats"
  else bad "stats parity on $d"; diff "$OUT/$d.stats.shell" "$OUT/$d.stats.java"; fi
done
grep -q 'followed line format:   3 of 4 (75%)' "$OUT/jlog.stats.shell" && grep -q 'declined (no match):    1' "$OUT/jlog.stats.shell" \
  && ok "bin/stats on the Java log: 3 of 4 followed the format, 1 declined" || { bad "bin/stats counts on the Java log"; cat "$OUT/jlog.stats.shell"; }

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
