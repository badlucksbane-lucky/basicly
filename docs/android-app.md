# Using the Android app

This page covers running the app once it is installed and the model is pushed; for that, see
[android-build.md](android-build.md#install-and-push-the-model). The `adb -s <serial>` examples take the
same serial as the device scripts (`BASICLY_ADB_SERIAL`). Without it, leave `-s <serial>` out if only one
device is attached.

## The UI

Launch "basicly".

**Status line.** It shows loading / searching / generating (round N). After each question it also shows
M1's timing line (load, rounds, prompt tokens decoded + reused from the KV cache, tok/s) and llama.cpp's
system info.

**Asking.** Type a question and press Send (or the keyboard's send key). Each routed line appears in the
transcript as it arrives, styled by channel:

- **S** lines appear as speech: blue, larger, with a quote bar. TextToSpeech speaks them as they arrive.
- **T** lines are monospace on grey.
- Tool calls appear as `[tool] <json> -> <result>` in brown monospace.
- Graphics notices are green monospace, with the diagram's PNG shown under the notice.
- The decline is grey italics.
- Notices are red: `[stopped: too many tool calls]`, `[no reply from the model]`, and errors.

**Conversation.** Each question continues a **short running conversation**; see
[architecture.md](architecture.md#conversation-app). The **New conversation** button forgets it, shows a
`[new conversation]` notice in the transcript and stops speech.

**Buttons.** **Stop** cancels the running question. **Mute**/**Unmute** toggles speech. **Mic** asks by
voice.

**Defaults.** The UI uses the default settings: grammar on, not open, 512 tokens, context 8192. A tool that
changes something opens the confirm dialog.

## Headless runs

Headless runs use the same pipeline. The extras play the role of bin/ask's environment variables. adb must
use **`com.basicly/.HeadlessActivity`**; for why, see [security.md](security.md#who-may-drive-the-extras).

```
adb -s <serial> shell am start -n com.basicly/.HeadlessActivity --es prompt "'what time is it'" \
    [--ez no_grammar true] [--ez open true] [--ez yes true] [--ei max_tokens N] \
    [--ei n_ctx N] [--ez new_conversation true] [--ez mute true] [--es model NAME]
adb -s <serial> shell am start -n com.basicly/.HeadlessActivity --es model "'qwen2.5-3b-instruct-q4_k_m.gguf'"   # switch model
adb -s <serial> shell am start -n com.basicly/.HeadlessActivity --es model default                                # back to the default
adb -s <serial> shell cat /sdcard/Android/data/com.basicly/files/last-model.json
adb -s <serial> shell am start -n com.basicly/.HeadlessActivity --ez cancel true        # Stop
adb -s <serial> shell am start -n com.basicly/.HeadlessActivity --ez voice true         # Mic
adb -s <serial> shell am start -n com.basicly/.HeadlessActivity --es voice_test "'error:7'"
adb -s <serial> shell cat /sdcard/Android/data/com.basicly/files/last-voice.json
adb -s <serial> logcat -s basicly            # routed lines, timing line, the JSON
adb -s <serial> shell cat /sdcard/Android/data/com.basicly/files/last-run.json
```

| Extra | Shell equivalent | Default |
|---|---|---|
| `--es prompt "<q>"` | `bin/ask "<q>"` | - |
| `--ez no_grammar true` | `BASICLY_NO_GRAMMAR=1` | Grammar on |
| `--ez open true` | `BASICLY_OPEN=1` (answer even when nothing matches) | Off |
| `--ez yes true` | `BASICLY_YES=1` (tools whose mode isn't `read` run without asking) | Off: refused (`CANNOT_ASK`). A headless run never shows the confirm dialog |
| `--ei max_tokens N` (M1's `n_predict` is still accepted) | `BASICLY_MAX_TOKENS` | 512, max 2048 |
| `--ei n_ctx N` | - (llama-server's `-c`) | 8192 (`Headless.DEFAULT_N_CTX`). At least 1024 and at most the model's trained context (32768 for Qwen2.5-1.5B). A different value reloads the model (~2 s) |
| `--es model NAME` | - (llama-server's `-m`) | The default model (`ModelLocator.DEFAULT_MODEL`, Qwen2.5-1.5B). Loads `models/NAME` and keeps it as the choice across restarts (`files/model-choice.txt`); `default` clears the choice. See "Model selection" |
| `--ez new_conversation true` | - (bin/ask has no history) | Off. Forgets the conversation **before** the prompt runs; works without a prompt too; stops speech |
| `--ez mute true` | `BASICLY_MUTE=1` | Off. This run's S lines are shown and logged but not spoken (recorded as `muted`). The UI's Mute toggle mutes every run, headless ones too |
| `--ez cancel true` | - (Ctrl-C) | Stops the running question and every question queued so far, at once (not queued); works without a prompt. See "Cancel" |
| `--ez voice true` | `bin/ask --voice` | Starts listening, as the Mic button does. Headless never shows the permission prompt: without `RECORD_AUDIO` it reports "denied" |
| `--es voice_test EVENT` | - | Test hook: one simulated recognizer event through the real handlers: `partial:<text>`, `result:<text>` (empty = no match), `error:<code>` (SpeechRecognizer `ERROR_*`), `unavailable`, `denied`. Quote texts with spaces: `"'result:what time is it'"` |
| `--es tts_test init_error` / `retry` | - | Test hook: TextToSpeech init fails through the real init handler (text only from then on); `retry` re-creates the engine |
| `--ez static_grammar true` | - | Off: turns off the per-question grammar narrowing ([architecture.md](architecture.md#per-question-grammar-app)) |
| `--ez no_tool_first true` | `BASICLY_NO_TOOL_FIRST=1` | Off: tool first is on |
| `--ez no_diagram_first true` | - (the shell has no diagram first) | Off: a question that asks for a diagram is forced to start with one ([graphviz.md](graphviz.md#diagram-first-app-only)) |
| `--es dot "<DOT>"` / `--es dot_file NAME` | `printf '%s' "$dot" \| gfx_flush` | M4 test extra, no model: one diagram through the G channel (Graphics.check, the Graphviz sink), shown in the transcript; `files/last-dot.json`. `dot_file` reads `files/NAME` (a plain name; pushed by the tests) |
| `--es gv_raw "<DOT>"` | - | M4 test extra: the DOT goes straight to the `:gv` process with **no Java checks**, to show what the native library does with hostile input; `files/last-gvraw.json` |
| `--ei gv_fuzz N [--el gv_seed S]` | - | M4 test extra: N (at most 2000) fuzz inputs (`Graphviz.Fuzz`, deterministic per seed) straight to the `:gv` process; `files/last-gvfuzz.json`, the inputs in `out/fuzz-<seed>.txt`, any that crashed in `out/fuzz-<seed>-<i>-<kind>.dot` |

A second `am start` while the app is alive is delivered to the same Activity (`singleTop`, `onNewIntent`)
and queued behind any running question. The same intent is never run twice: not on re-creation from saved
state, and not when relaunched from Recents.

### `last-run.json`

Every question writes this report. A failed run still writes it, with `error` set.

**Base fields:**

- `source`, `question`, `settings{grammar,open,allow_confirm,max_tokens,temperature}`.
- `declined`, `passages`, `tools_offered`.
- `guard`: the guardian flagged this turn (`STAT guard=1`); `guard_records`: its `GUARD` log records without
  the `GUARD ` prefix (`question score=50`, `passage-skipped id=<id> score=<n>`,
  `output line=<k> score=<n> reply=<n>`, `note score=<n>`). See [The guardian](#the-guardian).
- `lines[{channel,text}]`, with channels `speech text tool graphics decline notice`.
- `model_lines`: every non-empty model line, as logged.
- `format_ok`: all lines coded, and the first is S.
- `tool_calls[{round,call,result}]`, `rounds`, `lines_count`, `bad`, `gfx_bad`, `secs`, `first_line_secs`.
- `replies`: the raw text of each round.
- `error`, `model_path`, `model_bytes`, `model_loaded_this_run`, `load_ms`.
- `prompt_tokens`, `cached_tokens`, `prompt_ms`, `prompt_tok_s`, `gen_tokens`, `gen_ms`, `gen_tok_s`.
- `per_round[{prompt_tokens, cached_tokens, prompt_ms, gen_tokens, gen_ms, gen_tok_s, stopped_at_x, stop}]`.
- `log_file`, `started_at_ms`, `finished_at_ms`, `system_info`.

The timing fields are defined in [architecture.md](architecture.md#timing-definitions).

**Added in M3:**

- `heard`: for voice, the recognizer's text, otherwise null. `source` is then `voice`.
- `cancelled`, `cancel_requested_at_ms`, and the per-round stop value `cancelled`.
- `own_state`: the device-state rule's question test.
- `confirms[{tool, call, decision: ALLOW|DENY|CANNOT_ASK, ms}]`: every confirmation asked.
- `speech{muted, tts, settled, utterances[{id, text, state, queued_ms, start_ms, done_ms}]}`. Utterance
  states are `queued`, `speaking`, `done`, `stopped` (cancel / New conversation / mute), `error`, `muted`
  and `text_only` (no working TTS).

**Added in M4:**

- `graphics[{notice, detail, bad, kind, messages, bytes, dot, xdot, png, width, height, ink_pixels, ops,
  images_skipped, layout_ms, draw_ms, texts}]`: every diagram of the run, in order. `texts` lists the
  labels drawn.
- `wants_diagram`, `diagram_forced` and `settings.diagram_first`.

**Added later:**

- Prompt-tuning round: the conversation fields (`history`, ...; see
  [architecture.md](architecture.md#conversation-app)), `settings.tool_grammar` and `settings.tool_first`.
- Tool gating: `tools_first`.
- Model trial: `model_choice` (null = none), `thinking_off` and `think_stripped`.

Speech outlives generation, so the file is **rewritten once speech settles** (`speech.settled` true),
unless a newer question has written it since.

## Data on the device

Everything is in the app's external files dir, `/sdcard/Android/data/com.basicly/files/`. No storage
permission is needed, and `adb push`/`adb shell` can read and write it.

| Path | What |
|---|---|
| `library/*.txt` | The passages. Installed from the APK on start **only when missing**: a passage you added, pushed or edited is never overwritten (a shipped passage you delete comes back on the next start). Add one with `adb push my-fact.txt /sdcard/Android/data/com.basicly/files/library/` (same format as `basicly/library`: header, blank line, text); it is searched on the next question. `note_add` writes `note-YYYYmmdd-HHMMSS.txt` here |
| `prompts/prefix.txt`, `grammar/lines.gbnf` | Refreshed from the APK on every start (they are part of the app); read at every question |
| (none) `guard/` | The guardian's lists are **not** here: the app reads `guard/lists.txt` and the files it names from the APK only, and any of them pushed into this dir is ignored ([The guardian](#the-guardian)) |
| `log/YYYYMMDD.log` | bin/ask's log format exactly (`== ts`, `Q`, `GUARD ...`, `P`, each model line, `R`, `STAT ... guard=<0|1>` / `STAT declined=1 guard=<0|1>`); `bin/stats` reads it |
| `out/<yyyyMMdd-HHmmss>-<n>.{dot,xdot,png}` | Diagrams (G channel): the DOT as written, Graphviz's xdot output, the PNG |
| `last-dot.json`, `last-gvraw.json`, `last-gvfuzz.json` | Reports from the M4 test extras (`dot`/`dot_file`, `gv_raw`, `gv_fuzz`) |
| `models/*.gguf` | The model(s) (`push-model.sh`) |
| `model-choice.txt` | The chosen model's file name (`--es model`); absent = the default model |
| `last-model.json` | The last `--es model` outcome: `requested, ok, error, reset_to_default, setting, model, model_path, model_bytes, previous, loaded, switched, conversation_reset, load_ms, at_ms` |
| `last-run.json` | The last question's report |
| `last-voice.json` | The events of the last voice attempt (`start` with permission/recognizer availability, `listen`, `ready`, `partial`, `recognizer_error`, `fallback`, `heard`, `failed`, `test_hook`) |

To read the stats, run
`adb pull /sdcard/Android/data/com.basicly/files/log/ ./applog && BASICLY_LOG_DIR=./applog bin/stats`.
`bin/stats` is awk only. If you follow the cluster rule strictly, run it on the step node rather than on
the conductor.

## The guardian

The app has the shell's guardian (the rule: [architecture.md](architecture.md#guardian); the app's wiring:
[architecture.md](architecture.md#in-the-app)), on every path: typed, voice and headless.

- A passage whose text is over the limit is never found or given to the model (an `adb push`ed one too).
- A `note_add` over the limit is denied and nothing is written, even with `--ez yes true`; in the UI the
  confirm dialog isn't even shown for it.
- An over-limit S or T line shows `[withheld by guardian]` and isn't spoken; once the reply as a whole is
  over, the rest shows `[rest of reply withheld by guardian]` once, and no diagram is drawn and no tool
  runs.
- The question is scored too; an over-limit question is still answered but flags the turn.
- A flagged turn has `GUARD` records and `STAT ... guard=1` in `log/`, `guard: true` in `last-run.json`,
  and is kept out of the running conversation.

There is no switch to turn it off or change its limit (40), and the list is the APK's own
([security.md](security.md#the-guardian)). `tests/device-guard.sh` checks it on the phone.

## Model selection

`--es model NAME` is handled by `ModelChoice.select`. It is queued on the engine thread like a question,
so a prompt in the same intent runs on the new model.

- **Valid names.** NAME must be a plain file name in `models/` ending in `.gguf`
  (`ModelChoice.validName`): no `/` or `\`, no leading `.`, no control characters, at most 200
  characters. A partial push (`*.gguf.part`) isn't a name. The file must also exist.
- **Refusal.** Anything else is refused, with an error in `last-model.json` and in the transcript, and
  nothing is unloaded.
- **Switching.** A switch to a different file is clean, in this order:
  1. The resident model is unloaded. The native `unload` frees the context and clears the KV cache and
     its token record.
  2. The conversation is forgotten.
  3. The new file is loaded with the current context size.
- **Persistence.** The choice is persisted (`files/model-choice.txt`) **only after the load worked**, so a
  model that can't load is never kept. The next question then loads the previous choice again.
- **Fallback.** Every reply checks the choice (`ModelChoice.ensureChosen`). With no choice (the default),
  `ModelLocator.pick`'s order applies, which means Qwen2.5-1.5B when it is present. A chosen file that was
  deleted falls back the same way.
- `--es model default` clears the choice. The UI has no picker; it uses whatever is chosen.

The eval runner takes the model as `MODEL=<file name>` (`basicly/tests/eval/run.sh`). It switches first,
saves `model-select.json`, and checks that every row ran on that file. Qwen3 models run in non-thinking
mode; see [architecture.md](architecture.md#model-output-qwen3-non-thinking-mode).

## Speech, voice, device tools, confirm, cancel

These were added in M3. They use plain `android.*` APIs only, with no native change and no AndroidX.
`tests/device-m3.sh` checks them on the device (part of `build.sh device-test`): battery/disk against
dumpsys/df, TTS, mute, TTS failure, cancel, and the voice paths.

### Speech (S lines)

`Speaker` owns one `TextToSpeech`, created with the Engine and using an English voice.

- Each S line is handed to it with `QUEUE_ADD` as soon as the pipeline routes the line. Speech therefore
  starts while the reply is still streaming, and the pipeline never waits. On the Pixel, the first
  utterance of a tool question started 4-7 s before the run finished.
- `UtteranceProgressListener` logs `tts queued|start|done|stopped|error <id>` under tag `basicly`. It
  records each utterance in `last-run.json` `.speech`, which is rewritten when speech settles.
- Lines that arrive before init are held in order, then spoken (or marked `text_only`) when init ends.

If init fails, there is no engine or there is no English voice, the app goes text only. It shows
`[speech off: unavailable: ...; answers are text only]` in the transcript and the status line, and doesn't
crash. `--es tts_test init_error` drives that path, and `retry` re-creates the engine.

The **Mute** button mutes all runs; `--ez mute true` mutes one run. Muted lines are recorded as `muted`.
Speech stops on Stop / cancel, on **New conversation** / `new_conversation`, and when muting.

### Voice input

**Mic** asks for `RECORD_AUDIO` at runtime if needed, then picks a recognizer:

- `SpeechRecognizer.createOnDeviceSpeechRecognizer` when `isOnDeviceRecognitionAvailable`;
- otherwise the default recognizer, with `EXTRA_PREFER_OFFLINE`.

An on-device recognizer that fails before it is ready, or lacks the language, is replaced by the default
one once (logged as `fallback`). On the Pixel 6a, the on-device recognizer answers
`ERROR_TOO_MANY_REQUESTS` at once.

Partial results fill the question box. The final text is asked with `source: voice` and `heard` in
`last-run.json`, like `bin/ask --voice`'s `[heard]`. A changing tool opens the dialog, as it does for a
typed question; headless voice follows the headless rules.

Messages (`VoiceText`) cover: permission denied, no recognizer, did not catch that (no match / empty
result), heard nothing (speech timeout), network timeout / network, busy, audio, and language. Every event
goes to logcat (`voice ...`) and to `last-voice.json`.

Headless, `--ez voice true` never prompts and reports denied. `--es voice_test ...` exercises the handlers
without a microphone.

**Manual checklist.** The Mic button (and `bin/ask --voice` on Termux) can't be fully tested without a
person speaking. On the phone, with basicly open:

1. Tap **Mic** the first time, and Android asks for the microphone. Choose **Don't allow**: the transcript
   shows `[voice] microphone permission denied ...`. Tap Mic again and allow it (or use Settings > Apps >
   basicly > Permissions > Microphone).
2. Tap **Mic** and say "what time is it". The button reads **Listening**, and the words appear in the
   question box while you speak. Then the question runs as if typed: the transcript shows
   `> what time is it`, and `last-run.json` has `"source": "voice"`, `"heard": "what time is it"`. The
   answer is spoken.
3. Tap **Mic** and say nothing. After about 5 s you get `[voice] did not catch that: try again` (or
   `heard nothing (timeout)`).
4. Tap **Mic**, then tap it again (or **Stop**) before speaking. Listening stops and nothing is asked.
5. Tap **Mic** and say "remember that the gate code is 4417". The confirm dialog shows the `note_add`
   call. Allow saves it; Deny or back refuses it.
6. Turn on airplane mode and repeat step 2. The phone uses its on-device recognizer if it has the
   language pack. Otherwise an error message (network) appears; the app never crashes.
7. While an answer is being spoken, tap **Stop** (speech stops at once) and **Mute** (no more speech until
   Unmute).

### Device tools

`battery` and `disk_usage` are real: `DeviceInfo` reads the device, and `Tools` formats the output. The
output formats and the path allow-list are in [architecture.md](architecture.md#tools). On the Pixel they
were checked against these sources:

- **`dumpsys battery`:** level, status 4 = NOT_CHARGING, USB powered, and temperature in tenths.
- **`df` / `df -h` for `/storage/emulated/0`:** StatFs total equals df's 1K-blocks exactly, and the
  `df -h`-style line is identical.

### Confirm dialog

A question typed or spoken in the UI that reaches a tool whose mode isn't `read` (`note_add`) shows an
`AlertDialog` titled `Allow note_add?` with the exact call. The details, including the 60 s timeout, are
in [security.md](security.md#the-confirm-dialog).

### Cancel

**Stop** or `--ez cancel true` cancels the running question and everything queued up to that moment.
`Basicly.Cancel` is checked before every token in `Model.stream`, in the sink, before every round, and
around the tool call. On a cancel:

- The reply stops at the next token (stop `cancelled`).
- A pending X line isn't run, and no R line or next round follows.
- Speech stops.
- The transcript and `lines` end with `[cancelled]`, and `last-run.json` has `cancelled: true`.
- The log's STAT line ends with ` cancelled=1`; `bin/stats` ignores unknown keys.
- The cancelled run isn't added to the conversation.

The KV cache stays consistent the same way it does after an X-line stop: `processChat` keeps the prefix
shared with the next prompt and drops the rest. On the Pixel, cancelling took 22-37 ms after the request.
The next question was answered normally, with round 1 reusing 450 cached tokens.

### Device-state rule

See [architecture.md](architecture.md#device-state-rule). The app's `Search.ownState` /
`Search.instruction` / `Search.tools` give the same results as `bin/search -f` (parity: 96 questions x
4 settings). `last-run.json` gains `own_state`.
