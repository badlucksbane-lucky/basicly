#!/bin/bash
# tests/eval/run.sh -- run basicly's eval set (tests/eval/questions.tsv) through the INSTALLED Android app on
# the Pixel, headless, and score it (tests/eval/score.sh). Runs ON THE PI over adb (jq + adb only, nothing
# is compiled).
#
#   tests/eval/run.sh <out-dir>            BASICLY_ADB_SERIAL (or ADB_SERIAL; unset = adb's only device; <ip>:5555 over Wi-Fi adb)
#     ONLY='p0[1-3]|t01'                   only the rows whose id matches this regex (default: all)
#     EXTRAS='--ez no_grammar true'        extra am-start extras for every question
#     PREFIX=<file>                        the prefix.txt the echo check compares with (default: the repo's)
#     NO_SYNC=1                            do not touch the device library
#     MODEL=<file name>                    switch the app to models/<file name> first (--es model; "default" = back to
#                                          the default model) and check every row ran on it; the switch's outcome
#                                          is saved as <out-dir>/model-select.json (load_ms = a load of that model)
#     NO_MEMINFO=1                         do not record `dumpsys meminfo com.basicly` after every row (meminfo.tsv)
#     PUSH_PROMPT=1                        also push the repo's prompts/prefix.txt and grammar/lines.gbnf into
#                                          the app's files dir (for trying a prompt without rebuilding the APK;
#                                          the app restores its packaged copies on its next process start)
#
# Before the run the device library is made equal to basicly/library/*.txt: every repo passage is pushed
# (overwriting the device copy) and every other file in the device library (an earlier note_add note, a
# pushed test passage) is copied to <out-dir>/device-library-backup/ and then removed. A row that starts a
# conversation is sent with --ez new_conversation true (ignored by an app without conversation history,
# i.e. the baseline); a multi-turn row is not, so it continues the conversation of the row before it.
# Each run's last-run.json is saved as <out-dir>/<id>.json, logcat (tag basicly) as <out-dir>/logcat.txt.
# Memory: after every row, the app's TOTAL PSS / TOTAL RSS / Native Heap and the phone's free swap go to
# <out-dir>/meminfo.tsv (peaks in memory-summary.txt); low-memory kills seen in logcat (lmkd, am_kill) go to
# <out-dir>/lmk.txt; the battery's level and charge counter before every row to battery.txt, its temperature and
# the phone's thermal status (0 none .. 3 severe: throttling) to thermal.txt.
set -u
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
. "$(cd "$(dirname "$0")" && pwd)/../../scripts/local-env.sh"   # basicly/local.env
S="$BASICLY_ADB_SERIAL"   # empty = adb's only attached device
OUT="${1:?usage: tests/eval/run.sh <out-dir>}"
ONLY="${ONLY:-.}"
EXTRAS="${EXTRAS:-}"
FILES=/sdcard/Android/data/com.basicly/files
RUN="$FILES/last-run.json"
mkdir -p "$OUT"
basicly_adb get-state >/dev/null 2>&1 || { echo "no adb device ${S:-(none attached, or several: set BASICLY_ADB_SERIAL)}" >&2; exit 1; }

