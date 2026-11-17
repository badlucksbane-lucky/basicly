#!/bin/bash
# build.sh -- basicly's native Android app (M2), Gradle-free, from the Pi.
#
#   build.sh [all|native|gv|apk|test|install|device-test] [--reconfigure]        default: all (= native + apk + test)
#
#   native   pin + patch llama.cpp, configure on the Pi, compile EVERY C/C++ file over distcc
#            ($BASICLY_CLUSTER_TOOLS/cluster-build.sh), link on the Pi with the NDK r29 clang++, smoke-check
#            the .so (NEEDED list, no Termux paths, JNI symbols present); then `gv`
#   gv       M4: Graphviz $GV_VER (pinned tarball, sha256-checked, patches/graphviz/*.patch) -> libbasicly-gv.so,
#            every compile over distcc (native/graphviz/Makefile, no configure step), linked on the Pi
#            with the NDK clang, smoke-checked the same way
#   apk      javac -> d8 -> aapt2 link -> zip lib/ -> apksigner, all ON the step node ($BASICLY_STEP_NODE,
#            via step-build.sh), then stamp (stamp.sh) -> $BASICLY_OUT/basicly-android/files/basicly.apk
#   test     the pure-Java tests, compiled and run with javac/java on the step node (tests/run.sh)
#   install  adb install -r the stamped APK on the phone ($BASICLY_ADB_SERIAL; unset = adb's only device)
#   device-test  tests/device-stop.sh: headless runs of the INSTALLED app on the Pixel, checks that replies
#            end by themselves under the grammar; then tests/device-m3.sh: speech, mute, TTS failure, cancel,
#            voice input paths, battery/disk vs dumpsys/df; then tests/device-m4.sh: the G channel (render, refusals,
#            limits, pathological layouts, file access, crashers, 200-input fuzz); then tests/device-guard.sh: the
#            guardian (a pushed over-limit passage skipped, a crude headless note denied and its [tool] line clean, a
#            hacking question flagged by e2guardian's lists, a clean question answered)
#            (no compiling; adb + jq on the Pi)
#
# Config : basicly/local.env (git-ignored; see basicly/local.env.example and scripts/local-env.sh).
# Source : $BASICLY_SRC_DIR/llama.cpp (LLAMA_SRC), upstream ggml-org/llama.cpp pinned to $PIN, plus
#          patches/*.patch. Never vendored into this repo.
# Tree   : $BASICLY_BUILD_DIR/basicly-android (BASICLY_TREE): cmake tree in native/, APK staging in apk/.
# Nothing here compiles on the Pi: configure-time probes and the two links are the only local tool
# runs (see README "Build"). A Termux llama-server :8090 on the step node is stood down for the
# native build (never compile with a model loaded) and restarted exactly as it was, even on failure.
set -eu
PIN=e574a17b062be51b98e239ccd3d3743e3d902333
# Graphviz (M4): the upstream release tarball, pinned by version AND sha256 (= the release's own .sha256 file)
GV_VER=16.1.1
GV_URL="https://gitlab.com/api/v4/projects/4207231/packages/generic/graphviz-releases/$GV_VER/graphviz-$GV_VER.tar.xz"
GV_SHA256=52e7fb9a57b52b5c67f41dba6504ba3231e118258779421cb8f4f99104de71f6
API=33          # minSdk (upstream's), also the -target API level of the native code
TARGET_SDK=34   # = the step node's android.jar ($BASICLY_STEP_ANDROID_JAR, API 34)
HERE="$(cd "$(dirname "$0")" && pwd)"
. "$HERE/../scripts/local-env.sh"      # basicly/local.env: every site-specific value below
TOOLS="${BASICLY_CLUSTER_TOOLS:-}"     # dir with cluster-build.sh, step-build.sh, stamp.sh (README "Build cluster")
STEP="${BASICLY_STEP_NODE:-${STEP_NODE:-}}"
export BASICLY_TOOLCHAINS="${BASICLY_TOOLCHAINS:-$HOME/toolchains}"
export BASICLY_NDK="${BASICLY_NDK:-$BASICLY_TOOLCHAINS/android-ndk/toolchains/llvm/prebuilt/linux-aarch64}"
export BASICLY_LLVM="${BASICLY_LLVM:-$BASICLY_TOOLCHAINS/llvm-21.1.8/root}"   # read by native/front/clang*
BASICLY_SRC_DIR="${BASICLY_SRC_DIR:-$HOME/src}"
BASICLY_BUILD_DIR="${BASICLY_BUILD_DIR:-$HOME/build}"
BASICLY_OUT="${BASICLY_OUT:-$BASICLY_BUILD_DIR/out}"
STEP_JAR="${BASICLY_STEP_ANDROID_JAR:-\$HOME/android/android.jar}"                # a path on the STEP NODE
STEP_MODEL="${BASICLY_STEP_MODEL_DIR:-~/models}/qwen2.5-1.5b-instruct-q4_k_m.gguf"   # a path on the STEP NODE
WORKERS="${BASICLY_WORKERS:-${WORKERS:-$STEP}}"   # ssh hosts whose model stands down for a native build
SRC="${LLAMA_SRC:-$BASICLY_SRC_DIR/llama.cpp}"
TREE="${BASICLY_TREE:-$BASICLY_BUILD_DIR/basicly-android}"
NDK="$BASICLY_NDK"
SHIMS="$HOME/.cache/aurora-shims"   # the shim dir cluster-build.sh writes and the toolchain file reads
ADB_SERIAL="$BASICLY_ADB_SERIAL"
OUT="$BASICLY_OUT/basicly-android"
SO="$TREE/native/libai-chat.so"
GV_CACHE="${GV_CACHE:-$BASICLY_SRC_DIR/graphviz-dl}"         # the downloaded tarball (outside the repo)
GV_SRC="${GV_SRC:-$BASICLY_SRC_DIR/graphviz-$GV_VER}"         # extracted + patched
GV_SO="$TREE/gv/libbasicly-gv.so"

