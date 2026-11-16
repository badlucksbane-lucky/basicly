#!/bin/bash
# tests/device-stop.sh -- on-device regression test for "the reply never ends under the grammar"
# (basicly-android-m2 iteration 2, gap 1; first fixed natively by the since-removed line-end-EOG patch, now by
# grammar/lines.gbnf itself, which allows end-of-generation right after a line's text: stop "eog").
#
# Runs ON THE PI and drives the installed app on the Pixel over adb: nothing is compiled. Each question goes
# through the real headless entrypoint (am start ... --es prompt), then last-run.json is checked:
#   - no round ran to max_tokens: every round either stopped at an X line (stop "sink") or ended by the
#     model itself ("eog"/"eog_line_end") with gen_tokens < max_tokens; every round but the last is "sink",
#     or "eog" right after its X line (the grammar lets a reply end straight after the X line's "}");
#     a run whose last round is "sink" is only valid as the 4-round cap: 4 rounds, all "sink", ending
#     with the "[stopped: too many tool calls]" notice (AC6)
#   - every model line matches ^(S |T |G |X ), the first one is an S line, bad == 0 (grammar on)
#   - "what time is it": round 1 stopped at the X line calling now, the R result was fed back, 2 rounds
#
#   tests/device-stop.sh [out-dir]          BASICLY_ADB_SERIAL (or ADB_SERIAL; unset = adb's only device; <ip>:5555 over Wi-Fi adb), REPEAT (default 2)
#   tests/device-stop.sh --selftest         only the offline check of the stop rule against fixtures (jq,
#                                           no device); also run first by every device run
set -u
. "$(cd "$(dirname "$0")" && pwd)/../../scripts/local-env.sh"   # basicly/local.env
S="$BASICLY_ADB_SERIAL"   # empty = adb's only attached device
[ "${1:-}" = "--selftest" ] && OUT="" || OUT="${1:-${TMPDIR:-/tmp}/basicly-device-stop}"
REPEAT="${REPEAT:-2}"
RUN=/sdcard/Android/data/com.basicly/files/last-run.json
[ -n "$OUT" ] && mkdir -p "$OUT"
rc=0
ok() { echo "ok   $1"; }
bad() { echo "FAIL $1"; rc=1; }

# ask <name> <question>: run it headless, wait (bounded) for a last-run.json started after the launch
ask() {
  local name="$1" q="$2" t0 i f="$OUT/last-run-$1.json" b
  # never run the phone flat: >= MIN_BATTERY (10%) on AC/wireless power, >= MIN_BATTERY_USB (30%) on the Pi's
  # 500 mA USB or no power (USB supplies less than inference draws), as tests/eval/run.sh
  b=$(basicly_adb shell dumpsys battery | tr -d '\r')
  local min="${MIN_BATTERY_USB:-30}"
  printf '%s\n' "$b" | grep -Eq '^  (AC|Wireless) powered: true' && min="${MIN_BATTERY:-10}"
  if [ "$(printf '%s\n' "$b" | sed -n 's/^  level: //p')" -lt "$min" ]; then
    bad "$name: battery guard (below ${min}% for its power source), not run"; return 1
  fi
  t0=$(basicly_adb shell date +%s000 | tr -d '\r')
  basicly_adb shell am start -n com.basicly/.HeadlessActivity --es prompt "'$q'" >/dev/null 2>&1
  for i in $(seq 1 180); do
    sleep 1
    basicly_adb shell cat "$RUN" 2>/dev/null > "$f.tmp" || continue
    if jq -e --argjson t "$t0" '.started_at_ms >= $t and .finished_at_ms > 0' "$f.tmp" >/dev/null 2>&1; then
      mv "$f.tmp" "$f"; return 0
    fi
  done
  rm -f "$f.tmp"; bad "$name: no last-run.json after 180 s"; return 1
}