if [ -z "${NO_SYNC:-}" ]; then
  mkdir -p "$OUT/device-library-backup"
  for f in $(basicly_adb shell ls "$FILES/library/" 2>/dev/null | tr -d '\r'); do
    [ -f "$ROOT/library/$f" ] && continue
    basicly_adb pull "$FILES/library/$f" "$OUT/device-library-backup/$f" >/dev/null && basicly_adb shell rm "$FILES/library/$f"
    echo "removed from the device library (copy in $OUT/device-library-backup/): $f"
  done
  for f in "$ROOT"/library/*.txt; do basicly_adb push "$f" "$FILES/library/" >/dev/null; done
  echo "device library = basicly/library ($(ls "$ROOT"/library/*.txt | wc -l) passages)"
fi

if [ -n "${PUSH_PROMPT:-}" ]; then
  basicly_adb push "$ROOT/prompts/prefix.txt" "$FILES/prompts/" >/dev/null && basicly_adb push "$ROOT/grammar/lines.gbnf" "$FILES/grammar/" >/dev/null \
    && echo "pushed prompts/prefix.txt and grammar/lines.gbnf" | tee "$OUT/pushed-prompt.txt"
fi
basicly_adb logcat -b all -c   # all buffers, so lmk.txt below only sees this run's kills
basicly_adb shell dumpsys package com.basicly | grep -E 'versionName|lastUpdateTime' | tr -d '\r' > "$OUT/app-version.txt"
cp "$HERE/questions.tsv" "$OUT/questions.tsv"
cp "${PREFIX:-$ROOT/prompts/prefix.txt}" "$OUT/prefix.txt"
cp "$ROOT/grammar/lines.gbnf" "$OUT/lines.gbnf"
echo "extras: ${EXTRAS:-(none)}" > "$OUT/extras.txt"
basicly_adb shell cat /proc/meminfo | tr -d '\r' > "$OUT/proc-meminfo-before.txt"

# MODEL: switch first (unload, conversation reset, load, persisted by the app), bounded wait for last-model.json
if [ -n "${MODEL:-}" ]; then
  case "$MODEL" in */*|*\'*|*' '*) echo "MODEL must be a plain file name: $MODEL" >&2; exit 2 ;; esac
  t0=$(basicly_adb shell date +%s000 | tr -d '\r')
  basicly_adb shell am start -n com.basicly/.HeadlessActivity --es model "'$MODEL'" >/dev/null 2>&1
  for i in $(seq 1 240); do
    sleep 1
    basicly_adb shell cat "$FILES/last-model.json" 2>/dev/null > "$OUT/model-select.json.tmp" || continue
    jq -e --argjson t "$t0" '.at_ms >= $t' "$OUT/model-select.json.tmp" >/dev/null 2>&1 && break
  done
  mv "$OUT/model-select.json.tmp" "$OUT/model-select.json"
  if ! jq -e --argjson t "$t0" '.at_ms >= $t and .ok' "$OUT/model-select.json" >/dev/null 2>&1; then
    echo "model switch to $MODEL failed: $(jq -c . "$OUT/model-select.json" 2>/dev/null)" >&2; exit 1
  fi
  MODEL_FILE=$(jq -r .model "$OUT/model-select.json")   # = MODEL, or the default model's name for MODEL=default
  echo "model: $(jq -r '"\(.model) (loaded: \(.loaded), \(.load_ms) ms, switched: \(.switched))"' "$OUT/model-select.json")" | tee "$OUT/model.txt"
fi

meminfo() {   # meminfo <id>: one line of meminfo.tsv (KB)
  [ -n "${NO_MEMINFO:-}" ] && return 0
  local m sw
  m=$(basicly_adb shell dumpsys meminfo com.basicly | tr -d '\r')
  sw=$(basicly_adb shell cat /proc/meminfo | tr -d '\r' | awk '/^SwapFree:/ {print $2}')
  printf '%s\t%s\t%s\t%s\t%s\n' "$1" \
    "$(printf '%s\n' "$m" | awk '$1 == "TOTAL" && $2 == "PSS:" {print $3}')" \
    "$(printf '%s\n' "$m" | awk '$1 == "TOTAL" && $2 == "PSS:" {print $6}')" \
    "$(printf '%s\n' "$m" | awk '$1 == "Native" && $2 == "Heap" {print $3; exit}')" "$sw" \
    "$(printf '%s\n' "$m" | awk '$1 == "TOTAL" && $2 == "PSS:" {print $10}')" >> "$OUT/meminfo.tsv"
}
[ -n "${NO_MEMINFO:-}" ] || printf 'id\tpss_kb\trss_kb\tnative_heap_pss_kb\tswap_free_kb\tswap_pss_kb\n' > "$OUT/meminfo.tsv"

# ask <id> <question> <reset 0|1>: run it, wait (bounded) for a last-run.json started after the launch
ask() {
  local id="$1" q="$2" reset="$3" t0 i f="$OUT/$1.json" ex="$EXTRAS"
  [ "$reset" = 1 ] && ex="$ex --ez new_conversation true"
  t0=$(basicly_adb shell date +%s000 | tr -d '\r')
  basicly_adb shell am start -n com.basicly/.HeadlessActivity --es prompt "'$q'" $ex >/dev/null 2>&1
  for i in $(seq 1 400); do
    sleep 1
    basicly_adb shell cat "$RUN" 2>/dev/null > "$f.tmp" || continue
    if jq -e --argjson t "$t0" '.started_at_ms >= $t and .finished_at_ms > 0' "$f.tmp" >/dev/null 2>&1; then
      mv "$f.tmp" "$f"
      printf '%-4s %3ss %s\n' "$id" "$(jq -r '((.finished_at_ms - .started_at_ms) / 1000 | floor)' "$f")" \
        "$(jq -c '[.lines[] | select(.channel != "decline") | .text][:3]' "$f" | cut -c1-150)"
      return 0
    fi
  done
  rm -f "$f.tmp"; echo "$id: no last-run.json after 400 s" >&2; return 1
}

