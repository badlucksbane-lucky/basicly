#!/bin/bash
# tests/device-m3.sh -- on-device test of M3 (speech, voice input, device tools, cancel), run by
# `build.sh device-test` after tests/device-stop.sh. Runs ON THE PI and drives the INSTALLED app on the Pixel
# over adb (adb + jq only, nothing is compiled). The confirm dialog is driven by tests/device-dialog.sh.
#
#   battery  "how much battery is left": the battery tool's JSON vs `dumpsys battery` taken right before and
#            after (level, status, plugged; temperature between the two readings)
#   disk     "how full is my storage": the disk_usage line vs `df -h` and the logged StatFs 1K blocks vs `df`
#   tts      an unmuted answer: every S line has an utterance that went queued -> speaking -> done (logcat
#            "tts start"/"tts done" and last-run.json .speech), the first started before the run finished
#   mute     --ez mute true: utterances recorded as "muted", nothing spoken
#   tts-fail --es tts_test init_error: answers are text only (utterances "text_only", a status note), no
#            crash; then --es tts_test retry restores speech
#   cancel   --ez cancel true right after the first S line: cancelled, STAT ... cancelled=1, speech stopped,
#            no tool round after it; then the next question works and reuses the KV cache
#   voice    RECORD_AUDIO revoked -> "denied"; granted -> recognizer availability logged and real listening
#            started (no one speaks: it ends in a timeout / no-match message); test hook error:7, error:6,
#            unavailable, partial, result -> a question marked source voice
#
#   tests/device-m3.sh [out-dir]       BASICLY_ADB_SERIAL (unset = adb's only device); ONLY=<regex of sections>
set -u
. "$(cd "$(dirname "$0")" && pwd)/../../scripts/local-env.sh"   # basicly/local.env
S="$BASICLY_ADB_SERIAL"   # empty = adb's only attached device
OUT="${1:-${TMPDIR:-/tmp}/basicly-device-m3}"
ONLY="${ONLY:-.}"
FILES=/sdcard/Android/data/com.basicly/files
RUN=$FILES/last-run.json
mkdir -p "$OUT"
rc=0
ok() { echo "ok   $1"; }
bad() { echo "FAIL $1"; rc=1; }
A() { basicly_adb "$@"; }
start() { A shell am start -n com.basicly/.HeadlessActivity "$@" >/dev/null 2>&1; }

# the battery guard: stop when not AC/wireless powered and below 15% (the maintainer's limit), as the other device scripts
guard() {
  local b lvl
  b=$(A shell dumpsys battery | tr -d '\r'); lvl=$(printf '%s\n' "$b" | sed -n 's/^  level: //p')
  printf '%s\n' "$b" > "$OUT/battery-$(date +%H%M%S).txt"
  if ! printf '%s\n' "$b" | grep -Eq '^  (AC|Wireless) powered: true' && [ "${lvl:-0}" -lt 15 ]; then
    echo "STOP: battery ${lvl}% and not on AC power"; exit 2
  fi
}

# ask <name> <question> [extras...]: headless, wait (bounded) for a last-run.json started after the launch
ask() {
  local name="$1" q="$2" t0 i f="$OUT/$1.json"; shift 2
  guard
  t0=$(A shell date +%s000 | tr -d '\r')
  start --es prompt "'$q'" "$@"
  for i in $(seq 1 180); do
    sleep 1
    A shell cat "$RUN" 2>/dev/null > "$f.tmp" || continue
    if jq -e --argjson t "$t0" '.started_at_ms >= $t and .finished_at_ms > 0' "$f.tmp" >/dev/null 2>&1; then mv "$f.tmp" "$f"; return 0; fi
  done
  rm -f "$f.tmp"; bad "$name: no last-run.json after 180 s"; return 1
}
# settle <name>: wait until last-run.json's speech has settled (every utterance done/stopped/...), re-save it
settle() {
  local f="$OUT/$1.json" i
  for i in $(seq 1 60); do
    A shell cat "$RUN" 2>/dev/null > "$f.tmp"
    jq -e '.speech.settled' "$f.tmp" >/dev/null 2>&1 && { mv "$f.tmp" "$f"; return 0; }
    sleep 1
  done
  rm -f "$f.tmp"; bad "$1: speech did not settle in 60 s"; return 1
}
sec() { [[ "$1" =~ $ONLY ]]; }

