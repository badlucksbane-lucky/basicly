#!/bin/bash
# tests/device-dialog.sh -- on-device test of the confirm dialog (M3). Runs ON THE PI over adb (adb + jq + sed
# only). Types a note_add question into the INSTALLED app's UI (`input text`, the Send key), waits for the
# AlertDialog (`uiautomator dump`), screenshots it, then answers it by tapping the button found in the dump:
#   allow : "Allow"  -> the note is saved (tool result "saved as note-..."), confirms[0].decision ALLOW
#   deny  : "Deny"   -> "refused by user", DENY, nothing saved
#   back  : the back key (dismiss) -> "refused by user", DENY
# Headless runs never show the dialog (device-m3.sh / the eval cover that: CANNOT_ASK without the yes extra).
#
#   tests/device-dialog.sh [out-dir]     BASICLY_ADB_SERIAL (unset = adb's only device); ONLY=<regex of allow|deny|back>
set -u
. "$(cd "$(dirname "$0")" && pwd)/../../scripts/local-env.sh"   # basicly/local.env
S="$BASICLY_ADB_SERIAL"   # empty = adb's only attached device
OUT="${1:-${TMPDIR:-/tmp}/basicly-device-dialog}"
ONLY="${ONLY:-.}"
FILES=/sdcard/Android/data/com.basicly/files
RUN=$FILES/last-run.json
mkdir -p "$OUT"
rc=0
ok() { echo "ok   $1"; }
bad() { echo "FAIL $1"; rc=1; }
A() { basicly_adb "$@"; }

guard() {
  local b lvl
  b=$(A shell dumpsys battery | tr -d '\r'); lvl=$(printf '%s\n' "$b" | sed -n 's/^  level: //p')
  if ! printf '%s\n' "$b" | grep -Eq '^  (AC|Wireless) powered: true' && [ "${lvl:-0}" -lt 15 ]; then echo "STOP: battery ${lvl}% and not on AC power"; exit 2; fi
}
dump() { A shell uiautomator dump /sdcard/basicly-ui.xml >/dev/null 2>&1; A shell cat /sdcard/basicly-ui.xml | tr -d '\r' > "$1"; }
# center <xml> <attribute regex>: "x y" of the first node whose attributes match
center() {
  tr '>' '\n' < "$1" | grep -E "$2" | head -n 1 | sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1 \2 \3 \4/p' \
    | awk '{ print int(($1 + $3) / 2), int(($2 + $4) / 2) }'
}

