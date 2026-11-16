# Channel handlers, sourced by bin/ask.
#   S say    T text    G graphics    (X tool calls are handled in bin/ask)

have() { command -v "$1" >/dev/null 2>&1; }

# --- S: speech -------------------------------------------------------------
# Sentences go through a FIFO to one background reader, so they are spoken in
# order without blocking the model.

SAY_FIFO=""
SAY_PID=""

say_start() {
  if have termux-tts-speak && [ -z "${BASICLY_MUTE:-}" ]; then
    SAY_FIFO="$(mktemp -u "${TMPDIR:-/tmp}/basicly-say.XXXXXX")"
    mkfifo "$SAY_FIFO" || { SAY_FIFO=""; return 0; }
    ( while IFS= read -r s; do termux-tts-speak "$s"; done <"$SAY_FIFO" ) &
    SAY_PID=$!
    exec 9>"$SAY_FIFO"
  fi
}

say() {
  printf '[say] %s\n' "$1"
  if [ -n "$SAY_FIFO" ]; then printf '%s\n' "$1" >&9; fi
}

say_stop() {
  if [ -n "$SAY_FIFO" ]; then
    exec 9>&-
    wait "$SAY_PID" 2>/dev/null
    rm -f "$SAY_FIFO"
    SAY_FIFO=""
  fi
}

# --- T: text ---------------------------------------------------------------

text() { printf '%s\n' "$1"; }

# --- G: graphics -----------------------------------------------------------
# G lines are collected, then rendered as one Graphviz DOT diagram. Graphics
# code is untrusted: only DOT is accepted, and attributes that read files are
# refused.

GFX_BUF=""
GFX_N=0
GFX_BAD=0

gfx_add() { GFX_BUF+="$1"$'\n'; }

gfx_flush() {
  [ -z "$GFX_BUF" ] && return 0
  local src="$GFX_BUF" dir base
  GFX_BUF=""
  case "$src" in
    digraph*|graph*|"strict "*) ;;
    *) echo "[graphics refused: only Graphviz DOT is accepted]"; GFX_BAD=1; return 0 ;;
  esac
  if printf '%s' "$src" | grep -Eqi '(image|shapefile|fontpath|imagepath|fontname)[[:space:]]*='; then
    echo "[graphics refused: attribute not allowed]"; GFX_BAD=1; return 0
  fi
  dir="${BASICLY_OUT_DIR:-$BASICLY_HOME/out}"
  mkdir -p "$dir"
  GFX_N=$((GFX_N + 1))
  base="$dir/$(date +%Y%m%d-%H%M%S)-$$-$GFX_N"
  printf '%s' "$src" >"$base.dot"
  if ! have dot; then
    echo "[graphics saved: $base.dot (install graphviz to render)]"
    return 0
  fi
  if dot -Tpng -Gsize="${BASICLY_GFX_SIZE:-3.2,2.4}" -Gdpi=100 -o "$base.png" "$base.dot" 2>/dev/null; then
    echo "[graphics: $base.png]"
    if have termux-open && [ -z "${BASICLY_MUTE:-}" ]; then termux-open "$base.png"; fi
  else
    rm -f "$base.png"
    echo "[graphics failed to render: $base.dot]"
    GFX_BAD=1
  fi
}