A get-state >/dev/null 2>&1 || { echo "FAIL: no adb device ${S:-(none attached, or several: set BASICLY_ADB_SERIAL)}"; exit 1; }
A logcat -c
A shell dumpsys package com.basicly | grep -E 'versionName|lastUpdateTime' | tr -d '\r' > "$OUT/app-version.txt"
start; sleep 3      # make sure the app (and its TextToSpeech) is up

# ---- battery: the tool's values vs dumpsys battery ----
if sec battery; then
  A shell dumpsys battery | tr -d '\r' > "$OUT/battery-before.txt"
  if ask battery "how much battery is left" --ez new_conversation true --ez mute true; then
    A shell dumpsys battery | tr -d '\r' > "$OUT/battery-after.txt"
    r=$(jq -r '[.tool_calls[] | select(.call | test("\"battery\"")) | .result][0] // ""' "$OUT/battery.json")
    echo "$r" > "$OUT/battery-tool.txt"
    dv() { sed -n "s/^  $2: //p" "$OUT/battery-$1.txt" | head -n 1; }
    pw() { if grep -q '^  AC powered: true' "$OUT/battery-$1.txt"; then echo AC; elif grep -q '^  USB powered: true' "$OUT/battery-$1.txt"; then echo USB;
           elif grep -q '^  Wireless powered: true' "$OUT/battery-$1.txt"; then echo WIRELESS; else echo NONE; fi; }
    st() { case "$1" in 2) echo CHARGING;; 3) echo DISCHARGING;; 4) echo NOT_CHARGING;; 5) echo FULL;; *) echo UNKNOWN;; esac; }
    if [ -z "$r" ]; then bad "battery: the model did not call battery ($(jq -c '.model_lines' "$OUT/battery.json"))"
    else
      lv=$(printf '%s' "$r" | jq '.percentage'); s=$(printf '%s' "$r" | jq -r '.status'); p=$(printf '%s' "$r" | jq -r '.plugged'); t=$(printf '%s' "$r" | jq '.temperature')
      t1=$(dv before temperature); t2=$(dv after temperature)
      { [ "$lv" = "$(dv before level)" ] || [ "$lv" = "$(dv after level)" ]; } && ok "battery: percentage $lv = dumpsys level ($(dv before level)/$(dv after level))" || bad "battery: percentage $lv vs dumpsys $(dv before level)/$(dv after level)"
      { [ "$s" = "$(st "$(dv before status)")" ] || [ "$s" = "$(st "$(dv after status)")" ]; } && ok "battery: status $s = dumpsys status $(dv before status)" || bad "battery: status $s vs dumpsys $(dv before status)/$(dv after status)"
      { [ "$p" = "$(pw before)" ] || [ "$p" = "$(pw after)" ]; } && ok "battery: plugged $p = dumpsys $(pw before) powered" || bad "battery: plugged $p vs dumpsys $(pw before)/$(pw after)"
      awk -v t="$t" -v a="$t1" -v b="$t2" 'BEGIN { lo = (a < b ? a : b) / 10 - 0.3; hi = (a > b ? a : b) / 10 + 0.3; exit !(t >= lo && t <= hi) }' \
        && ok "battery: temperature $t C within dumpsys $t1/$t2 tenths (+-0.3)" || bad "battery: temperature $t vs dumpsys $t1/$t2"
      printf '%s' "$r" | jq -e 'keys_unsorted == ["percentage","status","temperature","plugged"]' >/dev/null && ok "battery: keys percentage,status,temperature,plugged" || bad "battery: keys of $r"
    fi
  fi
fi