# battery guard: never run the phone flat (it shut down once on the Pi's 500 mA USB, which supplies less than
# inference draws). On AC/wireless power the run stops below MIN_BATTERY percent (default 10); on USB or no
# power it stops below MIN_BATTERY_USB percent (default 30).
battery_ok() {
  local b lvl min
  b=$(basicly_adb shell dumpsys battery | tr -d '\r')
  lvl=$(printf '%s\n' "$b" | sed -n 's/^  level: //p')
  if printf '%s\n' "$b" | grep -Eq '^  (AC|Wireless) powered: true'; then min="${MIN_BATTERY:-10}"; else min="${MIN_BATTERY_USB:-30}"; fi
  if [ "${lvl:-0}" -lt "$min" ]; then echo "STOP: battery ${lvl}% < ${min}% ($(printf '%s\n' "$b" | grep -E '^  (AC|USB|Wireless) powered: true' | tr -d ' ' | tr '\n' ' '))" >&2; return 1; fi
  printf '%s %s %s charge_counter_uah=%s\n' "$(date +%H:%M:%S)" "${lvl}%" "$(printf '%s\n' "$b" | grep -E '^  (AC|USB|Wireless) powered: true' | tr -d ' ' | tr '\n' ' ')" \
    "$(printf '%s\n' "$b" | sed -n 's/^  Charge counter: //p')" >> "$OUT/battery.txt"
  printf '%s battery_temp_tenths=%s thermal_status=%s\n' "$(date +%H:%M:%S)" "$(printf '%s\n' "$b" | sed -n 's/^  temperature: //p')" \
    "$(basicly_adb shell dumpsys thermalservice | tr -d '\r' | sed -n 's/^Thermal Status: //p')" >> "$OUT/thermal.txt"
}

prev_group=-
while IFS=$'\t' read -r -u 3 id kind expect group question; do
  case "$id" in ''|'#'*|id) continue ;; esac
  [[ "$id" =~ $ONLY ]] || continue
  reset=1
  [ "$kind" = multi-turn ] && [ "$group" = "$prev_group" ] && reset=0
  prev_group="$group"
  battery_ok || { echo "battery guard: stopped before $id" | tee -a "$OUT/battery-stop.txt"; break; }
  ask "$id" "$question" "$reset"
  meminfo "$id"
done 3< "$HERE/questions.tsv"
battery_ok >/dev/null 2>&1 || true   # the level and charge counter after the last row

basicly_adb logcat -d -s basicly > "$OUT/logcat.txt" 2>/dev/null
basicly_adb logcat -d -b main,system,events 2>/dev/null | grep -iE 'lowmemorykiller|lmkd.*kill|am_kill|am_low_memory|Killing [0-9]+:com\.basicly' > "$OUT/lmk.txt" || true
basicly_adb shell cat /proc/meminfo | tr -d '\r' > "$OUT/proc-meminfo-after.txt"
basicly_adb shell dumpsys meminfo com.basicly | tr -d '\r' > "$OUT/meminfo-final.txt"
if [ -s "$OUT/meminfo.tsv" ]; then
  awk -F'\t' 'NR > 1 && $2 != "" { if ($2 > p) p = $2; if ($3 > r) r = $3; if ($4 > n) n = $4; if (s == "" || $5 < s) s = $5; if ($6 > w) w = $6; k++ }
       END { printf "rows %d, peak TOTAL PSS %d KB, peak TOTAL RSS %d KB, peak Native Heap PSS %d KB, lowest SwapFree %d KB, peak app SWAP PSS %d KB\n", k, p, r, n, s, w }' \
    "$OUT/meminfo.tsv" | tee "$OUT/memory-summary.txt"
fi
echo "low-memory kill lines in logcat: $(wc -l < "$OUT/lmk.txt")" | tee -a "$OUT/memory-summary.txt"
if [ -n "${MODEL:-}" ]; then
  other=$(for f in "$OUT"/*.json; do case "$(basename "$f")" in model-select.json) continue ;; esac
            jq -r --arg m "$MODEL_FILE" 'select(.model_path? and (.model_path != "") and ((.model_path | endswith("/" + $m)) | not)) | input_filename' "$f" 2>/dev/null; done)
  [ -z "$other" ] && echo "every row ran on $MODEL_FILE" | tee -a "$OUT/model.txt" || { echo "ROWS NOT ON $MODEL_FILE: $other" | tee -a "$OUT/model.txt" >&2; }
fi
"$HERE/score.sh" "$OUT"
