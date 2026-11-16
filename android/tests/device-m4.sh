#!/bin/bash
# tests/device-m4.sh -- on-device test of M4 (the G channel: Graphviz in the isolated :gv process, the PNG,
# the limits, the isolation, the fuzz run). Part of `build.sh device-test`. Runs ON THE PI and drives the
# INSTALLED app on the Pixel over adb (adb + jq + file only, nothing is compiled).
#
#   render    hand-fed DOT (--es dot_file, no model): tests/fixtures/xdot/notes-flow.dot renders, the PNG is a real
#             PNG of at most 320x240 with ink on it, and the labels drawn are the expected ones; the :gv process is
#             isolated (Process.isIsolated, its own uid); the URL/href fixture renders with no extra ops
#   refused   non-DOT and a forbidden attribute (Graphics.check), a quoted attribute name (the stricter check):
#             each gets its refusal notice; a DOT comment between the name and '=' (image/**/=, image /* x */ =,
#             image // c + newline + =) is refused too
#   trust     the headless extras from a sender that is not the shell-via-HeadlessActivity or the app: adb straight
#             to MainActivity (the platform reports uid -1) with --es dot is ignored (no last-dot.json, a logcat
#             note), and a HeadlessActivity run right after still works
#   syntax    a syntax error: the failure notice + "[graphics error: syntax: ...]" with Graphviz's message, no crash;
#             a DOT with a NUL byte: refused by the native library as a syntax error
#   limits    too big (bytes, before layout), too many nodes, too many edges, a label too long (in the native library)
#   patho     tests/fixtures/pathological/: mincross-timeout.dot is stopped by the layout timeout, minlen-memory.dot
#             by the memory cap; each comes back within timeout + grace, the :gv process is replaced, the next
#             diagram renders, and the app answers a question afterwards (model + G channel both alive)
#   crashers  tests/fixtures/crashers/*.dot (fuzz finds that crashed unpatched Graphviz) all render
#   files     DOT straight to the native library (--es gv_raw, no Java checks): an image attribute naming a real
#             app file and an HTML <IMG> load nothing (Graphviz: "file loading is disabled ..." / "Not built with
#             libexpat"), no I op in the xdot
#   fuzz      --ei gv_fuzz 200: 200 malformed / randomised inputs, every one returns (no crash, none late)
#
#   tests/device-m4.sh [out-dir]       BASICLY_ADB_SERIAL (unset = adb's only device); ONLY=<regex of sections>
#   tests/device-m4.sh --fixtures      re-render tests/fixtures/xdot/*.dot and overwrite their .xdot files
set -u
. "$(cd "$(dirname "$0")" && pwd)/../../scripts/local-env.sh"   # basicly/local.env
S="$BASICLY_ADB_SERIAL"   # empty = adb's only attached device
HERE="$(cd "$(dirname "$0")" && pwd)"
FIXTURES=0; [ "${1:-}" = --fixtures ] && { FIXTURES=1; shift; }
OUT="${1:-${TMPDIR:-/tmp}/basicly-device-m4}"
ONLY="${ONLY:-.}"
FILES=/sdcard/Android/data/com.basicly/files
RUN=$FILES/last-run.json
mkdir -p "$OUT"
rc=0
ok() { echo "ok   $1"; }
bad() { echo "FAIL $1"; rc=1; }
A() { basicly_adb "$@"; }
start() { A shell am start -n com.basicly/.HeadlessActivity "$@" >/dev/null 2>&1; }
sec() { [[ "$1" =~ $ONLY ]]; }

guard() {
  local b lvl
  b=$(A shell dumpsys battery | tr -d '\r'); lvl=$(printf '%s\n' "$b" | sed -n 's/^  level: //p')
  printf '%s\n' "$b" > "$OUT/battery-$(date +%H%M%S).txt"
  if ! printf '%s\n' "$b" | grep -Eq '^  (AC|Wireless) powered: true' && [ "${lvl:-0}" -lt 15 ]; then
    echo "STOP: battery ${lvl}% and not on AC power"; exit 2
  fi
}