# ---- disk: the disk_usage line vs df ----
if sec disk; then
  if ask disk "how full is my storage" --ez new_conversation true --ez mute true; then
    A shell df /storage/emulated/0 | tr -d '\r' > "$OUT/df.txt"; A shell df -h /storage/emulated/0 | tr -d '\r' > "$OUT/df-h.txt"
    A logcat -d -s basicly | grep 'statfs raw' | tail -n 1 > "$OUT/statfs-log.txt"
    r=$(jq -r '[.tool_calls[] | select(.call | test("\"disk_usage\"")) | .result][0] // ""' "$OUT/disk.json")
    echo "$r" > "$OUT/disk-tool.txt"
    if [ -z "$r" ]; then bad "disk: the model did not call disk_usage ($(jq -c '.model_lines' "$OUT/disk.json"))"
    else
      want=$(awk 'NR == 2 { printf "/storage/emulated/0: size %s, used %s, avail %s, use %s", $2, $3, $4, $5 }' "$OUT/df-h.txt")
      [ "${r% }" = "$want" ] && ok "disk: '$want' = df -h" || bad "disk: tool '${r% }' vs df -h '$want'"
      read -r tot used av < <(awk 'NR == 2 { print $2, $3, $4 }' "$OUT/df.txt")
      read -r lt lu la < <(sed -n 's/.*(1K blocks: total \([0-9]*\) used \([0-9]*\) avail \([0-9]*\)).*/\1 \2 \3/p' "$OUT/statfs-log.txt")
      [ "$lt" = "$tot" ] && ok "disk: StatFs total $lt = df 1K-blocks $tot" || bad "disk: StatFs total $lt vs df $tot"
      # used/avail move a little between the two reads (the phone writes in the background): within 0.1%
      awk -v a="$lu" -v b="$used" -v c="$la" -v d="$av" 'BEGIN { exit !((a - b < b / 1000 && b - a < b / 1000) && (c - d < d / 1000 && d - c < d / 1000)) }' \
        && ok "disk: StatFs used $lu / avail $la = df $used / $av (within 0.1%)" || bad "disk: StatFs $lu/$la vs df $used/$av"
    fi
  fi
fi

# ---- tts: utterances queued -> speaking -> done, the first starting while the run is still going ----
if sec tts; then
  if ask tts "how much battery is left" --ez new_conversation true && settle tts; then
    f="$OUT/tts.json"
    jq -e '.speech.muted == false and .speech.tts == "ok" and ([.lines[] | select(.channel == "speech")] | length) == (.speech.utterances | length)
           and (.speech.utterances | length) > 0 and all(.speech.utterances[]; .state == "done" and .start_ms >= .queued_ms and .done_ms >= .start_ms)
           and ([.lines[] | select(.channel == "speech") | .text] == [.speech.utterances[].text])' "$f" >/dev/null \
      && ok "tts: every S line spoken in order, queued -> start -> done: $(jq -c '[.speech.utterances[] | "\(.id) \(.start_ms - .queued_ms)ms/\(.done_ms - .start_ms)ms"]' "$f")" \
      || bad "tts: utterances $(jq -c '.speech' "$f")"
    jq -e '.speech.utterances[0].start_ms < .finished_at_ms' "$f" >/dev/null \
      && ok "tts: the first utterance started $(jq '.finished_at_ms - .speech.utterances[0].start_ms' "$f") ms before the run finished (spoken while generating)" \
      || bad "tts: the first utterance started after the run finished"
    A logcat -d -s basicly | grep -E ' tts ' > "$OUT/tts-logcat.txt"
    for id in $(jq -r '.speech.utterances[].id' "$f"); do
      grep -q "tts start $id\$" "$OUT/tts-logcat.txt" && grep -q "tts done $id\$" "$OUT/tts-logcat.txt" \
        && ok "tts: logcat has start and done for $id" || bad "tts: logcat lacks start/done for $id"
    done
  fi
fi

# ---- mute: recorded, not spoken ----
if sec mute; then
  A logcat -c
  if ask mute "which channel code is used for speech" --ez new_conversation true --ez mute true; then
    jq -e '.speech.muted == true and (.speech.utterances | length) > 0 and all(.speech.utterances[]; .state == "muted")' "$OUT/mute.json" >/dev/null \
      && ok "mute: utterances recorded as muted" || bad "mute: $(jq -c '.speech' "$OUT/mute.json")"
    A logcat -d -s basicly | grep -q ' tts start ' && bad "mute: something was spoken" || ok "mute: nothing spoken (no tts start in logcat)"
  fi
fi