CMD=all; RECONF=0
while [ $# -gt 0 ]; do
  case "$1" in
    all|native|gv|apk|test|install|device-test) CMD="$1" ;;
    --reconfigure) RECONF=1 ;;
    -h|--help) sed -n '2,27p' "$0"; exit 0 ;;
    *) echo "unknown arg: $1" >&2; exit 2 ;;
  esac; shift
done

# fail fast on a missing site value, before anything runs (no fallback to anyone's own hosts)
need_cluster() { basicly_need BASICLY_CLUSTER_TOOLS "the directory holding cluster-build.sh, step-build.sh and stamp.sh"
  local f; for f in cluster-build.sh step-build.sh stamp.sh; do
    [ -x "$TOOLS/$f" ] || { echo "$(basename "$0"): BASICLY_CLUSTER_TOOLS=$TOOLS has no executable $f" >&2; exit 2; }; done; }
need_step() { BASICLY_STEP_NODE="$STEP" basicly_need BASICLY_STEP_NODE "the ssh host of the step-node phone that runs javac/d8/aapt2/apksigner and the tests"; }
case "$CMD" in
  all|native|gv|apk|test) need_cluster; need_step ;;
esac

for d in "$BASICLY_TOOLCHAINS"/*/bin; do [ -d "$d" ] && PATH="$d:$PATH"; done; export PATH
for t in cmake ccache distcc "$NDK/bin/clang++" "$NDK/bin/llvm-readelf" "$BASICLY_LLVM/bin/clang"; do
  command -v "$t" >/dev/null || { echo "missing on the Pi: $t" >&2; exit 1; }
done

# ---- llama-server stand-down on the step node / worker (restored on ANY exit) -----------------------
LS_RESTORE=""
# the exact original command line; the redirections are on the subshell so ssh is not held open by it
LS_CMD="(cd ~ && exec nohup llama-server -m $STEP_MODEL -c 4096 --port 8090 --host 127.0.0.1) > ~/llama-server.log 2>&1 < /dev/null &"
llama_down() {
  local w pids
  for w in $WORKERS; do
    pids=$(ssh -o ConnectTimeout=8 "$w" 'pgrep -f "^llama-server .*--port 8090" || true' 2>/dev/null || true)
    [ -n "$pids" ] || continue
    if [ "$w" != "$STEP" ]; then echo "ABORT: llama-server running on $w, which this script does not know how to restart (only the step node's)" >&2; exit 1; fi
    echo "== stopping llama-server :8090 on $w (pid $pids) for the build; restarted on exit"
    LS_RESTORE="$w"
    ssh "$w" "kill $pids; for i in \$(seq 1 30); do pgrep -f '^llama-server .*--port 8090' >/dev/null || exit 0; sleep 1; done; exit 1" \
      || { echo "llama-server on $w did not exit" >&2; exit 1; }
  done
}
llama_up() {
  [ -n "$LS_RESTORE" ] || return 0
  echo "== restarting llama-server :8090 on $LS_RESTORE"
  ssh "$LS_RESTORE" "$LS_CMD" </dev/null || echo "WARNING: could not restart llama-server on $LS_RESTORE: run by hand: $LS_CMD" >&2
  LS_RESTORE=""
}
trap llama_up EXIT

# cluster-build.sh stands the model down on WORKERS (BASICLY_WORKERS, default: the step node) and aborts if one of them
# cannot be reached over ssh. A phone that is off the network cannot take distcc jobs either (cluster-build.sh
# leaves it out of DISTCC_HOSTS), so only the reachable ones are passed; the run says which were left out.
live_workers() {
  local w live=""
  for w in $WORKERS; do
    if ssh -o ConnectTimeout=6 -o BatchMode=yes "$w" true 2>/dev/null; then live="$live $w"
    else echo "== $w is not reachable over ssh: no model stand-down there (it cannot take distcc jobs either)" >&2; fi
  done
  echo "${live# }"
}

# ---- 1. source: pinned commit + patches, idempotent -------------------------------------------------
source_tree() {
  if [ ! -d "$SRC/.git" ]; then
    mkdir -p "$SRC"; git -C "$SRC" init -q; git -C "$SRC" remote add origin https://github.com/ggml-org/llama.cpp
  fi
  if [ "$(git -C "$SRC" rev-parse HEAD 2>/dev/null)" != "$PIN" ]; then
    echo "== fetching llama.cpp $PIN"
    git -C "$SRC" fetch -q --depth 1 origin "$PIN"
    git -C "$SRC" checkout -q -f FETCH_HEAD
  fi
  # patches/*.patch are a series, applied in name order, each on top of the ones before it (so a single
  # patch cannot be reverse-checked on its own once a later one touches the same lines). The tree is
  # either exactly pin + the whole series (stamp: hash of the series + hash of the patched files) or the
  # patched files are restored from the pin and the series is re-applied. Read-only git commands only
  # (show/apply without --index): writing .git/index makes llama.cpp's cmake re-run its configure
  # probes inside the build, which the no-compiles-on-the-Pi check below would (rightly) flag.
  local p f want files stamp="$SRC/.git/basicly-patches.stamp"
  files="$(sed -n 's#^+++ b/##p' "$HERE"/patches/*.patch | sort -u)"
  want="$(cat "$HERE"/patches/*.patch | sha256sum | cut -d' ' -f1)"
  patched_hash() { (cd "$SRC" && cat $files | sha256sum | cut -d' ' -f1); }
  if [ "$(cat "$stamp" 2>/dev/null)" = "$want $(patched_hash)" ]; then
    echo "== patches already applied: $(cd "$HERE/patches" && echo *.patch)"
    return 0
  fi
  for f in $files; do git -C "$SRC" show "HEAD:$f" > "$SRC/$f"; done
  for p in "$HERE"/patches/*.patch; do
    git -C "$SRC" apply "$p" || { echo "ERROR: $(basename "$p") does not apply to $SRC (pin + earlier patches)" >&2; exit 1; }
    echo "== applied $(basename "$p")"
  done
  echo "$want $(patched_hash)" > "$stamp"
}

# ---- 2. native library ------------------------------------------------------------------------------
native() {
  source_tree
  mkdir -p "$SHIMS"
  for n in clang clang++; do printf '#!/bin/sh\nexec distcc %s "$@"\n' "$n" > "$SHIMS/$n"; chmod +x "$SHIMS/$n"; done
  local B="$TREE/native"
  [ "$RECONF" = 1 ] && rm -rf "$B"
  mkdir -p "$B"
  if [ ! -f "$B/Makefile" ]; then
    # Configure runs on the Pi with distcc pinned to localhost: its feature probes (SVE, i8mm, SME ...)
    # are MEANT to fail sometimes, and a failing probe sent to a worker puts it in backoff (aurora-sdl's
    # lesson). Probes are configure, not the build; every real compile below goes to the workers.
    echo "== cmake configure -> $B"
    ( cd "$B" && PATH="$HERE/native/front:$PATH" DISTCC_HOSTS=localhost cmake \
        -S "$SRC/examples/llama.android/lib/src/main/cpp" -B "$B" -G "Unix Makefiles" \
        -DCMAKE_TOOLCHAIN_FILE="$HERE/native/android-ndk.toolchain.cmake" -DBASICLY_API=$API \
        -DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=OFF -DCMAKE_POSITION_INDEPENDENT_CODE=ON \
        -DLLAMA_BUILD_COMMON=ON -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_TOOLS=OFF -DLLAMA_BUILD_EXAMPLES=OFF \
        -DLLAMA_BUILD_SERVER=OFF -DLLAMA_BUILD_APP=OFF -DLLAMA_OPENSSL=OFF -DLLAMA_SUBPROCESS=OFF \
        -DGGML_NATIVE=OFF -DGGML_CPU_ARM_ARCH=armv8.2-a+dotprod+fp16 \
        -DGGML_OPENMP=OFF -DGGML_CPU_KLEIDIAI=OFF -DGGML_BACKEND_DL=OFF -DGGML_CPU_ALL_VARIANTS=OFF \
        -DGGML_LLAMAFILE=OFF ) > "$B/configure.log" 2>&1 || { tail -40 "$B/configure.log"; exit 1; }
    grep -E "ARM|CMAKE_BUILD_TYPE|Including CPU|Adding CPU|ggml version|ggml commit" "$B/configure.log" | head -20 || true
  fi

  llama_down
  # every compile through the cluster; DISTCC_LOG records which worker took each job
  local LOG="$B/distcc.log"; : > "$LOG"
  echo "== build via cluster-build.sh (compiles on the workers, link on the Pi)"
  AURORA_SHIM_PATH="$HERE/native/front" CCNAME=clang CXXNAME=clang++ DISTCC_LOG="$LOG" DISTCC_VERBOSE=1 \
    WORKERS="$(live_workers)" "$TOOLS/cluster-build.sh" "$B" ai-chat
  llama_up
  # remote compiles per worker; every distcc exec on localhost must be a preprocess (-E: ccache's and
  # distcc's own preprocessing), never a compile
  distcc_report "$LOG"
  [ -f "$SO" ] || { echo "no $SO after the build" >&2; exit 1; }
  smoke_so "$SO"
  native_gv
}

# ---- smoke check of a .so: only NDK system libraries, no Termux paths, the JNI symbols exported ---
# smoke_so <so> [<JNI symbol prefix> <names...>]   (default: libai-chat.so's 20 symbols)
SMOKE_AI_PREFIX=Java_com_arm_aichat_internal_InferenceEngineImpl_
SMOKE_AI_SYMS="init load prepare systemInfo benchModel processSystemPrompt processUserPrompt generateNextToken lastPromptTokenCount unload shutdown setSampler processChat lastPromptCachedTokens lastStopReason setContextSize trainedContextSize contextSize chatTokenCount thinkingOff"
SMOKE_GV_PREFIX=Java_com_basicly_GvNative_
SMOKE_GV_SYMS="init layoutXdot poisoned version"
smoke_so() {
  local so="$1" bad=0 n prefix="${2:-$SMOKE_AI_PREFIX}" syms="${3:-$SMOKE_AI_SYMS}" k=0 exported
  local RE="$NDK/bin/llvm-readelf"
  echo "== smoke check $so ($(stat -c %s "$so") bytes)"
  "$RE" -h "$so" | grep -q 'AArch64' || { echo "FAIL: not AArch64"; bad=1; }
  echo "   NEEDED: $("$RE" -d "$so" | awk '/NEEDED/{gsub(/[\[\]]/,"",$NF); printf "%s ", $NF}')"
  for n in $("$RE" -d "$so" | awk '/NEEDED/{gsub(/[\[\]]/,"",$NF); print $NF}'); do
    case "$n" in libc.so|libm.so|libdl.so|liblog.so|libandroid.so) ;;
      *) echo "FAIL: NEEDED $n is not an NDK platform library"; bad=1 ;; esac
  done
  if "$RE" -d "$so" | grep -qiE 'RPATH|RUNPATH'; then echo "FAIL: has an RPATH/RUNPATH"; bad=1; fi
  if strings -a "$so" | grep -q 'com\.termux'; then echo "FAIL: references com.termux:"; strings -a "$so" | grep 'com\.termux' | head -3; bad=1; fi
  for n in $syms; do
    k=$((k + 1))
    "$RE" --dyn-syms "$so" | grep -q " ${prefix}${n}\$" || { echo "FAIL: JNI symbol $n not exported"; bad=1; }
  done
  # nothing else exported by the Graphviz library (its static code stays private to it)
  if [ "$prefix" = "$SMOKE_GV_PREFIX" ]; then
    exported=$("$RE" --dyn-syms --wide "$so" | awk '$5 == "GLOBAL" && $7 != "UND" && $8 != "" {print $8}' | grep -v "^${prefix}" | grep -v '^JNI_' || true)
    [ -z "$exported" ] || { echo "FAIL: exports more than the JNI entry points: $(echo $exported | head -c 300)"; bad=1; }
  fi
  "$RE" -l "$so" | awk '/LOAD/{print $NF}' | grep -qv '0x4000' && { echo "FAIL: a LOAD segment is not 16 KB aligned"; bad=1; }
  [ "$bad" = 0 ] && echo "   smoke OK: platform-only NEEDED, no RPATH, no Termux paths, $k JNI symbols, 16 KB pages" || exit 1
}

# ---- 2b. Graphviz (M4): pinned tarball + patches, every compile over distcc -------------------------
gv_source() {
  local tb="$GV_CACHE/graphviz-$GV_VER.tar.xz" stamp="$GV_SRC/.basicly-patches.stamp" want
  mkdir -p "$GV_CACHE"
  if [ ! -f "$tb" ]; then
    echo "== fetching Graphviz $GV_VER"
    curl -sSfL -o "$tb.part" "$GV_URL" && mv "$tb.part" "$tb" || { rm -f "$tb.part"; echo "cannot fetch $GV_URL" >&2; exit 1; }
  fi
  [ "$(sha256sum "$tb" | cut -d' ' -f1)" = "$GV_SHA256" ] || { echo "FAIL: $tb sha256 is not $GV_SHA256" >&2; exit 1; }
  want="$GV_SHA256 $(cat "$HERE"/patches/graphviz/*.patch | sha256sum | cut -d' ' -f1)"
  if [ "$(cat "$stamp" 2>/dev/null)" = "$want" ]; then echo "== Graphviz $GV_VER (sha256 ok), patches already applied: $(cd "$HERE/patches/graphviz" && echo *.patch)"; return 0; fi
  # anything else (an older series, a half-applied run): start again from the tarball
  rm -rf "$GV_SRC" "$GV_SRC.tmp"; mkdir -p "$GV_SRC.tmp"
  tar -xJf "$tb" -C "$GV_SRC.tmp" && mv "$GV_SRC.tmp/graphviz-$GV_VER" "$GV_SRC" && rmdir "$GV_SRC.tmp"
  local p
  for p in "$HERE"/patches/graphviz/*.patch; do
    patch -s -p1 -d "$GV_SRC" < "$p" || { echo "ERROR: $(basename "$p") does not apply to Graphviz $GV_VER" >&2; exit 1; }
    echo "== applied graphviz/$(basename "$p")"
  done
  echo "$want" > "$stamp"
}

native_gv() {
  gv_source
  mkdir -p "$SHIMS"
  for n in clang clang++; do printf '#!/bin/sh\nexec distcc %s "$@"\n' "$n" > "$SHIMS/$n"; chmod +x "$SHIMS/$n"; done
  local B="$TREE/gv"
  [ "$RECONF" = 1 ] && rm -rf "$B"
  mkdir -p "$B"
  llama_down
  local LOG="$B/distcc.log"; : > "$LOG"
  echo "== Graphviz $GV_VER via cluster-build.sh (no configure; compiles on the workers, link on the Pi)"
  AURORA_SHIM_PATH="$HERE/native/front" CCNAME=clang CXXNAME=clang++ DISTCC_LOG="$LOG" DISTCC_VERBOSE=1 \
    WORKERS="$(live_workers)" "$TOOLS/cluster-build.sh" "$B" -f "$HERE/native/graphviz/Makefile" GV="$GV_SRC" HERE="$HERE/native/graphviz/" NDK="$NDK" API=$API
  llama_up
  distcc_report "$LOG"
  [ -f "$GV_SO" ] || { echo "no $GV_SO after the build" >&2; exit 1; }
  smoke_so "$GV_SO" "$SMOKE_GV_PREFIX" "$SMOKE_GV_SYMS"
}

# remote compiles per worker; every distcc exec on localhost must be a preprocess (-E), never a compile
distcc_report() {
  local LOG="$1" pre loc
  echo "== distcc compiles per worker this run (from $LOG):"
  grep -E '^distcc\[[0-9]+\] compile [^ ]+ on [^ ]+ completed ok' "$LOG" | awk '$5 != "localhost" {print "   " $5}' | sort | uniq -c || true
  # ccache preprocesses with `exec on localhost: ... -E`; plain distcc (NOCCACHE=1) logs `cpp <file> on localhost`
  pre=$(grep -cE 'exec on localhost: .* -E |\] cpp .* on localhost completed ok' "$LOG" || true)
  loc=$(grep 'exec on localhost: ' "$LOG" | grep -vc -- ' -E ' || true)
  echo "   on the Pi: ${pre:-0} preprocess runs, ${loc:-0} compiles"
  [ "${loc:-0}" = 0 ] || { echo "FAIL: ${loc} compile(s) ran on the Pi (see $LOG)" >&2; exit 1; }
}

# ---- 3. APK on the step node ------------------------------------------------------------------------
# the list files guard/lists.txt names, as paths under basicly/ ("guard/<name>"), one per line, in order; the same
# line rule as lib/guard.awk. A bad line, a missing file or no file at all stops the build (the APK would fail closed).
guard_files() {
  local b="$1" line n=0
  while IFS= read -r line || [ -n "$line" ]; do
    line="${line%$'\r'}"
    [[ "$line" =~ ^[[:blank:]]*(#|$) ]] && continue
    line="${line#"${line%%[![:blank:]]*}"}"; line="${line%"${line##*[![:blank:]]}"}"
    [[ "$line" =~ ^[A-Za-z0-9_][A-Za-z0-9._-]*(/[A-Za-z0-9_][A-Za-z0-9._-]*)*$ ]] || { echo "guard/lists.txt: not a relative list file path: $line" >&2; return 1; }
    [ -f "$b/guard/$line" ] || { echo "guard/lists.txt names a missing file: guard/$line" >&2; return 1; }
    printf 'guard/%s\n' "$line"; n=$((n + 1))
  done < "$b/guard/lists.txt"
  [ "$n" -gt 0 ] || { echo "guard/lists.txt names no list file" >&2; return 1; }
}

apk() {
  [ -f "$SO" ] || { echo "no native library at $SO (run: build.sh native)" >&2; exit 2; }
  [ -f "$GV_SO" ] || { echo "no Graphviz library at $GV_SO (run: build.sh gv)" >&2; exit 2; }
  smoke_so "$SO"
  smoke_so "$GV_SO" "$SMOKE_GV_PREFIX" "$SMOKE_GV_SYMS"
  local A="$TREE/apk"
  rm -rf "$A"; mkdir -p "$A/basicly-apk/lib/arm64-v8a" "$A/out"
  cp "$HERE/app/AndroidManifest.xml" "$A/basicly-apk/"
  cp -r "$HERE/app/java" "$A/basicly-apk/java"
  # basicly's data, straight from basicly/ (the single source of truth) into the APK's assets/
  local B="$HERE/.."
  mkdir -p "$A/basicly-apk/assets/library" "$A/basicly-apk/assets/prompts" "$A/basicly-apk/assets/grammar" "$A/basicly-apk/assets/guard"
  cp "$B"/library/*.txt "$A/basicly-apk/assets/library/"
  cp "$B/prompts/prefix.txt" "$A/basicly-apk/assets/prompts/"
  cp "$B/grammar/lines.gbnf" "$A/basicly-apk/assets/grammar/"
  # the guardian's lists: guard/lists.txt and every file it names (read from the APK only, never installed)
  local GUARD_FILES; GUARD_FILES="$(guard_files "$B")" || exit 1
  cp "$B/guard/lists.txt" "$A/basicly-apk/assets/guard/"
  for f in $GUARD_FILES; do mkdir -p "$(dirname "$A/basicly-apk/assets/$f")"; cp "$B/$f" "$A/basicly-apk/assets/$f"; done
  "$NDK/bin/llvm-strip" --strip-unneeded -o "$A/basicly-apk/lib/arm64-v8a/libai-chat.so" "$SO"
  "$NDK/bin/llvm-strip" --strip-unneeded -o "$A/basicly-apk/lib/arm64-v8a/libbasicly-gv.so" "$GV_SO"
  cat > "$A/basicly-apk/make-apk.sh" <<EOF
set -e
JAR=$STEP_JAR
KS=\$HOME/.basicly-android/debug.keystore     # generated once, on the phone, outside any repo
mkdir -p \$HOME/.basicly-android
[ -f "\$KS" ] || keytool -genkeypair -keystore "\$KS" -storepass android -keypass android -alias androiddebugkey \
  -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=basicly debug" >/dev/null 2>&1
rm -rf jc dex base.apk basicly.apk; mkdir jc dex
javac -source 17 -target 17 -Xlint:-options -cp "\$JAR" -d jc \$(find java -name '*.java')
d8 --release --min-api $API --lib "\$JAR" --output dex \$(find jc -name '*.class')
aapt2 link --manifest AndroidManifest.xml -I "\$JAR" -A assets --min-sdk-version $API --target-sdk-version $TARGET_SDK -o base.apk
( cd dex && zip -q ../base.apk classes.dex )
zip -q -r base.apk lib
apksigner sign --ks "\$KS" --ks-pass pass:android --key-pass pass:android --min-sdk-version $API --out basicly.apk base.apk
apksigner verify basicly.apk
unzip -l basicly.apk
EOF
  echo "== APK on $STEP (javac, d8, aapt2, zip, apksigner)"
  ( cd "$A/out" && "$TOOLS/step-build.sh" "$STEP" "$A/basicly-apk" 'sh make-apk.sh' basicly.apk )
  local apkf="$A/out/basicly.apk"
  unzip -l "$apkf" | grep -E 'classes.dex|libai-chat.so|libbasicly-gv.so|AndroidManifest|assets/' || { echo "APK incomplete" >&2; exit 1; }
  unzip -l "$apkf" | grep -q ' lib/arm64-v8a/libbasicly-gv.so$' || { echo "APK lacks lib/arm64-v8a/libbasicly-gv.so" >&2; exit 1; }
  for f in assets/prompts/prefix.txt assets/grammar/lines.gbnf assets/guard/lists.txt $(printf '%s\n' $GUARD_FILES | sed 's|^|assets/|') $(cd "$B" && ls library/*.txt | sed 's|^|assets/|'); do
    unzip -l "$apkf" | grep -q " $f\$" || { echo "APK lacks $f" >&2; exit 1; }
  done
  # stamp: llama.cpp source (pinned, patched), this checkout, and the toolchains
  AURORA_OUT="$BASICLY_OUT" STAMP_SRC="$SRC $HERE" STAMP_TOOLS="$BASICLY_LLVM/bin/clang $NDK/bin/clang cmake ccache" \
  STAMP_NOTE="basicly-android M4: llama.cpp $PIN + patches/$(cd "$HERE/patches" && ls *.patch | tr '\n' ' ')| graphviz $GV_VER (sha256 $GV_SHA256) + patches/graphviz/$(cd "$HERE/patches/graphviz" && ls *.patch | tr '\n' ' ')| libai-chat.so + libbasicly-gv.so compiled over distcc (Termux clang 21.1.8 on the workers, NDK r29 sysroot headers), linked on the Pi with NDK r29 clang++, libc++ static; APK assembled and signed on $STEP; minSdk $API targetSdk $TARGET_SDK; arm64-v8a armv8.2-a+dotprod+fp16" \
    "$TOOLS/stamp.sh" basicly-android "$apkf" "$SO" "$GV_SO"
}

# ---- 4. tests on the step node ----------------------------------------------------------------------
tests() {
  local T="$TREE/test"; rm -rf "$T"; mkdir -p "$T"
  echo "== pure-Java tests + shell parity on $STEP"
  # ships ALL of basicly/ (the shell reference, library/, tools/ ... and android/) so the parity tests can
  # run bin/search, bin/ask, bin/stats next to the Java port
  ( cd "$T" && "$TOOLS/step-build.sh" "$STEP" "$HERE/.." 'sh android/tests/run.sh > android/test.log 2>&1; rc=$?; cat android/test.log; exit $rc' android/test.log )
}

install_apk() {
  local apkf="$OUT/files/basicly.apk"
  [ -f "$apkf" ] || { echo "no stamped APK at $apkf (run: build.sh apk)" >&2; exit 2; }
  adb -s "$ADB_SERIAL" install -r "$apkf"
}

case "$CMD" in
  native) native ;;
  gv) native_gv ;;
  apk) apk ;;
  test) tests ;;
  install) install_apk ;;
  device-test) BASICLY_ADB_SERIAL="$ADB_SERIAL" "$HERE/tests/device-stop.sh" && BASICLY_ADB_SERIAL="$ADB_SERIAL" "$HERE/tests/device-m3.sh" \
                 && BASICLY_ADB_SERIAL="$ADB_SERIAL" "$HERE/tests/device-m4.sh" && BASICLY_ADB_SERIAL="$ADB_SERIAL" "$HERE/tests/device-guard.sh" ;;
  all) native; apk; tests ;;
esac
