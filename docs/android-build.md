# Building the Android app

The app (package `com.basicly`) runs llama.cpp **in-process** through upstream's own JNI layer,
`examples/llama.android/lib/src/main/cpp/ai_chat.cpp` + `logging.h`. That layer is unchanged except for the
patches in `android/patches/`. The app generates text from a GGUF stored in its own storage. There is no
Termux at run time and no Gradle, Kotlin, AndroidX or AARs: the app is plain Java against `android.jar`,
assembled by hand.

All paths below are relative to `android/` unless they start with `basicly/`, which means the repository
root.

```
build.sh                 # native (over the cluster) + APK (on the step node) + tests (on the step node)
build.sh install         # adb install -r the stamped APK on the phone
push-model.sh            # stream the Qwen GGUF into the app's dir (ssh <step node> -> conductor -> adb)
adb -s <serial> shell am start -n com.basicly/.HeadlessActivity --es prompt "'which channel code is used for speech'"
```

The machine that runs `build.sh` is called the **conductor** below. On the author's setup it is a
Raspberry Pi, and `build.sh`'s own messages call it "the Pi" (`missing on the Pi: <tool>`,
`on the Pi: N preprocess runs, 0 compiles`, `FAIL: N compile(s) ran on the Pi`). The conductor only preprocesses and links;
compiles run on the workers.

## Layout