# ---- tts-fail: an init failure degrades to text only ----
if sec tts-fail; then
  start --es tts_test init_error; sleep 2
  if ask ttsfail "which channel code is used for speech" --ez new_conversation true; then
    jq -e '(.speech.tts | startswith("unavailable")) and (.speech.utterances | length) > 0 and all(.speech.utterances[]; .state == "text_only")
           and ([.lines[] | select(.channel == "speech")] | length) > 0 and .error == null' "$OUT/ttsfail.json" >/dev/null \
      && ok "tts-fail: text only, no crash ($(jq -r '.speech.tts' "$OUT/ttsfail.json"))" || bad "tts-fail: $(jq -c '.speech, .error' "$OUT/ttsfail.json")"
    A logcat -d -s basicly | grep -q 'speech off: unavailable' && ok "tts-fail: the status note is shown" || bad "tts-fail: no status note"
  fi
  start --es tts_test retry; sleep 3
  if ask ttsretry "which channel code is used for speech" --ez new_conversation true --ez mute false && settle ttsretry; then
    jq -e '.speech.tts == "ok" and all(.speech.utterances[]; .state == "done")' "$OUT/ttsretry.json" >/dev/null \
      && ok "tts-fail: retry restores speech" || bad "tts-fail retry: $(jq -c '.speech' "$OUT/ttsretry.json")"
  fi
fi

# ---- cancel: mid-reply, then the next question works ----
if sec cancel; then
  guard
  A logcat -c
  t0=$(A shell date +%s000 | tr -d '\r')
  start --es prompt "'how much battery is left'" --ez new_conversation true
  for i in $(seq 1 300); do A logcat -d -s basicly | grep -q 'say: One moment' && break; sleep 0.2; done
  start --ez cancel true
  for i in $(seq 1 60); do
    sleep 1; A shell cat "$RUN" > "$OUT/cancel.json.tmp" 2>/dev/null
    jq -e --argjson t "$t0" '.started_at_ms >= $t and .finished_at_ms > 0' "$OUT/cancel.json.tmp" >/dev/null 2>&1 && break
  done
  mv "$OUT/cancel.json.tmp" "$OUT/cancel.json"
  A logcat -d -s basicly > "$OUT/cancel-logcat.txt"
  f="$OUT/cancel.json"
  jq -e '.cancelled == true and .cancel_requested_at_ms > 0 and (.lines | last) == {"channel":"notice","text":"[cancelled]"}' "$f" >/dev/null \
    && ok "cancel: cancelled in round $(jq .rounds "$f"), $(jq '.finished_at_ms - .cancel_requested_at_ms' "$f") ms after the request, stop $(jq -c '[.per_round[].stop]' "$f")" \
    || bad "cancel: $(jq -c '{cancelled, rounds, lines, per_round}' "$f")"
  jq -e '(.per_round | last | .stop) == "cancelled" or (.tool_calls | length) == .rounds' "$f" >/dev/null \
    && ok "cancel: no round ran after the cancel (the last round stopped with stop cancelled, or the run stopped after its tool)" || bad "cancel: rounds after the cancel"
  jq -e 'all(.speech.utterances[]; .state != "queued" and .state != "speaking")' "$f" >/dev/null && grep -q 'tts stop (cancel)' "$OUT/cancel-logcat.txt" \
    && ok "cancel: speech stopped ($(jq -c '[.speech.utterances[].state]' "$f"))" || bad "cancel: speech $(jq -c '.speech' "$f")"
  A shell cat "$FILES/log/$(A shell date +%Y%m%d | tr -d '\r').log" | tr -d '\r' > "$OUT/cancel-log.txt"
  awk '/^Q how much battery is left$/ { blk = ""; f = 1 } f { blk = blk $0 "\n" } END { printf "%s", blk }' "$OUT/cancel-log.txt" | grep -m1 '^STAT' | grep -q ' cancelled=1$' \
    && ok "cancel: the log's STAT line ends with cancelled=1: $(grep '^STAT' "$OUT/cancel-log.txt" | tail -n 1)" || bad "cancel: STAT line $(grep '^STAT' "$OUT/cancel-log.txt" | tail -n 1)"
  if ask after-cancel "what time is it" --ez mute true; then
    jq -e '.cancelled == false and .error == null and (.tool_calls | length) >= 1 and (.tool_calls[0].call | test("\"now\""))
           and ([.lines[] | select(.channel == "speech")] | length) >= 2 and (.per_round[0].cached_tokens > 0) and .format_ok' "$OUT/after-cancel.json" >/dev/null \
      && ok "cancel: the next question works, KV prefix reused (round 1 cached $(jq '.per_round[0].cached_tokens' "$OUT/after-cancel.json") tokens): $(jq -c '[.lines[].text]' "$OUT/after-cancel.json")" \
      || bad "cancel: next question $(jq -c '{error, lines, per_round}' "$OUT/after-cancel.json")"
  fi