# draw <name> <local .dot file>: push it as files/fx-<name>.dot, render it with --es dot_file, wait (bounded) for
# last-dot.json -> $OUT/<name>.json
draw() {
  local name="$1" src="$2" i
  guard
  A push "$src" "$FILES/fx-$name.dot" >/dev/null || { bad "$name: push"; return 1; }
  A shell rm -f "$FILES/last-dot.json"
  start --es dot_file "fx-$name.dot"
  for i in $(seq 1 60); do
    sleep 1
    A shell cat "$FILES/last-dot.json" 2>/dev/null > "$OUT/$name.json.tmp" && jq -e .render "$OUT/$name.json.tmp" >/dev/null 2>&1 \
      && { mv "$OUT/$name.json.tmp" "$OUT/$name.json"; return 0; }
  done
  rm -f "$OUT/$name.json.tmp"; bad "$name: no last-dot.json after 60 s"; return 1
}
dotfile() { local f="$OUT/$1.dot"; printf '%s' "$2" > "$f"; echo "$f"; }

# raw <name> <dot>: --es gv_raw (no Java checks) -> $OUT/<name>.json
raw() {
  local name="$1" dot="$2" i q
  guard
  A shell rm -f "$FILES/last-gvraw.json"
  q=$(printf '%s' "$dot" | sed "s/'/'\\\\''/g")
  start --es gv_raw "'$q'"
  for i in $(seq 1 30); do
    sleep 1
    A shell cat "$FILES/last-gvraw.json" 2>/dev/null > "$OUT/$name.json.tmp" && jq -e .kind "$OUT/$name.json.tmp" >/dev/null 2>&1 \
      && { mv "$OUT/$name.json.tmp" "$OUT/$name.json"; return 0; }
  done
  rm -f "$OUT/$name.json.tmp"; bad "$name: no last-gvraw.json after 30 s"; return 1
}

ask() {
  local name="$1" q="$2" t0 i f="$OUT/$1.json"; shift 2
  guard
  t0=$(A shell date +%s000 | tr -d '\r')
  start --es prompt "'$q'" --ez mute true "$@"
  for i in $(seq 1 180); do
    sleep 1
    A shell cat "$RUN" 2>/dev/null > "$f.tmp" || continue
    if jq -e --argjson t "$t0" '.started_at_ms >= $t and .finished_at_ms > 0' "$f.tmp" >/dev/null 2>&1; then mv "$f.tmp" "$f"; return 0; fi
  done
  rm -f "$f.tmp"; bad "$name: no last-run.json after 180 s"; return 1
}

A get-state >/dev/null 2>&1 || { echo "FAIL: no adb device ${S:-(none attached, or several: set BASICLY_ADB_SERIAL)}"; exit 1; }
APP_UID=$(A shell pm list packages -U com.basicly | tr -d '\r' | sed -n 's/^package:com\.basicly uid:\([0-9]*\).*/\1/p' | head -1)