| Path | What |
|---|---|
| `build.sh` | One command, rerunnable from the conductor: `all` (default), `native` (llama.cpp, then Graphviz), `gv` (Graphviz only), `apk`, `test`, `install`, `device-test`; plus `--reconfigure` |
| `push-model.sh` | Puts the model in `/sdcard/Android/data/com.basicly/files/models/` |
| `native/android-ndk.toolchain.cmake` | The target: distcc shim + ccache, `-target aarch64-linux-android33 --sysroot=<NDK r29 sysroot>`, linked with the NDK's clang++, libc++ static |
| `native/front/clang`, `clang++` | The conductor-side preprocessor that distcc runs: official LLVM 21.1.8 with NO Termux header injection (see "Build") |
| `native/graphviz/{Makefile,config.h,basicly_gv.c}` | M4: libbasicly-gv.so. A hand-written Makefile with Graphviz's own source lists (no configure step), a hand-written config.h (each option left off says why), and the JNI glue (`layoutXdot`, agerr/stdio capture, no `exit()`) |
| `patches/ai_chat-prompt-token-count.patch` | M1's change to upstream: prompt token count |
| `patches/ai_chat-sampler-grammar-and-chat.patch` | M2: `setSampler` (GBNF + temperature), `processChat` (whole conversation through the chat template, KV prefix reuse), `lastPromptCachedTokens` |
| `patches/ai_chat-stop-reason.patch` | `lastStopReason` (EOG / max tokens / stopped by the caller). Replaces M2's `ai_chat-sampler-line-end-eog.patch`, removed in the prompt-tuning round (see [architecture.md](architecture.md#ending-a-reply-under-the-grammar)) |
| `patches/ai_chat-tunable-context.patch` | `setContextSize` (before `prepare`), `trainedContextSize`, `contextSize`, `chatTokenCount` (the prompt's token count without decoding, for the history budget); `unload` nulls its pointers |
| `patches/ai_chat-unthinking-prompt.patch` | Model-trial round: Qwen3-style thinking templates run in non-thinking mode (empty think block after the generation prompt), `thinkingOff` |
| `patches/graphviz/*.patch` | M4: the Graphviz source changes (no exit(); 3 crash fixes found by the fuzz run); see [graphviz.md](graphviz.md#patches) |
| `app/AndroidManifest.xml` | The exported launcher Activity, the DUMP-guarded `HeadlessActivity` and the isolated `:gv` service; `RECORD_AUDIO` (runtime, for the mic); `<queries>` for the TTS and speech-recognition services |
| `app/java/com/arm/aichat/internal/InferenceEngineImpl.java` | The JNI declarations, with the same class name as upstream's Kotlin so the native symbols bind unchanged |
| `app/java/com/basicly/Engine.java` | The in-process engine: one single-thread executor owns every native call |
| `app/java/com/basicly/MainActivity.java` | The UI (plain `android.widget`, built in code, channels styled by span) and headless intent handling |
| `app/java/com/basicly/HeadlessActivity.java` | The adb entry point for headless runs. It is guarded by `android.permission.DUMP` (the shell has it, apps don't) and forwards its extras to MainActivity from the app's own uid (see [security.md](security.md#who-may-drive-the-extras)) |
| `app/java/com/basicly/{Basicly,Search,Prompt,Tools,Graphics,AskLog,LogStats,Json,Text,Model,DataInstaller}.java` | **The pure-Java core** (java.* only; see [architecture.md](architecture.md#android-app-the-pure-java-core)) |
| `app/java/com/basicly/ToolGrammar.java` | The per-question grammars (narrowing, tool first, after-result, diagram first) |
| `app/java/com/basicly/Conversation.java` | The short running conversation (pure Java) |
| `app/java/com/basicly/{RunReport,Headless,ModelLocator}.java` | Pure-Java logic (last-run.json, intent extras -> settings, model choice), unit-tested |
| `app/java/com/basicly/ModelChoice.java` | Model-trial round, pure Java: the `model` extra (name validation, the persisted choice, unload -> conversation reset -> load) |
| `app/java/com/basicly/{Speaker,Voice,DeviceInfo}.java` | M3, Android side: TextToSpeech, SpeechRecognizer, the sticky battery intent + StatFs |
| `app/java/com/basicly/{Confirmation,VoiceText}.java` | M3, pure Java: the confirm dialog's wait (timeout, cancel), voice messages + test hook |
| `app/java/com/basicly/{Graphviz,Xdot}.java` | M4, pure Java: the G-channel sink (stricter check, limits, notices, the fuzz generator) and the xdot parser + 320x240 fit |
| `app/java/com/basicly/{GvService,GvClient,GvNative,CanvasRaster}.java` | M4, Android: the isolated `:gv` process (watchdog), its binder client (timeouts, rebinding), the JNI declarations, the Canvas -> PNG painter |
| `tests/run.sh` | Unit tests + shell-parity tests + basicly's own shell suite, run on the step node |
| `app/java/com/basicly/Guard.java` | The guardian, pure Java: lib/guard.awk's rule over the APK's `guard/lists.txt` and the files it names (docs/architecture.md "Guardian") |
| `tests/java/.../{PureLogicTest,CoreTest,TuningTest,GatingTest,M3Test,M4Test,GuardTest,ModelTrialTest,MockModel,ParityCli,Gbnf}.java` | `main()`-based tests (see "Tests") |
| `tests/fixtures/guard/` | The guardian parity corpus (`corpus.txt`, 665 cases, several-file cases included), its lists (`lists/`) and bin/guard's output for it (`expected.txt`, made by `tests/guard-fixture.sh`) |
| `tests/guard-fixture.sh` | Runs bin/guard over the corpus (regenerates `expected.txt` on the Pi; `run.sh` reruns it on the step node and compares) |
| `tests/device-guard.sh` | The guardian on the device (part of `build.sh device-test`): a pushed over-limit passage skipped, a crude headless note denied with made-up guardian extras, a clean question answered |
| `tests/parity-questions.txt` | 96 questions for the search parity test (20 added in M3 for the device-state rule) |
| `tests/device-stop.sh` | On-device regression test (`build.sh device-test`): headless runs of the installed app; replies must end by themselves |
| `tests/device-m3.sh` | M3 on the device (part of `build.sh device-test`): battery/disk vs dumpsys/df, TTS, mute, TTS failure, cancel, voice |
| `tests/device-m4.sh` | M4 on the device (part of `build.sh device-test`): render, refusals, limits, pathological layouts, file access, crashers, 200-input fuzz |
| `tests/device-dialog.sh` | The confirm dialog on the device: types a question, answers the dialog with Allow / Deny / back via `uiautomator dump` + `input tap` |
| `tests/fixtures/{xdot,pathological,crashers}/` | M4: xdot output of the real library (from the Pixel) for the JVM parser tests; the timeout and memory-cap inputs; the inputs that crashed unpatched Graphviz |
| `basicly/tests/eval/` | The eval set + runner (`run.sh`, on the conductor over adb) + scorer (`score.sh`); see [evaluation.md](evaluation.md) |

The following live outside the repo and are never committed:

- the llama.cpp source, `$BASICLY_SRC_DIR/llama.cpp` (pinned; see below);
- the Graphviz tarball cache, `$BASICLY_SRC_DIR/graphviz-dl/`, and its patched tree,
  `$BASICLY_SRC_DIR/graphviz-16.1.1/`;
- the build tree, `$BASICLY_BUILD_DIR/basicly-android/` (`native/`, `gv/`, `apk/`, `test/`);
- the stamped output, `$BASICLY_OUT/basicly-android/{STAMP,files/}`;
- the debug keystore, `~/.basicly-android/debug.keystore`. It is kept **on the step node** and generated
  there on the first APK build.

## Local config (`basicly/local.env`)

No site-specific value is committed. Every one is an environment variable, which can be loaded from
**`basicly/local.env`**: one git-ignored file for the whole tree, next to `bin/`.

- Start from the committed `basicly/local.env.example`, which lists every variable with a neutral
  placeholder.
- `scripts/local-env.sh` loads the file for `build.sh`, `push-model.sh`, `tests/device-*.sh` and
  `basicly/tests/eval/run.sh`.
- A variable already set in the environment wins over the file. `BASICLY_LOCAL_ENV=<file>` reads a
  different file.
- The shell assistant itself (`bin/*`) doesn't read it.

| Variable | What | Without it |
|---|---|---|
| `BASICLY_ADB_SERIAL` (or the older `ADB_SERIAL`) | The phone's adb serial, or `<ip>:5555` over Wi-Fi adb | adb's only attached device |
| `BASICLY_CLUSTER_TOOLS` | The directory holding `cluster-build.sh`, `step-build.sh` and `stamp.sh` (see "Build cluster") | `build.sh native/gv/apk/test/all` stop with a message naming it |
| `BASICLY_STEP_NODE` | ssh host of the step-node phone (APK assembly, tests; `push-model.sh`'s model source) | the same: stop, naming it |
| `BASICLY_WORKERS` | ssh hosts whose resident llama-server stands down during a native build | the step node |
| `BASICLY_STEP_ANDROID_JAR` | `android.jar` (API 34) on the step node | `$HOME/android/android.jar` (on the node) |
| `BASICLY_STEP_MODEL_DIR` | The GGUF directory on the step node | `~/models` (on the node) |
| `BASICLY_TOOLCHAINS` | Toolchain root on the conductor; every `*/bin` goes on `PATH` | `$HOME/toolchains` |
| `BASICLY_NDK` | NDK r29's `toolchains/llvm/prebuilt/linux-aarch64` | `$BASICLY_TOOLCHAINS/android-ndk/...` |
| `BASICLY_LLVM` | The official LLVM 21.1.8 root (`native/front/clang*`) | `$BASICLY_TOOLCHAINS/llvm-21.1.8/root` |
| `BASICLY_SRC_DIR` | llama.cpp checkout, Graphviz tarball cache and tree (`LLAMA_SRC`, `GV_CACHE` and `GV_SRC` override each) | `$HOME/src` |
| `BASICLY_BUILD_DIR` | Build tree parent (`BASICLY_TREE` overrides the tree itself) | `$HOME/build` |
| `BASICLY_OUT` | Stamped output parent (passed to `stamp.sh` as `AURORA_OUT`) | `$BASICLY_BUILD_DIR/out` |
| `BASICLY_TEST_LAN_IP` | The LAN address in `tests/device-m4.sh`'s URL fixture (never fetched) | `192.0.2.1` (RFC 5737) |
| `CHECK_PUBLIC_TOKENS` | Personal values the publish check must never find (see [security.md](security.md#publishing-the-leak-check)) | the personal-value checks are off |

`push-model.sh` also reads `MODEL_HOST` (default: `BASICLY_STEP_NODE`) and `MODEL_NAME` (default
`qwen2.5-1.5b-instruct-q4_k_m.gguf`). No script falls back to the maintainer's own serial, addresses or
host names. `scripts/check-public.sh` checks that none of them is in the tree.

## Build cluster (not included)

The Android build expects a **distcc cluster and a step node**, like the ones that the author's private
`aurora-os` tooling provides. That tooling isn't part of this repository. `build.sh` calls three scripts
from `$BASICLY_CLUSTER_TOOLS`. To build elsewhere, supply equivalents with the same interface:

- **`cluster-build.sh <build-dir> [make-args...]`** runs `make` in `<build-dir>` on the conductor. Every
  compile is sent over distcc to the worker phones; links stay local. It must honour these variables:
  - `CCNAME`/`CXXNAME`: bare compiler names that the workers run, here `clang`/`clang++`.
  - `AURORA_SHIM_PATH`: a directory put first on `PATH`, here `native/front/`.
  - `DISTCC_LOG`/`DISTCC_VERBOSE`: passed through to distcc. `build.sh` counts the per-worker compiles in
    that log, and fails if any compile ran on the conductor.
  - `WORKERS`: ssh hosts whose resident model must be stood down for the build and restored after it.

  It writes the `exec distcc <name>` shims to `~/.cache/aurora-shims/` (the toolchain file's compilers)
  and puts ccache in front of them.
- **`step-build.sh <host> <src-dir> '<remote cmd>' <artifact>...`** ships `<src-dir>` to the step node
  `<host>` (tar over ssh) and runs `<remote cmd>` there in the unpacked copy, with the node's toolchains on
  `PATH`. It then copies each `<artifact>` (relative to `<src-dir>`) back into the current directory. It
  exits non-zero when the command fails or an artifact is missing. The step node needs:
  - Termux `javac`/`java` (17), `d8`, `aapt2`, `apksigner`, `keytool`, `zip`, `unzip`, `bash`, `jq` and
    `awk`;
  - `android.jar` at `BASICLY_STEP_ANDROID_JAR`.
- **`stamp.sh <recipe> <artifact>...`** (env `STAMP_SRC`, `STAMP_TOOLS`, `STAMP_NOTE`, `AURORA_OUT`)
  records what produced the artifacts in `$AURORA_OUT/<recipe>/STAMP`: the git HEAD and dirty state of
  each `STAMP_SRC`, the `--version` of each `STAMP_TOOLS`, and sizes and hashes. It copies the artifacts
  to `$AURORA_OUT/<recipe>/files/`. `build.sh install` installs
  `$BASICLY_OUT/basicly-android/files/basicly.apk`.

Requirements on each side:

- **Workers:** Termux `clang`/`clang++` 21.1.8, whitelisted in their `distccd`.
- **Conductor:** `cmake`, `ccache`, `distcc`, NDK r29 and the official LLVM 21.1.8 (used for
  preprocessing only).

## Build

`build.sh` with no arguments runs these steps in order.

### 1. Source

`$BASICLY_SRC_DIR/llama.cpp` is fetched shallow at upstream `ggml-org/llama.cpp` commit
`e574a17b062be51b98e239ccd3d3743e3d902333` (master, 2026-11-15). Every `patches/*.patch` is then applied
in name order as a series, each on top of the ones before it.

The step is idempotent. A stamp, `.git/basicly-patches.stamp` (the hash of the series plus the hash of the
patched files), says the tree is exactly pin + series. If it isn't, the patched files are restored from the
pin with `git show` and the series is re-applied. The restore never touches `.git/index`, which llama.cpp's
CMake watches.

### 2. Native library

The native library is configured straight from upstream's own
`examples/llama.android/lib/src/main/cpp/CMakeLists.txt` (not a copy). `cluster-build.sh` sends every C/C++
compile over distcc.

- **distcc preprocesses on the conductor** with `native/front/clang` against the **NDK r29 sysroot**
  headers (`--sysroot` in the toolchain file). `native/front/clang` is the official LLVM 21.1.8, the same
  release as the workers' Termux clang.
  - The usual conductor `clang` wrapper (`$BASICLY_TOOLCHAINS/llvm-21.1.8/bin/clang`) is deliberately
    bypassed. It injects the Termux header copy, which is right for Termux binaries and wrong for an APK.
  - `build.sh` passes the front's directory as `AURORA_SHIM_PATH`, so it wins on `PATH`.
- **The workers compile** with their Termux `clang`/`clang++` 21.1.8 (`-target` with a single dash, as
  distcc needs).
- **Configure runs on the conductor** with `DISTCC_HOSTS=localhost`. Its ARM feature probes (SVE, i8mm,
  SME) are meant to fail on this baseline, and a failing probe sent to a worker puts that worker into
  distcc backoff (a lesson from an earlier SDL build). These probes are the only compiles on the
  conductor.
- **The link runs on the conductor** with the NDK's own `clang++` (r29 `linux-aarch64` prebuilt). It
  brings the NDK crt objects, compiler-rt builtins, libunwind and `libc++_static`.
- **The result is one `libai-chat.so`**, with libllama, libggml* and llama-common all static inside it.
  Its `NEEDED` is only `libandroid.so liblog.so libm.so libdl.so libc.so`.
- **Smoke check.** Every build checks:
  - the NEEDED whitelist;
  - no RPATH/RUNPATH;
  - no `com.termux` string;
  - the JNI symbols are exported (20 now; there were 11 at M1);
  - LOAD segments are 16 KB-aligned.

  It also prints the distcc job count per worker from
  `$BASICLY_BUILD_DIR/basicly-android/native/distcc.log` (`DISTCC_VERBOSE=1`).
- **The model stands down for the compile.** The Termux `llama-server` on the step node's port 8090 is
  stopped, because the step node is a worker and nothing should compile with a model loaded. It is
  restarted on exit with exactly its original command line, even when the build fails. The model path is
  `<BASICLY_STEP_MODEL_DIR>/qwen2.5-1.5b-instruct-q4_k_m.gguf`.

### 2b. Graphviz

`build.sh gv` builds Graphviz, and `native` runs it too; see [graphviz.md](graphviz.md#the-graphviz-build).
It uses the same distcc path: the conductor preprocesses with `native/front/clang`, the step node and the
other live workers compile, and the NDK clang links on the conductor. There is no configure step at all,
so not one compile runs on the conductor, and the same distcc-log check fails the build if one did.

The smoke check requires:

- NEEDED `libm.so libdl.so libc.so`;
- no RPATH/RUNPATH and no `com.termux`;
- the 4 JNI symbols exported, and **nothing else** exported;
- 16 KB LOAD alignment.

### 3. APK on the step node

The APK is built with `step-build.sh` in this order:

1. `javac` (source/target 17, against `$BASICLY_STEP_ANDROID_JAR`, API 34).
2. `d8 --min-api 33`.
3. `aapt2 link` (minSdk 33, targetSdk 34, no resources).
4. `zip` of `classes.dex`, `lib/arm64-v8a/libai-chat.so` and `lib/arm64-v8a/libbasicly-gv.so` (both
   stripped).
5. `apksigner` (v2/v3, debug key), then `apksigner verify`.

`stamp.sh` then stamps the result into `$BASICLY_OUT/basicly-android/`, with the APK and both unstripped
`.so`s.

The APK's `assets/` are copied at build time straight from `basicly/library/*.txt`,
`basicly/prompts/prefix.txt` and `basicly/grammar/lines.gbnf`. These files are the single source of truth;
nothing is copied into `android/` by hand. `build.sh apk` fails if any of them is missing from the APK.

### 4. Tests on the step node

See "Tests" below.

## Install and push the model

Every device script takes the adb serial from `BASICLY_ADB_SERIAL` (or the older `ADB_SERIAL`), usually set
in `basicly/local.env`. If it's unset, adb's only attached device is used. The device scripts are
`build.sh install|device-test`, `push-model.sh`, `tests/device-*.sh` and `basicly/tests/eval/run.sh`.

Over Wi-Fi adb, run `adb connect <phone ip>:5555`, then `BASICLY_ADB_SERIAL=<phone ip>:5555 build.sh install`.

```
build.sh install                       # = adb -s <serial> install -r $BASICLY_OUT/basicly-android/files/basicly.apk
push-model.sh                          # from the step node's ~/models/qwen2.5-1.5b-instruct-q4_k_m.gguf
push-model.sh /some/file/on/the/conductor.gguf
```

`push-model.sh` works like this:

1. It launches the app once, so the app itself creates `/sdcard/Android/data/com.basicly/files/`.
2. It streams the file over `ssh <step node> cat | adb shell cat >`. Nothing is stored on the conductor.
3. It writes `<name>.part`, which the app ignores.
4. It checks the size and sha256 against the source, then renames the file.

Re-running it when the model is already there with the right size does nothing; `FORCE=1` pushes again.
The app picks `qwen2.5-1.5b-instruct-q4_k_m.gguf` if it is present, and otherwise the alphabetically first
`*.gguf` in `models/`. For running the app, see [android-app.md](android-app.md).

## Tests

```
build.sh test       # ships ALL of basicly/ to the step node (step-build.sh) and runs `sh android/tests/run.sh` there
```

1. **Pure-core build.** The pure-Java core is compiled **without** `android.jar`, and grep-checked for
   `import android`.
2. **Unit tests.**
   - `PureLogicTest`: RunReport JSON, escaping and locale; Headless; ModelLocator.
   - `CoreTest` (~230 checks):
     - every check of `basicly/tests/run.sh`, run with `MockModel` (= `tests/mock-model`'s replies);
     - the routing rules: a partial last line, empty lines, bad-line counting, G buffering and flush
       points, forbidden attributes, X stopping generation, max rounds, the multi-turn messages fed back,
       and model failure;
     - decline with a model that fails if called, and open mode;
     - grammar and max-tokens settings reaching the model through `ask()`;
     - `note_add` refused, allowed and denied through `ask()`, then found by search;
     - tool-call validation edge cases and `now`'s format;
     - the tool registry against the shell tool headers;
     - the log format, line for line, and LogStats (including C's half-even rounding);
     - the data installer's never-overwrite rule, and last-run.json.
   - `TuningTest`: the prompt-tuning round's grammar and prompt changes.
   - `GatingTest`: the tool-gating rule, as units and through `Basicly.ask`.
   - `M3Test` (~252 checks):
     - battery/disk_usage with a fake device, through `Tools.call` and `Basicly.ask`: the formats, the
       BatteryManager code mapping, sizes, and the path allow-list including `..`, `//`, prefix tricks and
       numbers. A device failure gives an error line.
     - the after-result grammar, on the options that round 2 of a real `Basicly.ask` got: one S line is
       accepted; a second S, a T, a G or an X line is rejected; `static_grammar` leaves it alone.
     - the device-state rule: as units, through `Basicly.ask`, and with the forced grammar.
     - cancel: in `Model.stream`; mid-reply within one token; at the X line; during the tool; before the
       first round. Also the next question afterwards (same prompt, no leftover), STAT `cancelled=1`, and
       that a cancelled run isn't kept in the conversation.
     - `Confirmation`: allow, deny, first answer wins, timeout, cancel while waiting, no screen, and a
       throwing dialog; also through `Basicly.ask` with note_add.
     - `VoiceText`, and the new `last-run.json` fields (read back with jq).
   - `GuardTest` (~130 checks): the guardian. Parity with `bin/guard` over the 665-case corpus (score, over flag
     and matched entries, errors, off, at the limit and limit+1); the APK's list and its failure modes; no
     guardian extra or setting; passage search and tool gating rule 2; note_add on every confirmation path;
     withheld S/T lines and the cumulative stop through `Basicly.ask`; the GUARD records and `STAT guard=`;
     flagged turns kept out of `Conversation`; LogStats' flagged count.
   - `M4Test` (~290 checks):
     - the xdot parser on the real library's output (`tests/fixtures/xdot/`, rendered on the Pixel):
       labels, ops, UTF-8 byte counts, gradients, and URL/href passed through but not drawn;
     - 27 malformed inputs (each gives a `ParseException` and nothing else) and 3000 random mutations of
       real output (no other exception);
     - the 320x240 fit;
     - the stricter attribute check: quoted, split, `+`-joined and continued attribute names, `<IMG>`,
       `_draw_`;
     - the sink with a fake layout and raster: every outcome kind maps to its notice and detail; the byte
       limit is counted in UTF-8 bytes and checked before layout; a layout that throws or returns null; a
       raster or disk failure; bad xdot;
     - the whole G path through `Basicly.ask`: G lines become one DOT text, `Graphics.check` still runs
       first, then the stricter check, gfx_bad and the log, and two diagrams in one reply;
     - diagram first: the question test; the grammar's accepted and rejected replies via `Gbnf` (which
       gained `{m,n}`); the flags through `ask`; tool first winning;
     - the fuzz generator: deterministic, 200+ distinct inputs, each a clean Result through the sink;
     - the headless extras, and `Headless.extrasAllowed`: shell, another user's shell, own uid, another
       app, -1, root/system;
     - DOT comments: `Graphics.stripComments` against scan.l's rules; both checks refusing `image/**/=` and
       the cross-line and join forms, also through `Basicly.ask`; no false positives on comment-looking
       text inside strings;
     - the report's `graphics` field.
   - `ModelTrialTest` (plain JVM): model names, the setting, the unload -> reset -> load order, failed
     loads, restarts and fallback, all through the same `select` / `ensureChosen` calls that Engine makes;
     also `Model.ThinkStrip`.
3. **Parity with the shell**, on the step node, over the same files:
   - `bin/search`, `bin/search -t` and `bin/search -f` against Java. `-f` lists the tools that tool first
     forces, compared with the fixture library's passages. This runs 76 questions x 4 settings; 96
     questions are in `tests/parity-questions.txt`, 20 of them added in M3. 21 were added for tool
     gating: both sides of the two-thirds threshold, ties with a passage, multi-tool ties, free-text first
     words, and `words`/`desc` header words.
   - The fixture library covers: model, `SOURCE: Model` and CRLF headers; no blank line; a whitespace-only
     blank line; an empty file; a dot-file; `.md`; a directory named `*.txt`; ties; and punctuation.
   - The system and user messages that `bin/ask` pipes to `BASICLY_MODEL_CMD` (captured) against Java,
     byte for byte, for 9 questions.
   - bin/ask's log against the Java log (mock replies, with timestamps and tool results normalised).
   - `bin/stats` against `LogStats` on both logs.
   - `tools/now` against Java `now`.
4. **The shell suite.** basicly's own shell suite (`bash tests/run.sh`) must still pass.

The native side's check is `smoke_so`, inside `build.sh native` / `build.sh gv`: 20 JNI symbols in
libai-chat.so and 4 in libbasicly-gv.so.

### On the device

```
build.sh device-test   # = tests/device-stop.sh + tests/device-m3.sh + tests/device-m4.sh + tests/device-guard.sh, from the conductor over adb, against the INSTALLED app
tests/device-dialog.sh # the confirm dialog, driven through the UI (not part of device-test: it types into the screen)
```

These need adb and jq on the conductor, and compile nothing.

`tests/device-stop.sh` runs `what time is it` (twice, `REPEAT`) and `which channel code is used for speech`
headless, through the real intent entry point. It then checks `last-run.json` against the stop rule:

- No round hit max_tokens.
- Every round either stopped at an X line (`sink`) or was ended by the model (`eog`/`eog_line_end`) with
  fewer than max_tokens tokens.
- Every round but the last is `sink`.
- A run whose last round is `sink` is valid only as the 4-round tool cap: 4 rounds, ending with
  `[stopped: too many tool calls]`. The model's reply varies from run to run at temperature 0.2, and a
  reply with an X line in every round is legitimate.

It also checks that every model line matches `^(S |T |G |X )`, that the first line is S, and that bad is 0.
For the time question, an X `now` must stop round 1 and its R must be fed back (2 rounds). The test fails on
the pre-fix app, where every second round hit 300 tokens.

The stop rule itself is checked offline first against 13 fixtures, 4 valid shapes and 9 invalid ones:
`tests/device-stop.sh --selftest` (jq only, no device).

`tests/device-m3.sh` and `tests/device-m4.sh` are described in [android-app.md](android-app.md#speech-voice-device-tools-confirm-cancel)
and [graphviz.md](graphviz.md).

## Deviations from upstream (`examples/llama.android`)

| Upstream | Here | Why |
|---|---|---|
| Gradle + AGP + Kotlin + AndroidX, the NDK's `android.toolchain.cmake` | `build.sh` + its own toolchain file; javac/d8/aapt2/zip/apksigner by hand | The decision for this app (Gradle-free; the conductor only conducts) |
| Kotlin `InferenceEngineImpl` (coroutines, state flow) | `InferenceEngineImpl.java` (natives only, same FQCN) + `Engine.java` (single-thread executor) | Keeps `ai_chat.cpp`'s JNI names; one native thread, as with upstream's `limitedParallelism(1)` |
| `ai_chat.cpp` | + `lastPromptTokenCount()` (patch: 1 static + 1 assignment + 1 JNI function) | Prompt tok/s needs the user turn's token count, which upstream doesn't expose |
| `ai_chat.cpp` sampler: fixed temp 0.3, no grammar | + `setSampler(gbnf, temp)`: rebuilds `g_sampler` with `common_params_sampling.grammar = common_grammar(COMMON_GRAMMAR_TYPE_USER, gbnf)` (root `root`); returns 1 if llama.cpp rejects the grammar | basicly's `grammar/lines.gbnf`, temperature 0.2 |
| `ai_chat.cpp` sampling under a grammar: EOG only once the grammar is complete | M2: + end the reply where the grammar only lacks the last line's `\n` and the unconstrained chain picks EOG (`basicly_line_end_eog`); + `lastStopReason()`. **Since the prompt-tuning round only `lastStopReason()` remains** (`ai_chat-stop-reason.patch`); the grammar was fixed instead | See [architecture.md](architecture.md#ending-a-reply-under-the-grammar): without it, every grammar-on reply ran to max_tokens |
| `ai_chat.cpp` conversation: system prompt once, then one user turn at a time | + `processChat(roles[], contents[], n_predict)`: the whole message list goes through `common_chat_templates_apply` (legacy templates, `use_jinja=false`, generation prompt added) and is tokenised. The prefix shared with the tokens already in the KV cache is kept (`llama_memory_seq_rm` after it) and the rest decoded. `g_kv_tokens` tracks the cache (generated tokens appended; cleared on reset and on context shift). Returns 3 if prompt + n_predict doesn't fit the context. + `lastPromptCachedTokens()` | basicly assembles its own system/user messages and needs real assistant/user tool rounds; the prefix reuse makes round 2 and every next question cheap |
| `BUILD_SHARED_LIBS=ON`, `GGML_BACKEND_DL=ON`, `GGML_CPU_ALL_VARIANTS=ON` (several `libggml-cpu-*.so` loaded at run time by CPU features) | `BUILD_SHARED_LIBS=OFF`, both OFF, `GGML_NATIVE=OFF`, `GGML_CPU_ARM_ARCH=armv8.2-a+dotprod+fp16` -> one `.so` | One library, and output that doesn't depend on which worker compiled it. The baseline is the cluster's usual one: the Pixel 6a (Tensor G1: X1/A76/A55) has dotprod and fp16 but no i8mm/SVE, so nothing it can use is lost. `ggml_backend_load_all_from_path` still runs and simply finds no backend files |
| `GGML_CPU_KLEIDIAI=ON` | OFF | It downloads KleidiAI at configure time (an unpinned network fetch) and is most useful with i8mm/SME, which this phone lacks; can be revisited |
| `GGML_OPENMP=ON` | OFF | Avoids shipping/linking libomp; ggml's own thread pool is used (upstream's thread count: 4 on the Pixel) |
| `GGML_LLAMAFILE=OFF`, `LLAMA_OPENSSL=OFF`, `LLAMA_BUILD_COMMON=ON` | same | |
| `CMAKE_SYSTEM_NAME` = Android (via the NDK toolchain) | `Linux` + `-target aarch64-linux-android33` | CMake's Android platform module insists on the NDK's own compilers, which distcc can't carry; so `LLAMA_SUBPROCESS=OFF` is set explicitly (upstream gets it from `ANDROID`) |
| libc++ shared (`libc++_shared.so` packaged by AGP) | `-static-libstdc++` + `-Wl,--exclude-libs,ALL` | Nothing but platform libraries in `NEEDED`; static-library symbols are hidden, and only the JNI entry points are exported |
| `app/` (Material chat UI, file picker for the model) | One Activity, plain widgets; model from the app's external files dir | M1 scope |
| minSdk 33 / compileSdk 36 | minSdk 33 / targetSdk 34 | The step node's `android.jar` is API 34 |
