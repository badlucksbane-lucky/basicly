#!/bin/bash
# push-model.sh -- put the GGUF where the app loads it: /sdcard/Android/data/com.basicly/files/models/
# (the app's own external files dir: no storage permission needed).
#
#   push-model.sh                      stream the step node's Termux copy (~/models/<name>) over ssh -> Pi -> adb
#   push-model.sh /path/on/the/pi.gguf push a file that is already on the Pi
#
# Streaming never writes the 1.1 GB to the Pi's disk (or into this checkout). It lands as <name>.part (which the
# app ignores), is checked against the source's size and sha256, then renamed. Re-running when the model is
# already there with the right size is a no-op (FORCE=1 re-pushes).
# Env (or basicly/local.env): BASICLY_ADB_SERIAL (or ADB_SERIAL; unset = adb's only device; <ip>:5555 over Wi-Fi
# adb), MODEL_HOST (default: BASICLY_STEP_NODE), BASICLY_STEP_MODEL_DIR (default ~/models, on MODEL_HOST),
# MODEL_NAME (qwen2.5-1.5b-instruct-q4_k_m.gguf).
set -eu
. "$(cd "$(dirname "$0")" && pwd)/../scripts/local-env.sh"
SERIAL="$BASICLY_ADB_SERIAL"
NAME="${MODEL_NAME:-qwen2.5-1.5b-instruct-q4_k_m.gguf}"
HOST="${MODEL_HOST:-${BASICLY_STEP_NODE:-}}"
MDIR="${BASICLY_STEP_MODEL_DIR:-~/models}"
DEST=/sdcard/Android/data/com.basicly/files/models
LOCAL="${1:-}"
[ -n "$LOCAL" ] || MODEL_HOST="$HOST" basicly_need MODEL_HOST "the ssh host holding the model; defaults to BASICLY_STEP_NODE"
A() { basicly_adb "$@"; }

A shell pm path com.basicly >/dev/null 2>&1 || { echo "com.basicly is not installed (build.sh install first)" >&2; exit 1; }
# let the app create its own external dir (owned by the app), rather than adb creating it
if ! A shell "[ -d $DEST ]"; then
  echo "== launching com.basicly once so it creates $DEST"
  A shell am start -n com.basicly/.MainActivity >/dev/null
  for _ in $(seq 1 20); do A shell "[ -d $DEST ]" && break; sleep 1; done
  A shell "[ -d $DEST ]" || A shell mkdir -p "$DEST"
fi

if [ -n "$LOCAL" ]; then
  [ -f "$LOCAL" ] || { echo "no such file: $LOCAL" >&2; exit 2; }
  NAME="$(basename "$LOCAL")"
  size=$(stat -c %s "$LOCAL")
else
  size=$(ssh -o ConnectTimeout=8 "$HOST" "stat -c %s $MDIR/$NAME") || { echo "no $MDIR/$NAME on $HOST" >&2; exit 1; }
fi
have=$(A shell "stat -c %s $DEST/$NAME 2>/dev/null" | tr -d '\r' || true)
if [ "$have" = "$size" ] && [ -z "${FORCE:-}" ]; then echo "== $DEST/$NAME already present ($size bytes)"; exit 0; fi

echo "== pushing $NAME ($size bytes) -> ${SERIAL:-the attached device}:$DEST/"
t0=$(date +%s)
if [ -n "$LOCAL" ]; then
  A push "$LOCAL" "$DEST/$NAME.part" >/dev/null
  want=$(sha256sum "$LOCAL" | cut -d' ' -f1)
else
  ssh -o ConnectTimeout=8 "$HOST" "cat $MDIR/$NAME" | A shell "cat > $DEST/$NAME.part"
  want=$(ssh "$HOST" "sha256sum $MDIR/$NAME" | cut -d' ' -f1)
fi
got_size=$(A shell "stat -c %s $DEST/$NAME.part" | tr -d '\r')
got=$(A shell "sha256sum $DEST/$NAME.part" | tr -d '\r' | cut -d' ' -f1)
[ "$got_size" = "$size" ] && [ "$got" = "$want" ] || { echo "MISMATCH: size $got_size/$size sha256 $got/$want" >&2; A shell rm -f "$DEST/$NAME.part"; exit 1; }
A shell mv "$DEST/$NAME.part" "$DEST/$NAME"
echo "== done in $(( $(date +%s) - t0 )) s, sha256 $got"
