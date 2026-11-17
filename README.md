# basicly

basicly is a small assistant that runs entirely on a phone. It doesn't train anything. An existing small
model (Qwen2.5-1.5B-Instruct, Q4_K_M) answers from a folder of plain-text passages and a few tools.
Each reply is a set of short lines tagged by channel: speech, exact text, a tool call or a Graphviz
diagram. If a question isn't covered by the library, basicly says so and doesn't let the model guess.
There are two versions: a shell version (bash over `llama-server`, for Termux) and a native Android app
that runs llama.cpp in-process and needs no Termux at run time.

<img src="docs/img/basicly-app.png" alt="The basicly Android app: two follow-up questions answered from the
library, then a diagram the model drew of how notes reach the tablet" width="300">

Here is a real exchange, recorded on a Pixel 6a with the default model. The `>` lines are the questions;
`R` is the tool result that goes back to the model:

```
> remember that the spare key is under the blue flowerpot
S One moment.
X {"tool":"note_add","text":"Remember that the spare key is under the blue flowerpot"}
R refused: note_add changes something and needs confirmation

> remember that the spare key is under the blue flowerpot        (this time the call is allowed)
R saved as note-20261115-034948

> where is the spare key                                          (new conversation)
S The spare key is under the blue flowerpot.
```

The last answer comes from searching the new note, not from conversation history. More runs, including
the less flattering ones, are in [docs/evaluation.md](docs/evaluation.md).

## Features

- Answers come only from your own passages (`library/*.txt`). If search finds nothing, the question is
  declined and the model isn't run at all.
- Four output channels per reply: spoken text (text-to-speech), exact text (code, numbers, sources),
  tool calls and Graphviz diagrams.
- Tools are small executables with a three-line header: `now`, `battery`, `disk_usage` and `note_add`.
  A tool that changes something only runs after you confirm it.
- Grammar-constrained generation: every reply is well-formed lines, and every tool call is valid JSON.
- Android app: llama.cpp runs in-process, with speech output, a mic button, real battery and storage
  tools, a confirm dialog, Stop and Mute, a short running conversation, and diagrams. Graphviz renders
  the diagrams in an isolated process with size, time and memory limits.