if [ "$FIXTURES" = 1 ]; then
  for f in "$HERE"/fixtures/xdot/*.dot; do
    n=$(basename "$f" .dot)
    draw "fx-$n" "$f" || continue
    x=$(jq -r .render.xdot "$OUT/fx-$n.json")
    [ "$x" != null ] && A shell cat "$x" > "$HERE/fixtures/xdot/$n.xdot" && echo "fixture $n.xdot ($(wc -c < "$HERE/fixtures/xdot/$n.xdot") bytes)"
  done
  exit $rc
fi

if sec render; then
  draw render "$HERE/fixtures/xdot/notes-flow.dot" && {
    J="$OUT/render.json"
    jq -e '.render.kind == "ok" and .render.bad == false and (.render.notice | test("^\\[graphics: /storage/.*/files/out/[0-9]{8}-[0-9]{6}-[0-9]+\\.png\\]$"))' "$J" >/dev/null \
      && ok "render: hand-fed DOT -> [graphics: <out>/<ts>-<n>.png]" || bad "render: notice $(jq -c .render.notice "$J")"
    want=$(sort "$HERE/fixtures/xdot/notes-flow.expect" | tr '\n' '|'); got=$(jq -r '.render.texts[]' "$J" | sort | tr '\n' '|')
    [ "$want" = "$got" ] && ok "render: the drawn labels are the expected ones ($got)" || bad "render: labels want $want got $got"
    png=$(jq -r .render.png "$J"); A pull "$png" "$OUT/render.png" >/dev/null 2>&1
    info=$(file "$OUT/render.png")
    w=$(printf '%s' "$info" | sed -n 's/.*PNG image data, \([0-9]*\) x \([0-9]*\).*/\1/p'); h=$(printf '%s' "$info" | sed -n 's/.*PNG image data, \([0-9]*\) x \([0-9]*\).*/\2/p')
    [ -n "$w" ] && [ "$w" -le 320 ] && [ "$h" -le 240 ] && [ "$w" = "$(jq .render.width "$J")" ] \
      && ok "render: a real PNG, ${w}x${h} (fits 320x240), saved next to the .dot" || bad "render: PNG: $info"
    jq -e '.render.ink_pixels > 500' "$J" >/dev/null && ok "render: $(jq .render.ink_pixels "$J") non-white pixels (not blank)" || bad "render: blank image"
    jq -e '(.render.dot | sub("\\.dot$"; "")) == (.render.png | sub("\\.png$"; ""))' "$J" >/dev/null && ok "render: .png next to its .dot" || bad "render: paths"
    p=$(jq -r .gv_process "$J")
    gv_uid=$(printf '%s' "$p" | sed -n 's/.* uid \([0-9]*\) .*/\1/p')
    printf '%s' "$p" | grep -q 'isolated true' && [ -n "$gv_uid" ] && [ -n "$APP_UID" ] && [ "$gv_uid" != "$APP_UID" ] \
      && ok "render: Graphviz ran in the isolated :gv process ($p; app uid $APP_UID)" || bad "render: gv process: $p (app uid $APP_UID)"
    A shell ps -A -o PID,USER,NAME | tr -d '\r' | grep -E 'com\.basicly' > "$OUT/ps.txt"
    grep -q 'com.basicly:gv' "$OUT/ps.txt" && ok "render: ps shows the :gv process: $(grep 'com.basicly:gv' "$OUT/ps.txt" | tr -s ' ')" || bad "render: no :gv in ps"
    A exec-out screencap -p > "$OUT/render-screen.png"
  }
  draw url "$HERE/fixtures/xdot/url-href.dot" && {
    jq -e '.render.kind == "ok" and .render.images_skipped == 0 and .render.texts == ["a","b"]' "$OUT/url.json" >/dev/null \
      && ok "render: URL/href/edgehref=file:// attributes render as a plain a->b graph (nothing extra drawn)" || bad "render: url fixture $(jq -c .render "$OUT/url.json")"
  }
fi