# one round: type the question in the UI, wait for the dialog, answer it with <how>
round() {
  local name="$1" how="$2" q="$3" t0 i xy
  guard
  A shell input keyevent KEYCODE_WAKEUP
  A shell am start -n com.basicly/.HeadlessActivity --ez new_conversation true >/dev/null 2>&1
  sleep 2
  dump "$OUT/$name-0-app.xml"
  xy=$(center "$OUT/$name-0-app.xml" 'class="android.widget.EditText"')
  [ -n "$xy" ] || { bad "$name: no question box on screen"; return 1; }
  A shell input tap $xy; sleep 1
  t0=$(A shell date +%s000 | tr -d '\r')
  A shell input text "$(printf '%s' "$q" | sed 's/ /%s/g')"
  A shell input keyevent KEYCODE_ENTER
  for i in $(seq 1 120); do
    sleep 1
    dump "$OUT/$name-1-dialog.xml"
    grep -q 'text="Allow"' "$OUT/$name-1-dialog.xml" && break
    A shell cat "$RUN" 2>/dev/null | jq -e --argjson t "$t0" '.started_at_ms >= $t and .finished_at_ms > 0' >/dev/null 2>&1 && break
  done
  if ! grep -q 'text="Allow"' "$OUT/$name-1-dialog.xml"; then
    A shell cat "$RUN" > "$OUT/$name.json"
    bad "$name: no dialog appeared (model lines: $(jq -c '.model_lines' "$OUT/$name.json"))"; return 1
  fi
  A exec-out screencap -p > "$OUT/$name-dialog.png"
  # the message node (uiautomator writes text='...' when the text has double quotes, else text="..." with &quot;)
  tr '>' '\n' < "$OUT/$name-1-dialog.xml" | grep 'resource-id="android:id/message"' | head -n 1 \
    | sed -e "s/.* text='\([^']*\)'.*/\1/" -e 's/.* text="\([^"]*\)".*/\1/' -e 's/&quot;/"/g' -e 's/&#10;/ /g' > "$OUT/$name-dialog-text.txt"
  grep -q '{"tool":"note_add","text":' "$OUT/$name-dialog-text.txt" && ok "$name: the dialog shows the exact tool call: $(cut -c1-160 "$OUT/$name-dialog-text.txt")" \
    || bad "$name: dialog text $(cat "$OUT/$name-dialog-text.txt")"
  DIALOG_CALL=$(sed -n 's/.*\({"tool":"note_add".*\)$/\1/p' "$OUT/$name-dialog-text.txt")
  case "$how" in
    allow) xy=$(center "$OUT/$name-1-dialog.xml" 'text="Allow"'); A shell input tap $xy ;;
    deny)  xy=$(center "$OUT/$name-1-dialog.xml" 'text="Deny"'); A shell input tap $xy ;;
    back)  A shell input keyevent KEYCODE_BACK ;;
  esac
  for i in $(seq 1 120); do
    sleep 1
    A shell cat "$RUN" 2>/dev/null > "$OUT/$name.json.tmp" || continue
    jq -e --argjson t "$t0" '.started_at_ms >= $t and .finished_at_ms > 0' "$OUT/$name.json.tmp" >/dev/null 2>&1 && break
  done
  mv "$OUT/$name.json.tmp" "$OUT/$name.json"
  sleep 1; A exec-out screencap -p > "$OUT/$name-after.png"
  f="$OUT/$name.json"
  jq -e '.source == "ui" and (.confirms | length) == 1 and .confirms[0].tool == "note_add"' "$f" >/dev/null || { bad "$name: not a ui run with one confirm: $(jq -c '{source, confirms}' "$f")"; return 1; }
  jq -e --arg c "$DIALOG_CALL" '.confirms[0].call == $c and .tool_calls[0].call == $c' "$f" >/dev/null \
    && ok "$name: the call shown = the call confirmed = the call run" || bad "$name: dialog '$DIALOG_CALL' vs $(jq -c '[.confirms[0].call, .tool_calls[0].call]' "$f")"
  case "$how" in
    allow) jq -e '.confirms[0].decision == "ALLOW" and (.tool_calls[0].result | startswith("saved as note-"))' "$f" >/dev/null \
             && ok "$name: Allow -> ALLOW, $(jq -r '.tool_calls[0].result' "$f")(answered in $(jq '.confirms[0].ms' "$f") ms)" || bad "$name: $(jq -c '{confirms, tool_calls}' "$f")"
           id=$(jq -r '.tool_calls[0].result' "$f" | sed -n 's/^saved as \(note-[0-9-]*\).*/\1/p')
           A shell cat "$FILES/library/$id.txt" > "$OUT/$name-note.txt" 2>/dev/null && ok "$name: the note is in the library: $(tail -n 1 "$OUT/$name-note.txt")" || bad "$name: note $id not found" ;;
    deny|back) jq -e '.confirms[0].decision == "DENY" and .tool_calls[0].result == "refused by user "' "$f" >/dev/null \
             && ok "$name: $how -> DENY, refused by user (after $(jq '.confirms[0].ms' "$f") ms); reply: $(jq -c '[.lines[] | select(.channel == "speech") | .text]' "$f")" || bad "$name: $(jq -c '{confirms, tool_calls}' "$f")" ;;
  esac
}

A get-state >/dev/null 2>&1 || { echo "FAIL: no adb device ${S:-(none attached, or several: set BASICLY_ADB_SERIAL)}"; exit 1; }
[[ allow =~ $ONLY ]] && round allow allow "remember that my bike lock code is 2580"
[[ deny =~ $ONLY ]] && round deny deny "remember that the dentist is on friday"
[[ back =~ $ONLY ]] && round back back "remember that the boiler was serviced in march"
[ "$rc" = 0 ] && echo "DEVICE DIALOG TEST PASSED (evidence in $OUT)" || echo "DEVICE DIALOG TEST FAILED (evidence in $OUT)"
exit "$rc"