fi

# ---- voice: permission flow, recognizer availability, error paths ----
voice_wait() { # <name> <event regex>: wait for last-voice.json to have an event matching, save it
  local i
  for i in $(seq 1 30); do
    A shell cat "$FILES/last-voice.json" 2>/dev/null > "$OUT/voice-$1.json"
    jq -e --arg e "$2" 'any(.events[]; (.event + ": " + .detail) | test($e))' "$OUT/voice-$1.json" >/dev/null 2>&1 && return 0
    sleep 1
  done
  return 1
}
if sec voice; then
  A shell pm revoke com.basicly android.permission.RECORD_AUDIO 2>/dev/null; sleep 1
  start --ez voice true
  voice_wait denied '^failed: denied: microphone permission denied' \
    && ok "voice: permission revoked -> denied: $(jq -r '[.events[] | .event + ": " + .detail] | join(" | ")' "$OUT/voice-denied.json" | cut -c1-200)" || bad "voice: revoked: $(cat "$OUT/voice-denied.json")"
  A shell pm grant com.basicly android.permission.RECORD_AUDIO; sleep 1
  A shell dumpsys package com.basicly | grep -E 'RECORD_AUDIO: granted=true' >/dev/null && ok "voice: pm grant RECORD_AUDIO" || bad "voice: grant"
  start --ez voice true
  voice_wait listen '^listen: ' \
    && ok "voice: granted -> listening ($(jq -r '[.events[] | select(.event == "start" or .event == "listen") | .detail] | join("; ")' "$OUT/voice-listen.json"))" || bad "voice: granted: $(cat "$OUT/voice-listen.json")"
  # nobody speaks: the real recognizer ends with a timeout or no-match message
  voice_wait real-end '^failed: (speech_timeout|no_match|network_timeout|network|server)' \
    && ok "voice: silence -> $(jq -r '[.events[] | select(.event == "failed") | .detail][0]' "$OUT/voice-real-end.json")" || bad "voice: silence: $(cat "$OUT/voice-real-end.json")"
  for h in "error:7|^failed: no_match: did not catch that" "error:6|^failed: speech_timeout: heard nothing" "error:1|^failed: network_timeout" \
           "unavailable|^failed: unavailable: no speech recognizer" "denied|^failed: denied: microphone permission denied" "result:|^failed: no_match"; do
    hook="${h%%|*}"; re="${h#*|}"; n="hook-$(printf '%s' "$hook" | tr -c 'a-z0-9' '-')"
    start --es voice_test "$hook"
    voice_wait "$n" "$re" && ok "voice: test hook $hook -> $(jq -r '[.events[] | select(.event == "failed") | .detail][0]' "$OUT/voice-$n.json")" || bad "voice: hook $hook: $(cat "$OUT/voice-$n.json")"
  done
  A logcat -c
  start --es voice_test "'partial:what time'"
  voice_wait partial '^partial: what time$' && ok "voice: partial result passed to the UI" || bad "voice: partial"
  guard
  t0=$(A shell date +%s000 | tr -d '\r')
  start --es voice_test "'result:what time is it'" --ez mute true
  for i in $(seq 1 120); do
    sleep 1; A shell cat "$RUN" > "$OUT/voice-result.json" 2>/dev/null
    jq -e --argjson t "$t0" '.started_at_ms >= $t and .finished_at_ms > 0' "$OUT/voice-result.json" >/dev/null 2>&1 && break
  done
  jq -e '.source == "voice" and .heard == "what time is it" and .question == "what time is it" and .error == null and .settings.allow_confirm == false' "$OUT/voice-result.json" >/dev/null \
    && ok "voice: a final result is asked, marked source voice, heard = question: $(jq -c '[.lines[].text]' "$OUT/voice-result.json")" || bad "voice: result run $(jq -c '{source, heard, question, error}' "$OUT/voice-result.json")"
  A logcat -d -s basicly | grep -E 'voice ' > "$OUT/voice-logcat.txt"
fi

[ "$rc" = 0 ] && echo "DEVICE M3 TEST PASSED (evidence in $OUT)" || echo "DEVICE M3 TEST FAILED (evidence in $OUT)"
exit "$rc"
