# History: milestones and decisions

basicly started as the "Basic build" from the Keyframe Bank Architecture spec (the author's unpublished
design document, not in this repository; its later stages are banks, deep mode, low-bit layers and
teacher training): the shell assistant in
`bin/`. The native Android app in `android/` was then built in four milestones, with tuning rounds between
them. All dates are 2026. The shell code stayed the behavioural reference throughout.

## Milestones

| Milestone | Date | What it added |
|---|---|---|
| **M1** | 11-14 | llama.cpp in-process through upstream's JNI layer (`examples/llama.android`), built Gradle-free over the cluster as one `libai-chat.so`. Plain Java, a single Activity, the model loaded from the app's own storage, and a timing line. Patch: prompt token count |
| **M2** | 11-14 | The pipeline ported to plain Java: search, decline, prompt, line routing, the tool loop, the log and stats. Parity-tested against the shell. Grammar-constrained generation in-process (`setSampler`) and real multi-turn tool rounds with KV prefix reuse (`processChat`) |
| **Prompt tuning** | 11-15 | New grammar (a reply may end after any line), the line-end EOG patch removed, the prompt rewritten (v3c), 512 max tokens, the short running conversation, tunable context size, the eval set, and the per-question grammar (narrowing, tool first, no X after a result). The shell got tool first and the after-result rule too |
| **Tool gating** | 11-15 | Tool first forces a call only when a tool explains the question and beats the best passage (`bin/search -f`, `Search.first`). Held-out eval rows were introduced |
| **M3** | 11-15 | The phone's I/O on plain `android.*`: TextToSpeech for S lines, SpeechRecognizer behind a Mic button, real `battery`/`disk_usage`, a confirm dialog, Stop/cancel, and the device-state rule (shared with `bin/search`). After a tool result the app allows exactly one S line |
| **M4** | 11-15 | The G channel: Graphviz 16.1.1 built for Android over the cluster (4 small patches, three of them upstream crash fixes found by fuzzing), run in an isolated process with size, time and memory limits, drawn to a 320x240 PNG in the transcript. Diagram first. The DUMP-guarded `HeadlessActivity` entry point |
| **Model trial** | 11-15 | Model selection (`--es model`), Qwen3 non-thinking mode, and a three-model comparison. The default stayed Qwen2.5-1.5B |
| **Publishing** | 11-16 | Every site value moved into a git-ignored `local.env`, the docs were scrubbed, `scripts/check-public.sh` added as a leak check, and an MIT licence |

M1-M4 are **done**. The original M4 plan called for a CMake tree and a NEEDED whitelist that would grow by
one library. What was actually built is different:

- a plain Makefile, because Graphviz's release tarball has no CMakeLists;
- a library that needs nothing but libc/libm/libdl, so the whitelist didn't grow.

## Decisions

**Gradle-free, the conductor only conducts.** The app is built with javac/d8/aapt2/apksigner by hand and
uses no Kotlin or AndroidX. Every compile goes over distcc to the worker phones; the conductor
preprocesses and links. See [android-build.md](android-build.md#deviations-from-upstream-examplesllamaandroid).

**One prompt, one grammar, shared by the shell and the app** (the maintainer, 2026-11-14).
`prompts/prefix.txt` and `grammar/lines.gbnf` are each the single source, and are copied into the APK at
build time.

**The per-question grammar departs from that decision** (2026-11-15). Narrowing was adopted during the
prompt-tuning round as a way to reach the tool-call target, after eight prompt variants had failed to. It
stays within the decision as far as the file goes:

- `grammar/lines.gbnf` is still the single shared base and the default for both paths;
- the app only derives narrower grammars from it at ask time.

The maintainer was told about the departure. Tool first and the after-result rule were then added to the
shell too. They were needed because the chosen shared prompt made the shell invent answers ("14:30",
"100%") instead of calling tools. Narrowing, the one-S-line rule and diagram first stay app-only. See
[architecture.md](architecture.md#per-question-grammar-app).

**Grammar fix instead of a native workaround** (prompt tuning). M2's `ai_chat-sampler-line-end-eog.patch`
was replaced by a grammar that allows end-of-reply after any line. The patch could no longer fire, and it
had cost a second sampling pass at nearly every token. See
[architecture.md](architecture.md#ending-a-reply-under-the-grammar).

**The fixed line in tool first.** A free S line before the forced call ran on to max_tokens, so
`S One moment.` is given and the model only chooses the call.

**Prompt v3c** was chosen over v10, v1a, v3a and v3b; see
[evaluation.md](evaluation.md#choosing-the-prompt). The trade-off was a missed decline target (d06/d07),
which tool gating then fixed.

**Search uses the current question only,** not earlier questions' terms, even in a conversation. See
[architecture.md](architecture.md#conversation-app).

**Context stays at 8192.** The KV cache is linear, at 28 KiB per token, and a full prompt with history is
about 1.5k tokens.

**Held-out rows are recorded before rule code is written.** Results tuned after seeing a held-out run are
labelled as such in the tables.

**Rule 2 of tool gating was added after seeing the baseline and v1 runs.** Its held-out score is marked as
not clean.

**hn08 ("what is the storage capacity of a DVD") is accepted, not fixed** (M3 iteration 2). Fixing it
would mean changing the two-thirds rule, which would break "how much battery is left", and the forced call
is contained. See [evaluation.md](evaluation.md#m3-eval).

**One S line after a tool result** (M3 iteration 2). Allowing T or G lines instead moved the junk
elsewhere.

**AC13(d) waived for M2** (the maintainer, 2026-11-14). This criterion was the on-device proof that
`remember ...` -> `note_add` is refused, then allowed with the extra, then found by a follow-up question.
The real Qwen2.5-1.5B didn't reliably emit a valid `note_add` call under the M2 prompt: it wrote malformed
JSON such as `{"note_add", "text": ...}`, or no text. So the refused / allowed / found-by-search path was
covered by the JVM tests (`CoreTest`, through `Basicly.ask`), and the real-model proof moved to the
prompt-tuning round. At M2, the shell prompt, grammar and tool descriptions were left unchanged. The proof
was captured in the prompt-tuning round; see [evaluation.md](evaluation.md#note_add-on-the-real-model).

**Graphviz in a second library, in an isolated process.** Native layout can't be interrupted, and fuzzing
found a control-flow hijack from model text in upstream Graphviz. See [graphviz.md](graphviz.md).

**Diagram first.** Without it, the 1.5B model never wrote G lines. The edges are capped at 6 with quoted
names, because 12 edges invited repeats, and unquoted names produced DOT keywords.

**The default model is unchanged after the trial.** Choosing a model is the maintainer's decision; see
[evaluation.md](evaluation.md#model-trial).

**`channels.sh` is left as it is.** The shell's G channel isn't hardened. It stays the reference for the
refusal rules and notices.

## Not here yet

- Charts (only DOT diagrams are accepted as graphics).
- In the shell: the app's G-channel hardening.
- An automatic retry when a diagram fails to render.
- Embedding search.
- Anything from the later stages of the unpublished design document (banks, deep mode, low-bit layers,
  teacher training).
