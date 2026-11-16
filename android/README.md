# basicly for Android

The native Android app, package `com.basicly`. llama.cpp runs in-process. The app is plain Java with no
Gradle, Kotlin or AndroidX. Graphviz renders diagrams in an isolated process. For what it does, see the
[top-level README](../README.md).

## Before you build

- **You need an external build cluster.** `build.sh` sends every C/C++ compile over distcc to worker
  machines, and runs APK assembly and tests on a "step node" phone over ssh. This repository doesn't
  include the scripts that do this (the author's private `aurora-os` tooling). You must provide
  `cluster-build.sh`, `step-build.sh` and `stamp.sh` with the interface in
  [docs/android-build.md](../docs/android-build.md#build-cluster-not-included).
- **Set site values in `local.env`.** Copy `basicly/local.env.example` to `basicly/local.env`
  (git-ignored). At minimum, set `BASICLY_CLUSTER_TOOLS` and `BASICLY_STEP_NODE`; `build.sh` stops with a
  message naming whichever is missing. Set `BASICLY_ADB_SERIAL` too if more than one device is attached.
- **Install the conductor tools.** The machine that runs `build.sh` needs NDK r29, the official LLVM
  21.1.8 (it is used for preprocessing only), `cmake`, `ccache` and `distcc`. The workers need Termux
  `clang`/`clang++` 21.1.8.
- **Install the step-node tools.** The step node needs Termux `javac`/`java` 17, `d8`, `aapt2`,
  `apksigner`, `keytool`, `zip`, `unzip`, `bash`, `jq`, `awk`, and `android.jar` API 34.
- **Expect sources to be fetched.** llama.cpp (pinned commit) and Graphviz 16.1.1 (pinned tarball,
  sha256-checked) are downloaded at build time into `$BASICLY_SRC_DIR`. Neither is vendored here.

## Commands

```
build.sh [all|native|gv|apk|test|install|device-test] [--reconfigure]   # default: all = native + apk + test
build.sh install                 # adb install -r the stamped APK
push-model.sh                    # stream qwen2.5-1.5b-instruct-q4_k_m.gguf from the step node into the app
push-model.sh /path/to/model.gguf
adb shell am start -n com.basicly/.HeadlessActivity --es prompt "'which channel code is used for speech'"
adb shell cat /sdcard/Android/data/com.basicly/files/last-run.json
```

## Documentation

- [docs/android-build.md](../docs/android-build.md): source layout, `local.env` variables, the
  build-cluster interface, the build steps, tests, and deviations from upstream `examples/llama.android`.
- [docs/android-app.md](../docs/android-app.md): the UI, headless extras, `last-run.json`, data on the
  device, model selection, speech, voice, device tools and cancel.
- [docs/architecture.md](../docs/architecture.md): the pipeline, grammar, tool gating, conversation.
- [docs/graphviz.md](../docs/graphviz.md): the G channel, including the Graphviz build, isolation,
  limits and fuzzing.
- [docs/security.md](../docs/security.md): untrusted DOT, the headless entry point, the confirm dialog
  and the publish check.
- [docs/evaluation.md](../docs/evaluation.md): the eval set, all results and the model trial.
- [docs/history.md](../docs/history.md): milestones and decisions.