- Every answer is logged together with the passages it was given. `bin/stats` summarises the logs.
- A guardian (shell version so far) scores notes, passages and replies against a weighted phrase list
  (`guard/phrases.txt`, written for basicly, plus e2guardian's lists for hacking, malware, weapons, drugs and fraud;
  `guard/lists.txt` names them) and keeps profanity, slurs, crude sexual content, insults and threats out: over-limit notes aren't saved, over-limit passages aren't used, over-limit lines aren't
  spoken or shown, and flagged turns are marked in the log so they're never used for training. See
  [docs/architecture.md](docs/architecture.md#guardian).

## How it works

1. You ask a question, typed or spoken.
2. `bin/search` uses keywords to find matching passages in `library/` and matching tools in `tools/`.
3. If nothing matches, the reply is "That is outside my library." and the model isn't called.
4. Otherwise the model answers in lines. Each line starts with a channel code:

   ```
   S Checking your storage.
   X {"tool":"disk_usage","path":"~"}
   S It is 82 percent full, and media is the largest folder.
   T du -sh ~/storage/* | sort -h
   G digraph { phone -> media; phone -> apps }
   ```

   (This block shows the format. It isn't a recorded reply.)

   | Code | Stream | Goes to |
   | --- | --- | --- |
   | S | Spoken text | Text-to-speech |
   | T | Exact text: code, numbers, sources | The terminal / the transcript |
   | X | Tool call (JSON) | `bin/tool`; the result goes back to the model as an `R` line |
   | G | Graphviz DOT | Rendered to a PNG of at most 320x240 |

5. **Tool loop.** An X line stops the reply. The tool runs, and its result goes back as `R <result>`.
   The model then answers from that result. A question gets at most 4 rounds; after that it stops with
   `[stopped: too many tool calls]`. A tool whose mode isn't
   `read` (here, `note_add`) needs a yes: the shell asks on the terminal, and the app opens a dialog.
6. **Grammar.** `grammar/lines.gbnf` forces ASCII-only lines, with an S line first. It also forces the X
   line to be a JSON object whose first key is `"tool"`. Narrower per-question grammars (tool first, no X
   line after a tool result) are derived from it at answer time. The model also has a fixed decline
   sentence, `S I do not know that.`.

The detail is in [docs/architecture.md](docs/architecture.md).

## Quick start: shell version (Termux)

The package names below may differ on your Termux install. If one isn't found, check it with
`pkg search`.

```
pkg install jq curl graphviz termux-api llama-cpp
```

You also need the Termux:API app for the speech commands. Start a model server with any small chat model
in GGUF format. The default file, `qwen2.5-1.5b-instruct-q4_k_m.gguf`, comes from Qwen's official
Qwen2.5-1.5B-Instruct GGUF release. The shell defaults to port 8080 (`BASICLY_URL`):

```
llama-server -m qwen2.5-1.5b-instruct-q4_k_m.gguf -c 4096 --port 8080
```

Then run these from this directory:

```
bin/ask "which channel code is used for speech"
bin/ask --voice
bash tests/run.sh          # the test suite, with a stand-in model
```

To add knowledge, put a text file in `library/` (a `source:`/`date:` header, a blank line, then the text;
see [passages](docs/architecture.md#passages)). The `BASICLY_*` settings are listed in
[docs/architecture.md](docs/architecture.md#settings-shell).

## Quick start: Android app

The app (package `com.basicly`, arm64, minSdk 33) is plain Java built without Gradle. Building it is
**not** a one-command job on a fresh machine:

- You need **NDK r29**, the official **LLVM 21.1.8** (for preprocessing), and `cmake`, `ccache` and
  `distcc` on the machine that runs the build.
- `build.sh` sends every C/C++ compile to an **external distcc cluster**. It assembles and tests the APK
  on a **step-node phone** over ssh, which needs Termux `javac`/`java` 17, `d8`, `aapt2`, `apksigner` and
  `android.jar` API 34. This repository doesn't include the cluster scripts. The author uses private
  tooling (`aurora-os`). To build anywhere else, you need three scripts with the interface described in
  [docs/android-build.md](docs/android-build.md#build-cluster-not-included).
- Every site value is set in a git-ignored `local.env`. These include the device serial, the step-node
  host, the cluster scripts directory and the toolchain directories:

```
cp local.env.example local.env       # then fill in BASICLY_CLUSTER_TOOLS, BASICLY_STEP_NODE, ...
android/build.sh                     # native (over distcc) + APK (step node) + tests (step node)
android/build.sh install             # adb install -r the stamped APK
android/push-model.sh                # stream the GGUF from the step node's ~/models/ into the app
android/push-model.sh /path/to/model.gguf   # or push a GGUF that is already on this machine
```

With no argument, `push-model.sh` streams `qwen2.5-1.5b-instruct-q4_k_m.gguf` from `~/models/` on
`BASICLY_STEP_NODE` (the directory is `BASICLY_STEP_MODEL_DIR`), so put the file there first, or pass a
local path instead.

Then open "basicly" on the phone, or run a question headless over adb:

```
adb shell am start -n com.basicly/.HeadlessActivity --es prompt "'which channel code is used for speech'"
adb shell cat /sdcard/Android/data/com.basicly/files/last-run.json
```

Build details are in [docs/android-build.md](docs/android-build.md). For running and driving the app
(UI, headless extras, files on the device), see [docs/android-app.md](docs/android-app.md).

## The model

The default model is **Qwen2.5-1.5B-Instruct Q4_K_M** (Apache-2.0, 1,117 MB GGUF). These numbers were
measured on a Pixel 6a in the app, with the grammar on:

- 8.1-10.3 tok/s generation on a cool phone, and about 7 tok/s over full, thermally throttled eval runs.
  Termux `llama-server` on the same phone managed 2.7-4.0.
- 1.7-4.5 s cold load, 4.4 s mean per question, and about 2.1-2.3 GB peak memory, never killed or swapped.
- On the 27 original eval questions (3 are declined by search before the model runs, so 24 produce model
  output): grammar-valid 24/24, expected tool called 6/6, declines 7/7, key facts 8/10. All 5 diagram
  rows rendered.

**Model trial.** Two other models went through the same 64-row eval:

- **Qwen2.5-3B-Instruct** got every key fact right (10/10) and every multi-turn row right (4/4). It is
  about 2-3x slower, needs about 1 GB more memory and writes stray lines. Its licence is **Qwen Research,
  which allows non-commercial use only**.
- **Qwen3-1.7B**, in non-thinking mode, also improved facts. But it called tools on out-of-scope
  questions and invented answers: it got 5/7 declines and 1/8 held-out out-of-scope rows right.

The default stays Qwen2.5-1.5B. You can switch models with `--es model NAME`. All tables are in
[docs/evaluation.md](docs/evaluation.md).

## Known limitations

- Answer quality is limited by the 1.5B model. In every run, two passage questions get "I do not know
  that." even when the right passage is given. After a tool result, the answer can still misread it,
  for example saying "not plugged in" when the result says USB.
- Search is keyword-only, with no embeddings. Some out-of-scope questions are forced into a tool call
  because they share keywords with a tool: "what is the storage capacity of a DVD" calls `disk_usage`.
  The call is contained, and the answer is "I do not know that." Some follow-up questions are declined
  because they have no searchable word of their own ("and why?").
- Only Graphviz DOT diagrams are supported, not charts. A diagram that fails to render isn't retried.
- The shell version has none of the app's diagram hardening. It runs Termux's full `dot` with no size or
  time limit and only a per-line attribute check. Also, `bin/ask` is one-shot, with no conversation.
- The guardian is a keyword filter: it only knows the phrases on its list, can't see intent, and isn't in
  the Android app yet.
- On the shell side, `termux-tts-speak`, `termux-speech-to-text` and `termux-open` haven't been tested on
  a real device.
- The Android app has only been tested on one phone, a Pixel 6a running Android 16 (API 36). Building it
  needs the external cluster described above.

## Project layout

| Path | What it is |
| --- | --- |
| `bin/ask` | Main loop: search, prompt, route lines, run tools, log |
| `bin/search` | Keyword search over passages (`-t` for tools, `-f` for the tools that tool first may force) |
| `bin/tool` | Runs one tool call and asks for confirmation for tools that change things |
| `bin/model` | Talks to llama-server; swap it for another runner |
| `bin/stats` | Summarises the logs |
| `bin/guard` | The guardian: scores text on stdin against the phrase list (rule in `lib/guard.awk`) |
| `guard/lists.txt` | The guardian's list files, in order |
| `guard/phrases.txt` | basicly's own weighted phrase list (MIT) |
| `guard/e2guardian/` | e2guardian's phrase lists, converted (GPL-2.0, with `COPYING` and a README) |
| `lib/channels.sh`, `lib/guard.awk` | Speech, text and graphics handlers; the guardian's scoring rule |
| `prompts/prefix.txt` | The line format, rules and two examples (shared with the app) |
| `grammar/lines.gbnf` | The output grammar (shared with the app) |
| `library/*.txt` | Passages |
| `tools/*` | One executable per tool |
| `tests/` | Shell tests with a stand-in model; `tests/eval/` is the eval set, runner and scorer |
| `android/` | The native app: `build.sh`, `push-model.sh`, Java sources, native glue, patches, tests |
| `scripts/` | Not part of the assistant: `local-env.sh`, `check-public.sh` and its allow-list and test |
| `local.env.example` | Template for the git-ignored `local.env` |
| `docs/` | [architecture](docs/architecture.md), [Android build](docs/android-build.md), [Android app](docs/android-app.md), [Graphviz](docs/graphviz.md), [security](docs/security.md), [evaluation](docs/evaluation.md), [history](docs/history.md) |

## Licence

basicly is under the MIT licence; see [`LICENSE`](LICENSE). It builds on and ships other people's work,
each under its own licence:

- **llama.cpp** (ggml-org, MIT). The source is fetched at build time and pinned, and isn't copied into
  this repository. Its JNI layer from `examples/llama.android` is used with small patches
  (`android/patches/`). The APK contains it as `libai-chat.so`.
- **Graphviz** 16.1.1 (EPL-2.0). The source is the upstream release tarball, fetched and sha256-checked
  at build time, with the four patches in `android/patches/graphviz/`. The APK contains it as
  `libbasicly-gv.so`.
- **e2guardian's English phrase lists** (the e2guardian and DansGuardian authors, GPL-2.0). The guardian's
  harm categories come from them. They are converted by `scripts/e2guardian-lists.py` (basicly's code, MIT)
  from a pinned commit and kept apart in [`guard/e2guardian/`](guard/e2guardian/README.md), with their licence
  (`COPYING`). basicly's code only reads them, and they are never merged into basicly's own MIT list.
- **The model** isn't part of this repository or the APK; you download it yourself (see the quick starts). The default,
  Qwen2.5-1.5B-Instruct, is Apache-2.0. Qwen3-1.7B is Apache-2.0 too. Qwen2.5-3B-Instruct is under the
  Qwen Research licence, which allows **non-commercial use only**.