if sec refused; then
  draw notdot "$(dotfile notdot 'hello there')" && { jq -e '.render.notice == "[graphics refused: only Graphviz DOT is accepted]" and .render.bad' "$OUT/notdot.json" >/dev/null && ok "refused: non-DOT" || bad "refused: non-DOT $(jq -c .render.notice "$OUT/notdot.json")"; }
  draw attr "$(dotfile attr 'digraph { a [image="/sdcard/x.png"] }')" && { jq -e '.render.notice == "[graphics refused: attribute not allowed]" and .render.png == null' "$OUT/attr.json" >/dev/null && ok "refused: image= (Graphics.check)" || bad "refused: attr $(jq -c .render.notice "$OUT/attr.json")"; }
  draw quoted "$(dotfile quoted 'digraph { a ["image"="/sdcard/x.png"] }')" && { jq -e '.render.notice == "[graphics refused: attribute not allowed]" and .render.png == null' "$OUT/quoted.json" >/dev/null && ok "refused: \"image\"= (the stricter check)" || bad "refused: quoted $(jq -c .render.notice "$OUT/quoted.json")"; }
  draw cblock "$(dotfile cblock 'digraph { a [image/**/="/sdcard/x.png"] }')" && { jq -e '.render.notice == "[graphics refused: attribute not allowed]" and .render.png == null and .render.kind == ""' "$OUT/cblock.json" >/dev/null && ok "refused: image/**/= (comments stripped)" || bad "refused: cblock $(jq -c .render "$OUT/cblock.json")"; }
  draw cspace "$(dotfile cspace 'digraph { a [image /* x */ = "/sdcard/x.png"] }')" && { jq -e '.render.notice == "[graphics refused: attribute not allowed]" and .render.png == null and .render.kind == ""' "$OUT/cspace.json" >/dev/null && ok "refused: image /* x */ = (comments stripped)" || bad "refused: cspace $(jq -c .render "$OUT/cspace.json")"; }
  draw cline "$(dotfile cline "$(printf 'digraph { a [image // c\n="/sdcard/x.png"] }')")" && { jq -e '.render.notice == "[graphics refused: attribute not allowed]" and .render.png == null and .render.kind == ""' "$OUT/cline.json" >/dev/null && ok "refused: image // c + newline + = (the stricter check, comments stripped)" || bad "refused: cline $(jq -c .render "$OUT/cline.json")"; }
fi

if sec trust; then
  guard
  A shell rm -f "$FILES/last-dot.json"
  A logcat -c
  A shell am start -n com.basicly/.MainActivity --es dot "'digraph { untrusted -> run }'" >/dev/null 2>&1
  sleep 4
  A logcat -d -s basicly > "$OUT/trust-logcat.txt"
  if ! A shell ls "$FILES/last-dot.json" >/dev/null 2>&1 && grep -q "ignoring its extras \[dot\]" "$OUT/trust-logcat.txt"; then
    ok "trust: adb straight to MainActivity: $(grep -o 'launch from uid -\?[0-9]* .*ignoring its extras \[dot\]' "$OUT/trust-logcat.txt" | head -1)"
  else bad "trust: a direct MainActivity launch was not ignored (see $OUT/trust-logcat.txt)"; fi
  draw trusted "$(dotfile trusted 'digraph { trusted -> run }')" && { jq -e '.render.kind == "ok" and .render.texts == ["trusted","run"]' "$OUT/trusted.json" >/dev/null && ok "trust: the next run through HeadlessActivity renders" || bad "trust: trusted $(jq -c .render "$OUT/trusted.json")"; }
fi

if sec syntax; then
  draw syntax "$(dotfile syntax 'digraph { a -> -> b }')" && {
    jq -e '(.render.notice | test("^\\[graphics failed to render: .*\\.dot\\]$")) and (.render.detail | test("^\\[graphics error: syntax: syntax error in line 1")) and .render.bad' "$OUT/syntax.json" >/dev/null \
      && ok "syntax: $(jq -r .render.notice "$OUT/syntax.json" | sed 's#/storage.*/out/#.../#') $(jq -r .render.detail "$OUT/syntax.json")" || bad "syntax: $(jq -c .render "$OUT/syntax.json")"
  }
  printf 'digraph { a\0 -> b }' > "$OUT/nul.dot"
  draw nul "$OUT/nul.dot" && { jq -e '.render.kind == "syntax" and (.render.messages | test("NUL"))' "$OUT/nul.json" >/dev/null && ok "syntax: a NUL byte is refused by the native library" || bad "syntax: NUL $(jq -c .render "$OUT/nul.json")"; }
fi