# stop_ok <file>: exit 0 iff the run obeys the stop rule above (the invariant, not one particular outcome)
STOP_RULE='
  . as $r | .settings.max_tokens as $m | .per_round as $p | ($p | length) as $n
  | $n > 0
  and ($p | all(.stop != "max_tokens"))
  and ($p | all(.stop == "sink" or ((.stop == "eog" or .stop == "eog_line_end") and .gen_tokens < $m)))
  and ([range(0; $n - 1)] | all(. as $i | $p[$i].stop == "sink"
         or ($p[$i].stop == "eog" and ((($r.replies // [])[$i] // "") | rtrimstr("\n") | split("\n") | last // "" | startswith("X ")))))
  and .rounds == $n
  and (if ($p | last | .stop) == "sink"
       then $n == 4 and (.lines | last) == {"channel": "notice", "text": "[stopped: too many tool calls]"}
       else true end)'
stop_ok() { jq -e "$STOP_RULE" "$1" >/dev/null 2>&1; }

check_common() { # name file
  local n="$1" f="$2"
  jq -e '.error == null and .declined == false and .settings.grammar == true' "$f" >/dev/null \
    && ok "$n: ran, grammar on" || bad "$n: error / declined / grammar off: $(jq -c '[.error,.declined,.settings]' "$f")"
  stop_ok "$f" \
    && ok "$n: no round hit max_tokens, every reply ended at an X or by the model: $(jq -c '[.per_round[]|"\(.gen_tokens)/\(.stop)"]' "$f")$(jq -r 'if (.per_round|last|.stop) == "sink" then " (4-round tool cap reached)" else "" end' "$f")" \
    || bad "$n: stop rule: $(jq -c '{max_tokens: .settings.max_tokens, rounds, per_round: [.per_round[]|{gen_tokens,stop}], last_line: (.lines|last)}' "$f")"
  jq -e '(.model_lines | length) > 0 and (.model_lines | all(test("^(S |T |G |X )"))) and (.model_lines[0] | startswith("S ")) and .bad == 0' "$f" >/dev/null \
    && ok "$n: $(jq '.model_lines|length' "$f") model lines, all coded, first is S" \
    || bad "$n: format: $(jq -c '[.bad, .model_lines]' "$f")"
}

# selftest: the stop rule against fixtures shaped like last-run.json (iteration-2 evidence shapes)
selftest() {
  local d src
  d=$(mktemp -d); src=0
  fx() { # name expect(pass|fail) json
    printf '%s\n' "$3" > "$d/$1.json"
    if stop_ok "$d/$1.json"; then got=pass; else got=fail; fi
    [ "$got" = "$2" ] && echo "ok   selftest $1: $2" || { echo "FAIL selftest $1: want $2, got $got"; src=1; }
  }
  local S1='"settings": {"max_tokens": 300}' CAP='{"channel": "notice", "text": "[stopped: too many tool calls]"}'
  local SP='{"channel": "speech", "text": "x"}'
  fx one-round-eog-line-end  pass "{$S1, \"rounds\": 1, \"per_round\": [{\"gen_tokens\": 10, \"stop\": \"eog_line_end\"}], \"lines\": [$SP]}"
  fx one-round-eog           pass "{$S1, \"rounds\": 1, \"per_round\": [{\"gen_tokens\": 10, \"stop\": \"eog\"}], \"lines\": [$SP]}"
  fx tool-round-then-eog     pass "{$S1, \"rounds\": 2, \"per_round\": [{\"gen_tokens\": 13, \"stop\": \"sink\"}, {\"gen_tokens\": 33, \"stop\": \"eog_line_end\"}], \"lines\": [$SP]}"
  fx four-sink-rounds-capped pass "{$S1, \"rounds\": 4, \"per_round\": [{\"gen_tokens\": 38, \"stop\": \"sink\"}, {\"gen_tokens\": 37, \"stop\": \"sink\"}, {\"gen_tokens\": 37, \"stop\": \"sink\"}, {\"gen_tokens\": 37, \"stop\": \"sink\"}], \"lines\": [$SP, $CAP]}"
  fx last-round-max-tokens   fail "{$S1, \"rounds\": 2, \"per_round\": [{\"gen_tokens\": 13, \"stop\": \"sink\"}, {\"gen_tokens\": 300, \"stop\": \"max_tokens\"}], \"lines\": [$SP]}"
  fx first-round-max-tokens  fail "{$S1, \"rounds\": 2, \"per_round\": [{\"gen_tokens\": 300, \"stop\": \"max_tokens\"}, {\"gen_tokens\": 33, \"stop\": \"eog\"}], \"lines\": [$SP]}"
  fx eog-at-max-tokens       fail "{$S1, \"rounds\": 1, \"per_round\": [{\"gen_tokens\": 300, \"stop\": \"eog\"}], \"lines\": [$SP]}"
  fx unknown-stop            fail "{$S1, \"rounds\": 1, \"per_round\": [{\"gen_tokens\": 10, \"stop\": \"unknown\"}], \"lines\": [$SP]}"
  fx eog-before-last-round   fail "{$S1, \"rounds\": 2, \"per_round\": [{\"gen_tokens\": 10, \"stop\": \"eog\"}, {\"gen_tokens\": 10, \"stop\": \"eog\"}], \"lines\": [$SP]}"
  fx sink-last-under-cap     fail "{$S1, \"rounds\": 2, \"per_round\": [{\"gen_tokens\": 13, \"stop\": \"sink\"}, {\"gen_tokens\": 13, \"stop\": \"sink\"}], \"lines\": [$SP, $CAP]}"
  fx four-sink-no-notice     fail "{$S1, \"rounds\": 4, \"per_round\": [{\"gen_tokens\": 38, \"stop\": \"sink\"}, {\"gen_tokens\": 37, \"stop\": \"sink\"}, {\"gen_tokens\": 37, \"stop\": \"sink\"}, {\"gen_tokens\": 37, \"stop\": \"sink\"}], \"lines\": [$SP]}"
  fx eog-right-after-x       pass "{$S1, \"rounds\": 2, \"replies\": [\"S One moment.\\nX {}\", \"S ok\"], \"per_round\": [{\"gen_tokens\": 10, \"stop\": \"eog\"}, {\"gen_tokens\": 10, \"stop\": \"eog\"}], \"lines\": [$SP]}"
  fx eog-not-at-x            fail "{$S1, \"rounds\": 2, \"replies\": [\"S One moment.\\nS more\", \"S ok\"], \"per_round\": [{\"gen_tokens\": 10, \"stop\": \"eog\"}, {\"gen_tokens\": 10, \"stop\": \"eog\"}], \"lines\": [$SP]}"
  fx rounds-mismatch         fail "{$S1, \"rounds\": 2, \"per_round\": [{\"gen_tokens\": 10, \"stop\": \"eog\"}], \"lines\": [$SP]}"
  fx no-rounds               fail "{$S1, \"rounds\": 0, \"per_round\": [], \"lines\": []}"
  rm -rf "$d"
  [ "$src" = 0 ] && echo "STOP RULE SELFTEST PASSED" || echo "STOP RULE SELFTEST FAILED"
  return "$src"
}
if [ "${1:-}" = "--selftest" ]; then selftest; exit $?; fi
selftest || exit 1

basicly_adb get-state >/dev/null 2>&1 || { echo "FAIL: no adb device ${S:-(none attached, or several: set BASICLY_ADB_SERIAL)}"; exit 1; }
for k in $(seq 1 "$REPEAT"); do
  n="now-$k"
  if ask "$n" "what time is it"; then
    f="$OUT/last-run-$n.json"
    check_common "$n" "$f"
    jq -e '.rounds == 2 and (.tool_calls | length) == 1 and (.tool_calls[0].call | test("\"now\"")) and (.per_round[0].stop == "sink" or .per_round[0].stop == "eog")
           and (.model_lines | index("X {\"tool\":\"now\"}")) != null' "$f" >/dev/null \
      && ok "$n: X now in round 1 (stopped there), R fed back, 2 rounds" \
      || bad "$n: tool round: $(jq -c '[.rounds, .tool_calls, [.per_round[].stop]]' "$f")"
  fi
done
n="speech"
if ask "$n" "which channel code is used for speech"; then
  check_common "$n" "$OUT/last-run-$n.json"
fi

[ "$rc" = 0 ] && echo "DEVICE STOP TEST PASSED (evidence in $OUT)" || echo "DEVICE STOP TEST FAILED (evidence in $OUT)"
exit "$rc"