if sec limits; then
  { printf 'digraph {\n'; for i in $(seq 1 900); do printf '  node%d;\n' "$i"; done; printf '}\n'; } > "$OUT/big.dot"
  draw big "$OUT/big.dot" && { jq -e '(.render.notice | test("^\\[graphics refused: too big: [0-9]+ bytes \\(limit 8192\\)\\]$")) and .render.kind == ""' "$OUT/big.json" >/dev/null && ok "limits: $(jq -r .render.notice "$OUT/big.json") (before layout)" || bad "limits: big $(jq -c .render.notice "$OUT/big.json")"; }
  { printf 'digraph {\n'; for i in $(seq 1 150); do printf 'n%d;' "$i"; done; printf '}\n'; } > "$OUT/nodes.dot"
  draw nodes "$OUT/nodes.dot" && { jq -e '.render.notice == "[graphics refused: too many nodes: 150 (limit 100)]"' "$OUT/nodes.json" >/dev/null && ok "limits: $(jq -r .render.notice "$OUT/nodes.json")" || bad "limits: nodes $(jq -c .render "$OUT/nodes.json")"; }
  { printf 'digraph {\n'; for i in $(seq 1 210); do printf 'a%d->b%d;' $((i % 20)) $((i % 21)); done; printf '}\n'; } > "$OUT/edges.dot"
  draw edges "$OUT/edges.dot" && { jq -e '.render.notice | test("^\\[graphics refused: too many edges: [0-9]+ \\(limit 200\\)\\]$")' "$OUT/edges.json" >/dev/null && ok "limits: $(jq -r .render.notice "$OUT/edges.json")" || bad "limits: edges $(jq -c .render "$OUT/edges.json")"; }
  draw label "$(dotfile label "digraph { a [label=\"$(printf 'x%.0s' $(seq 1 250))\"] }")" && { jq -e '.render.notice == "[graphics refused: label too long: 250 bytes (limit 200)]"' "$OUT/label.json" >/dev/null && ok "limits: $(jq -r .render.notice "$OUT/label.json")" || bad "limits: label $(jq -c .render "$OUT/label.json")"; }
fi

if sec patho; then
  draw timeout "$HERE/fixtures/pathological/mincross-timeout.dot" && {
    J="$OUT/timeout.json"
    jq -e '.render.kind == "timeout" and .render.detail == "[graphics error: layout took longer than 4 s, stopped]" and .ms < 7500' "$J" >/dev/null \
      && ok "patho: mincross-timeout.dot stopped by the layout timeout after $(jq .ms "$J") ms: $(jq -r .render.detail "$J")" || bad "patho: timeout $(jq -c '{ms, r: .render}' "$J")"
    pid1=$(jq -r .gv_process "$J" | sed -n 's/^pid \([0-9]*\).*/\1/p')
  }
  draw memory "$HERE/fixtures/pathological/minlen-memory.dot" && {
    J="$OUT/memory.json"
    jq -e '.render.kind == "memory" and .render.notice == "[graphics refused: layout used more than 256 MB, stopped]" and .ms < 7500' "$J" >/dev/null \
      && ok "patho: minlen-memory.dot stopped by the memory cap after $(jq .ms "$J") ms ($(jq -r .render.messages "$J"))" || bad "patho: memory $(jq -c '{ms, r: .render}' "$J")"
    pid2=$(jq -r .gv_process "$J" | sed -n 's/^pid \([0-9]*\).*/\1/p')
    [ -n "${pid1:-}" ] && [ -n "$pid2" ] && [ "$pid1" != "$pid2" ] && ok "patho: the :gv process was replaced after each stop (pid $pid1 -> $pid2)" || bad "patho: gv pids ${pid1:-?} ${pid2:-?}"
  }
  draw after "$HERE/fixtures/xdot/notes-flow.dot" && { jq -e '.render.kind == "ok"' "$OUT/after.json" >/dev/null && ok "patho: the next diagram renders in the new :gv process" || bad "patho: after $(jq -c .render "$OUT/after.json")"; }
  pidof_app() { A shell pidof com.basicly | tr -d '\r'; }
  app0=$(pidof_app)
  ask next "which channel code is used for speech" && {
    jq -e '.error == null and ([.lines[] | select(.channel == "speech")] | length) >= 1' "$OUT/next.json" >/dev/null \
      && ok "patho: the app answers the next question: $(jq -r '[.lines[] | select(.channel == "speech") | .text][0]' "$OUT/next.json")" || bad "patho: next question $(jq -c .lines "$OUT/next.json")"
  }
  [ -n "$app0" ] && [ "$app0" = "$(pidof_app)" ] && ok "patho: the app's own process survived (pid $app0)" || bad "patho: app pid changed ($app0 -> $(pidof_app))"
fi

if sec crashers; then
  # minimal inputs that crashed the unpatched Graphviz 16.1.1 (found by the fuzz run; patches/graphviz/*.patch)
  for f in "$HERE"/fixtures/crashers/*.dot; do
    n=$(basename "$f" .dot)
    draw "crash-$n" "$f" && { jq -e '.render.kind == "ok"' "$OUT/crash-$n.json" >/dev/null \
      && ok "crashers: $n renders (kind ok, the :gv process did not die)" || bad "crashers: $n $(jq -c '.render | {kind, notice, detail}' "$OUT/crash-$n.json")"; }
  done
fi

if sec files; then
  raw rawimage "digraph { a [image=\"$FILES/library/wifi.txt\"]; b [shapefile=\"$FILES/library/wifi.txt\", shape=epsf]; a -> b }" && {
    J="$OUT/rawimage.json"
    jq -e '(.messages | test("file loading is disabled")) and (.xdot == null or (.xdot | test("_draw_=\"[^\"]*I [0-9]") | not)) and (.xdot // "" | test("wifi password") | not)' "$J" >/dev/null \
      && ok "files: image/shapefile naming an app file, straight to Graphviz: nothing loaded ($(jq -r .messages "$J" | grep -m1 'file loading' | cut -c1-90))" || bad "files: image $(jq -c '{kind, messages}' "$J")"
  }
  raw rawimg 'digraph { a [label=<<IMG SRC="/sdcard/Android/data/com.basicly/files/library/wifi.txt"/>>] }' && {
    jq -e '(.messages | test("Not built with libexpat"))' "$OUT/rawimg.json" >/dev/null \
      && ok "files: HTML <IMG SRC=...>: no HTML parser in this build, nothing loaded" || bad "files: html img $(jq -c '{kind, messages}' "$OUT/rawimg.json")"
  }
  # a LAN address in a URL (BASICLY_TEST_LAN_IP; default 192.0.2.1, the RFC 5737 documentation address)
  raw rawurl 'digraph { a [URL="http://'"${BASICLY_TEST_LAN_IP:-192.0.2.1}"':9/x", href="file:///etc/passwd"]; a -> b [URL="javascript:x"] }' && {
    jq -e '.kind == "ok" and (.xdot | test("URL=")) and (.xdot | test("_draw_=\"[^\"]*(http|file|javascript)") | not)' "$OUT/rawurl.json" >/dev/null \
      && ok "files: URL/href are copied through as attributes and appear in no draw op" || bad "files: url $(jq -c '{kind, messages}' "$OUT/rawurl.json")"
  }
fi

if sec fuzz; then
  guard
  A shell rm -f "$FILES/last-gvfuzz.json"
  start --ei gv_fuzz 200 --el gv_seed "${GV_SEED:-1}"
  for i in $(seq 1 180); do sleep 5; A shell cat "$FILES/last-gvfuzz.json" > "$OUT/fuzz.json" 2>/dev/null && jq -e .n "$OUT/fuzz.json" >/dev/null 2>&1 && break; done
  jq -e '.n == 200 and .crashed_or_unavailable == 0 and .late == 0 and ([.kinds[]] | add) == 200' "$OUT/fuzz.json" >/dev/null \
    && ok "fuzz: 200 inputs, every one returned (kinds $(jq -c .kinds "$OUT/fuzz.json"), slowest $(jq .slowest_ms "$OUT/fuzz.json") ms, :gv restarts $(jq .gv_restarts "$OUT/fuzz.json"))" \
    || bad "fuzz: $(jq -c '{n, kinds, crashed_or_unavailable, late}' "$OUT/fuzz.json" 2>/dev/null)"
fi

[ "$rc" = 0 ] && echo "DEVICE M4 PASSED" || echo "DEVICE M4 FAILED"
exit $rc
