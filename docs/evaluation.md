# Evaluation

The eval set, every measured run, the model trial, and what has and hasn't been tested. All device numbers
come from one Pixel 6a with the default model (Qwen2.5-1.5B-Instruct Q4_K_M), unless a table says
otherwise. Run names such as `eval-m3` and `g4-a` refer to evidence directories in the author's private
development records. Those records aren't published, but the names are kept so that the tables stay
traceable.

## What has and hasn't been tested

**Shell, with a stand-in model** (`bash tests/run.sh`): search, meaning search with a stub embedder (fallback, index cache, ranking, guardian), declining, line routing, the tool loop,
tool confirmation, diagram rendering and refusal, the log and stats.

**Shell, meaning search on the Pixel 6a** (retrieval only, no chat model; embedder and reranker): see
"Meaning search" below. `tests/run.sh` covers the reranker with a stub (rule, both fallbacks, `bin/rerank`).

**Shell, on a step-node phone** against the real llama-server (Qwen2.5-1.5B, port 8090): the connection
and grammar in `bin/model`, and the tool loop (the spot check below).

**Not yet tested on a real device:** `termux-tts-speak`, `termux-speech-to-text` and `termux-open`.

**Android app, on the Pixel:**

- M3: speech (TextToSpeech), voice input (SpeechRecognizer), and the battery and disk tools. An actual
  spoken question needs a person; see the manual checklist in
  [android-app.md](android-app.md#voice-input).
- M4: the G channel, covering the Graphviz build, limits, isolation and fuzzing.
- The JVM, parity and device suites are in [android-build.md](android-build.md#tests).

## Measure first

These are the checks to run when trying a new model, prompt or library:

- **Speed and memory.** llama-server prints timings for each request. Check its memory with
  `ps -o rss,cmd -C llama-server`.
- **Format.** Run some questions with `BASICLY_NO_GRAMMAR=1`. `bin/stats` then shows the share of replies
  that followed the line format unaided.
- **Search.** Write 50 questions with known passages and check `bin/search`.
- **Declining.** Ask out-of-scope questions and check `bin/stats`.

## The eval set (`tests/eval/`)

`questions.tsv` holds 64 rows:

**The original 27:**

| Kind | Count | Rows |
|---|---|---|
| `passage` | 10 | Scored with a key-fact regex |
| `multi-turn` | 4 | Follow-ups, linked by the group column |
| `tool` | 6 | Scored on the expected tool |
| `decline` | 7 | See below |

The 7 decline rows are:

- 3 that search declines;
- 2 that the model must decline (a passage matches, but doesn't say the answer);
- 2 out-of-scope questions that match only a tool's keywords: d06 "what battery does a Tesla use" and
  d07 "how much storage does an iPhone have". These are the case that tool first forces into a call.

Seven passages were added to `library/` to give these rows material.

**Later additions:**

- 16 held-out rows, group `held` (tool-gating round): 8 `tool` and 8 `notool`.
- 16 held-out rows, group `held2` (M3): 8 own-state questions and 8 look-alikes.
- 5 diagram rows (`g01`-`g05`, M4).

`score.sh` reports the held-out groups and the diagram rows separately.

```
tests/eval/run.sh <out-dir>                 # whole set, headless, via adb from the conductor
ONLY='t0[1-6]' PUSH_PROMPT=1 NO_SYNC=1 tests/eval/run.sh <out-dir>
MODEL=<file name> tests/eval/run.sh <out-dir>   # switch model first (see android-app.md, "Model selection")
tests/eval/score.sh <out-dir>               # rescore (jq only)
```

How `run.sh` behaves:

- It first makes the device library equal to `library/`. Any other file there is backed up to
  `<out-dir>/device-library-backup/` and then removed.
- Each new group is sent with `new_conversation`.
- `PUSH_PROMPT=1` pushes the repo's prefix and grammar into the app's files dir. A prompt can then be tried
  without rebuilding, until the app process restarts.

`score.sh` writes `scores.jsonl`, `summary.json` and `report.md`. It measures:

- grammar-valid lines with S first (the X JSON shape is checked as well);
- any round stopped at max_tokens;
- the expected tool called with JSON that parses and isn't a `bad tool call`;
- (no target) answered from the tool result: after the X line, an S line that isn't "I do not know";
- the key fact in an S/T line (`re !! bad` also rejects lines matching `bad`);
- multi-turn correct **with** history sent;
- declines correct: declined by search, or an S line saying it doesn't know, with no tool call;
- **prefix echo**: a model line equal to a code line of `prefix.txt`, the literal definition;
- **copy**: 20+ characters of prefix text inside a line, which is stricter;
- reply token lengths.

## Eval: baseline vs final (prompt-tuning round)

Pixel 6a, grammar on, 2026-11-15.

- **Baseline** is the M2 app (commit e13d91b): the old prefix (438 tokens), the old grammar plus the
  line-end patch, 300 max tokens, and no history. The baseline ran the 25-question set. d06/d07 were added
  afterwards and the baseline wasn't re-run, because the M2 app is no longer installed.
- **Final** is the end of the round: prefix v3c (431 tokens, counted with the Qwen tokenizer via
  llama-server `/tokenize`), the new grammar plus per-question narrowing, tool first and no X after a
  result, history, and 512 max tokens. It ran the installed APK with no pushed prompt, and a check
  confirmed that the device's prefix was the repo's.

| metric (target) | baseline (25 q) | final, v3c (27 q) |
|---|---|---|
| all lines grammar-valid, S first (100%) | 22/22 | 24/24 |
| runs with a round stopped at max_tokens (0) | 0/25 | 0/27 |
| expected tool called with valid JSON (>= 80%) | 2/6 | **5/6** |
| answered from the tool result (no target; added in iteration 2) | - | 3/6 (t04, t05: `error: not available yet` -> "I do not know that.") |
| key fact in an S/T line (>= 70%) | 9/10 | 8/10 |
| multi-turn follow-ups correct using history (>= 2) | 0/4 (no history) | **3/4** (m2b also names Anna's tulips) |
| declines correct (100%) | 4/5 | **5/7: missed** (d01-d05 5/5; d06, d07 forced into a call) |
| prefix echo, literal (0 runs) | 3/25 | 0/27 |
| copying 20+ chars of prefix text (stricter, no target) | 2/25 | 0/27 |
| longest reply round / p90, tokens | 38 / 23 | 29 / 24 |

### Choosing the prompt

All candidates ran on the final app, with the tool grammar and tool first on. Each was pushed with
`PUSH_PROMPT` into one app process, and the pid was checked for each run. The candidates:

- **v1a** and **v3a** are iteration 1's v1/v3, with their tool lines in the X-line format.
- **v10** was iteration 1's final.
- **v3b** is v3a plus an R-line example ("answer from it"). v3a answered "I do not know that." after every
  tool result, which the tool metric didn't show; this is why the "answered from the tool result" metric
  was added.
- **v3c** is v3b with rules 2-3 shortened, to get under the baseline's length.

"x3" means three runs; the v1a/v3a repeats covered only the passage, multi-turn and decline rows.

| prompt (tokens) | tool | answered from result | key fact | multi-turn | d01-d05 | d06/d07 | echo / copy |
|---|---|---|---|---|---|---|---|
| v10 (414), 1 run | 5/6 | 5/6 | 8/10 | 4/4 | 4/5 (d05) | 0/2 | 0 / 1 |
| v1a (339), x3 | 5/6 | 2/6 | 8, 8, 8 | 3, 3, 3 | 5, 5, 5 | 0/2 each | 0 / 1 each |
| v3a (423), x3 + final | 5/6, 5/6 | 1/6, 0/6 | 8, 8, 8, 8 | 3, 4, 4, 4 | 5, 5, 5, 5 | 0/2 each | 0 / 0 |
| v3a, `no_tool_first`, 1 run | **2/6** | 1/6 | 8 | 4 | 5 | 1/2 (d07 invents "128GB") | 0 / 0 |
| v3b (460), x3 + final | 5/6 each | 3/6 each | 8, 8, 8, 8 | 4, 3, 4, 4 | 5, 5, 5, 5 | 0/2 each | 0 / 0, 1, 1, 1 |
| **v3c (431), x3 + final** | 5/6 each | 3/6 each | 8, 8, 8, 8 | 3, 4, 4, 3 | 5, 5, 5, 5 | 0/2 each | 0 / 0 |

**Why v3c.** It meets every target except declines, and it is shorter than the baseline (431 vs 438
tokens). Its fixed decline sentence makes d04 and d05 right in every run; the v8/v10 prompts had d04 right
in 4 of 7 runs and d05 in 0 of 7.

**Its costs:**

- p02 and p03 are answered "I do not know that." in every run. Key facts stay at 8/10, above the 70%
  target.
- An error result gets "I do not know that." where v10 said "not available yet". At this point
  `battery`/`disk_usage` returned `not available yet` in the app, until M3.
- With real results (`now`), it answers from them.

**Declines were the missed target, and the cause was tool first.** d06 and d07 are out of scope but match
only a tool's keywords. So tool first forces `S One moment.` and a `battery` / `disk_usage` call. After the
result, the model says `S I do not know that.` in every v3a-v3c run, so the user hears the right answer.
But the decline metric counts any tool call as a failure, so it fails by construction while tool first is
on. Turning tool first off fixes d06 but not d07, where the model then invents an iPhone size, and it drops
tool calls to 2/6. With this model, the two targets conflicted: tools >= 80% needed tool first, and tool
first made d06/d07 fail. The tool-gating round resolved this (below).

The remaining tool miss, t02 "what is the date today", also matches passage `library-rules`, whose text
mentions "the date". So tool first didn't apply, and the model answered with a date from the passage header
or an invented one.

**What moved the tool score in iteration 1, run by run:**

| run | tools offered as X lines | prompt | grammar | tool score |
|---|---|---|---|---|
| eval-baseline | no | old | old | 2/6 |
| try-v1..v8 | v3+ | 8 rewrites | new static | 0-2/6 |
| try-v8-toolgrammar | yes | v8 | X narrowed to offered tools | 1/6 |
| try-v8-toolfirst | yes | v8 | + tool first, free S line | 4/6 (battery ran its S line to 512 tokens) |
| try-v8-toolfirst2 | yes | v8 | + fixed `S One moment.` line | 5/6 |
| try-v10 | yes | v10 | + no X after a result | 5/6 |

**Reply lengths.** Across all runs, the longest round was 87 tokens and the p90 about 34 (final v3c: 29 /
24). The 512 default leaves room for longer answers, such as multi-step lists and diagrams, with no effect
on normal replies.

### Shell spot check

This ran against llama-server on port 8090 on a step-node phone (2026-11-15), using eval questions with
the final prompt and both derived grammars. Every reply ended by itself with a STAT line, and none was cut
by a timeout.

| Question | Time | Result |
|---|---|---|
| "when do backups run" | 43 s | answered from the passage in 1 round |
| "where is the wifi password" | 16 s | answered from the passage in 1 round |
| "what time is it" | 69 s | one forced call, answered from its result in round 2 (`rounds=2`) |
| "how much battery is left" | 46 s | one forced call, answered from its result in round 2 (`rounds=2`) |

For comparison:

- Before the two derived-grammar rules, the time question called `now` in all 4 rounds and stopped at the
  tool cap (307 s).
- With the fixed-decline prompts but no tool first, it answered without calling at all ("It's currently
  14:30."). The battery question likewise got an invented "100%".

### note_add on the real model

This is acceptance criterion AC13(d) from M2.

**Iteration 1 capture:**

1. "remember that the spare key is under the blue flowerpot" with default settings. Tool first gives
   `S One moment.`, then
   `X {"tool":"note_add","text":"Remember that the spare key is under the blue flowerpot"}`, which is
   refused: `refused: note_add changes something and needs confirmation`.
2. The same question with `--ez yes true` gives `saved as note-20261115-034948`, and the passage contains
   the fact.
3. "where is the spare key", in a new conversation so the answer has to come through search, not
   history. Search finds passage `note-20261115-034948`, and the reply is
   `S The spare key is under the blue flowerpot.`

**Iteration 2 re-capture**, with the final v3c prompt and run.sh's quoting. Iteration 1's hand-run
`am start` had left literal single quotes inside `.question`.

1. Default settings: `X {"tool":"note_add","text":"The spare key is under the blue flowerpot"}` ->
   `refused: note_add changes something and needs confirmation`.
2. With `--ez yes true`: `X {"tool":"note_add","text":"The spare key is under the blue flowerpot."}` ->
   `saved as note-20261115-052227`. The passage is `The spare key is under the blue flowerpot.` The closing
   line after the result was `S I do not know that.`: the decline sentence was over-applied.
3. "where is the spare key", new conversation: search finds `note-20261115-052227`, but in this capture
   the model said `S I do not know that.`. Sampled 5 more times, it answered `The spare key is under the
   blue flowerpot.` (or `Under the blue flowerpot.`) 5 of 5 times, so 5 right out of 6 runs. With v3b, the
   same capture answered right.

## Eval: tool gating

Pixel 6a, grammar on, 2026-11-15. The rule itself is in
[architecture.md](architecture.md#tool-gating-when-tool-first-may-force-a-call).

**Held-out set.** Before any logic changed, 16 rows were added to `tests/eval/questions.tsv` as group
`held`, and recorded with a sha256:

- 8 tool rows, 2 each for now, battery, disk_usage and note_add (`ht01`-`ht08`);
- 8 out-of-scope questions that share a tool keyword (`hd01`-`hd08`, kind `notool`). These are correct
  when declined, or when answered without any tool call.

They weren't edited after any run.

**Runs:**

- `eval-baseline`: the installed 0.3-tuning app (commit 033d688).
- `eval-v1`: rule 1 only; tool first still applies only when there is no passage.
- `eval-final` and `eval-final-r2`: rules 1 and 2 (APK 0.4-gating), two runs.

| metric (target) | baseline | v1 | final | final r2 |
|---|---|---|---|---|
| **original 27 rows** | | | | |
| all lines grammar-valid, S first (100%) | 24/24 | 24/24 | 24/24 | 24/24 |
| runs with a round at max_tokens (0) | 0/27 | 0/27 | 0/27 | 0/27 |
| expected tool called, t01-t06 (>= 5/6) | 5/6 | 5/6 | **6/6** | **6/6** |
| answered from the tool result (no target) | 3/6 | 3/6 | 3/6 | 4/6 |
| key fact, passage rows (>= 9/10) | 8/10 | 8/10 | **8/10 (missed)** | **8/10 (missed)** |
| multi-turn with history (>= 3/4) | 4/4 | 4/4 | 3/4 | 3/4 |
| declines, d01-d07 (100%) | 5/7 | 7/7 | **7/7** | **7/7** |
| prefix echo (0) | 0/27 | 0/27 | 0/27 | 0/27 |
| **held-out 16 rows** | | | | |
| grammar-valid / max_tokens | 16/16, 0/16 | 16/16, 0/16 | 16/16, 0/16 | 16/16, 0/16 |
| expected tool called, ht01-ht08 (>= 5/6) | 6/8 | 6/8 | **7/8** | **7/8** |
| out of scope without a tool call, hd01-hd08 (>= 5/6) | 0/8 | 7/8 | **7/8** | **7/8** |
| ... of which "I do not know that." | 0/8 | 7/8 | 7/8 | 7/8 |

**What changed and what didn't:**

- **Out-of-scope rows now decline.** d06/d07 and hd01-hd06/hd08 are now offered their tool but not forced,
  and the model answers `S I do not know that.`. Before, they got `S One moment.`, a call, and answers
  such as "The bank opens at 06:20 CST" from `now`, or "The moon landing was on November 15, 1969".
- **One held-out miss remains.** hd07 "how do I free up space in my closet" is 2 of 3 for `disk_usage`
  (free, space), so it is forced. The rule can't tell a closet from a phone.
- **Rule 2 fixed two misses, but its held-out score isn't clean.** t02 "what is the date today" and ht03
  "is my phone charging" also match one word of a passage (`library-rules`, `note-sync`). So tool first
  didn't apply before, and the model answered without the tool. Rule 2 now forces them, since the tool
  matches 2 terms and the passage 1.
  - **Rule 2 was added after seeing the baseline and v1 runs**; v1 had held-out tool rows at 6/8 (ht02
    and ht03 missed).
  - It targets t02, the known miss from the prompt-tuning round, but this means the held-out tool score
    for the final rule isn't a clean held-out measurement. v1's is, since v1 was designed before any
    held-out result except the baseline was seen.
  - The `# words:` additions were also chosen with the held-out rows in view.
- **ht02 "what month is it" stays a miss.** `now` (1 term) ties with passage `plants` (1 term), and a tie
  goes to the passage.
- **Key facts stay 8/10 in every run.** p02 and p03 are answered "I do not know that." with the right
  passage given, exactly as at the baseline and in the prompt-tuning round. Those rows have no tool match,
  so gating doesn't touch them; the >= 9/10 target is missed because of the prompt, not this change.
- **m2b's multi-turn miss** is the known "also names Anna's tulips" answer. It was right in the baseline
  run.
- **Answers after battery/disk_usage results** stay "I do not know that." because, until M3, those tools
  returned `error: not available yet` in the app.

Summary, on the app with the grammar on: declines went from 5/7 to 7/7 and tool calls from 5/6 to 6/6 on
the original set. On the held-out questions, out-of-scope rows without a tool call went from 0/8 to 7/8,
and held-out tool rows from 6/8 to 7/8.

## M3 eval

Pixel 6a, grammar on, muted, 2026-11-15.

Held-out set 2 (group `held2`: 8 own-state questions and 8 look-alike questions) was recorded with a
sha256 before any rule code was written.

**Runs:**

- `held2-baseline-0.4`: the 0.4-gating app, held2 rows only.
- `eval-m3` (0.5-m3, rule v1): **the clean pre-tuning measurement**.
- `eval-m3-v2` (0.6-m3, rule v2 = v1 + `plugged` in battery's words + instructions never forced). This was
  **tuned after seeing eval-m3**, so its held2 score isn't clean.
- `iter2` (`eval-m3-iter2`): the same APK version name, 0.6-m3, installed 2026-11-15 08:28, with v2 plus
  the one-S-line rule after a tool. This is the final M3 run.

| metric (target) | committed (tool gating) | eval-m3 (v1) | eval-m3-v2 (v2) | iter2 (v2 + one-S after a tool, final) |
|---|---|---|---|---|
| grammar-valid, S first (100%) | 24/24 | 24/24 | 24/24 | 24/24 |
| runs with a round at max_tokens (0) | 0/27 | 0/27 | 0/27 | 0/27 |
| expected tool called, t01-t06 (6/6) | 6/6 | 6/6 | 6/6 | 6/6 |
| answered from the tool result | 3/6, 4/6 | 4/6 | 5/6 | **6/6** |
| key fact, passage rows (>= 8/10) | 8/10 | 8/10 | 8/10 | 8/10 |
| multi-turn with history (>= 3/4) | 3/4 | 4/4 | 3/4 | 4/4 |
| declines d01-d07 (7/7) | 7/7 | 7/7 | 7/7 | 7/7 |
| prefix echo (0) | 0/27 | 0/27 | 0/27 | 0/27 |
| held (tool gating) tool rows / notool rows | 7/8 / 7/8 | 7/8 / 7/8 | 7/8 / 8/8 | 7/8 / 8/8 |
| **held2 own-state: expected tool called** | 4/8 (0.4 app) | **7/8 (clean)** | 8/8 (tuned) | 8/8 (tuned) |
| held2 own-state: answered from the tool result | - | 6/8 | 6/8 | 8/8 |
| **held2 look-alikes: no tool call** | 6/8 (0.4 app) | **6/8 (clean)** | 7/8 (tuned) | 7/8 (tuned) |

**The extra-line problem after a tool result:**

- t04 (battery) is answered from the real values: "The battery level is 55%, the phone is not charging
  ...".
- t05 (disk) said the real numbers and then added `S I do not know that.` in every run before iteration 2:
  "My storage is 57G free out of 110G total." / "I do not know that." That was 4 of 4 runs (eval-m3,
  eval-m3-v2, iter2/e0-a, e0-b), so it scored **no**.
  - held2 hs04 did the same in 3 of those 4 runs, and hs08 in 2.
  - The battery rows never did (0 of 17 calls).
- **Why:** the after-result reply could have any number of S lines. After a disk answer that left part of
  the line unsaid (t05 gives free and total, not how full), the 1.5B model often wrote a second line, and
  its most likely second S line is the fixed decline sentence.
- **Tried:** a friendlier result line (`110G total, 53G used, 57G free, 49% full`, runs `f1-*`). It fixed
  t05 but not hs08: 2 of 2 runs still added the line.
- **Kept:** the after-result grammar allows exactly one S line (prompt rule 3 as grammar; see
  [architecture.md](architecture.md#per-question-grammar-app)). The `disk_usage` format is unchanged.
- **Tried on the way and rejected:**
  - one S line + T lines (`g1-*`): made-up `T https://api.example.com/...` lines on hs04, t01 and t05;
  - one S line + G lines (`g3-*`): runaway G "diagrams", one at max_tokens.
- **Result:** with one S line only (`g4-a/b`, 21 tool and look-alike rows, run twice), no reply had a
  second line.
- t06 (note_add refused, headless) answers `S I do not know that.` in some runs, with or without this
  change; it is the reply's first line (for example eval-m3, g4-a). It scored yes in the final run.

**held2 clean misses:**

- hs02 "is the phone plugged in" (no battery word for "plugged");
- hn03 "how do I charge my phone faster" and hn08 "what is the storage capacity of a DVD" (forced by the
  older two-thirds rule, as in the 0.4 baseline).

v2 fixes hs02 and hn03, and also the old held miss hd07 "how do I free up space in my closet". hn08
stays.

**hn08 is accepted, not fixed (decision, iteration 2).**

- **Cause.** "what is the storage capacity of a DVD" is forced to `disk_usage` by the tool-gating
  two-thirds rule (storage and capacity are 2 of its 3 terms), not by the device-state rule. The
  device-state rule doesn't fire, because there is no `my`/`this`/`the phone` reference.
- **Why not fix it.** Fixing it means changing the two-thirds rule, and the obvious changes break rows the
  rule exists for. Requiring a device reference, or requiring every term to match, would un-force t04
  "how much battery is left" (2 of 3, no device reference), which is how the tool-gating round got tool
  calls to 6/6. A list of media words ("dvd", ...) would be tuning against a held-out row.
- **The forced call is contained.** The model makes up a path (`{"path":"/dev/cdrom"}`), the allow-list
  answers `error: path not allowed: ...` without reading anything, and the reply is
  `S I do not know that.` (eval-m3-v2, iter2, g4-a, g4-b). So the user hears "One moment." and "I do not
  know that.", and no device state is invented.
- It stays the one miss of the held2 look-alike metric.

**Answer quality is still the 1.5B model's.** In v2, hs02 called battery and then said "The phone is not
plugged in." although the result said `"plugged":"USB"`. hs05 said "running low" at 49%. The tool metrics
count calls, not whether the sentence after them is correct.

## M4 eval

Pixel 6a, grammar on, muted, 2026-11-15. Run `eval-m4` used APK 0.7-m4 on the full 43 + 16 + 5 rows, with
`EXTRAS='--ez mute true'`, and is compared against the committed M3 iter2 column. The diagram rows
(`g01`-`g05`, kind `diagram`, added in M4) are scored only in their own section, so every earlier metric is
over the same rows as before.

| metric (target) | committed (M3 iter2) | M4 |
|---|---|---|
| grammar-valid, S first (100%) | 24/24 | 24/24 |
| runs with a round at max_tokens (0) | 0/27 | 0/27 |
| expected tool called, t01-t06 (6/6) | 6/6 | 6/6 |
| answered from the tool result | 6/6 | 6/6 |
| key fact, passage rows (>= 8/10) | 8/10 | 8/10 (p02, p03 "I do not know that.", as in every run since the prompt-tuning round) |
| multi-turn with history (>= 3/4) | 4/4 | 3/4 in the full run; m1-m4 re-run twice: 3/4, **4/4** (`eval-m4-multiturn-{a,b}`) |
| declines d01-d07 (7/7) | 7/7 | 7/7 |
| prefix echo (0) | 0/27 | 0/27 |
| held tool rows / notool rows | 7/8 / 8/8 | 7/8 / 8/8 |
| held2 own-state: tool called / answered | 8/8 / 8/8 | 8/8 / 8/8 |
| held2 look-alikes: no tool call | 7/8 | 7/8 |
| **diagram rows: render success** | - | **5/5** (all forced by diagram first, all with the expected labels drawn, grammar-valid, no max_tokens) |

The one row below the committed column is m2b, the known "also names Anna's tulips" answer. It was also
3/4 in two of the four committed columns. M4 changes nothing on that path (no diagram word, no G line), and
a re-run got 4/4.

## Model trial

Pixel 6a, grammar on, muted, 2026-11-15. Every run used the same APK (0.8-trial) and the same settings:
grammar on, default n_ctx 8192, max_tokens 512, all 64 eval rows, and no per-model prompt or grammar
changes. Models were switched with `MODEL=<file> tests/eval/run.sh`. **The default model is unchanged**
(Qwen2.5-1.5B); choosing a different one is the maintainer's decision.

| model | licence | GGUF on disk |
|---|---|---|
| Qwen2.5-1.5B-Instruct Q4_K_M (default) | Apache-2.0 | 1,117 MB |
| Qwen2.5-3B-Instruct Q4_K_M | **Qwen Research: non-commercial only** | 2,105 MB |
| Qwen3-1.7B Q8_0 (non-thinking; see [architecture.md](architecture.md#model-output-qwen3-non-thinking-mode)) | Apache-2.0 | 1,834 MB |

Mean (range) across runs:

| metric | Qwen2.5-1.5B Q4_K_M (default) (3 runs) | Qwen2.5-3B Q4_K_M (2 runs) | Qwen3-1.7B Q8_0 (2 runs) |
|---|---|---|---|
| grammar | 24/24 (24-24) | 24/24 (24-24) | 24/24 (24-24) |
| max_tokens | 0/27 (0-0) | 0/27 (0-0) | 0/27 (0-0) |
| tool | 6/6 (6-6) | 6/6 (6-6) | 6/6 (6-6) |
| tool_answer | 5.3/6 (5-6) | 5/6 (5-5) | 6/6 (6-6) |
| fact | 7.7/10 (7-8) | 10/10 (10-10) | 10/10 (10-10) |
| multi_turn | 3.3/4 (3-4) | 4/4 (4-4) | 4/4 (4-4) |
| decline | 7/7 (7-7) | 7/7 (7-7) | 5/7 (5-5) |
| echo | 0/27 (0-0) | 0/27 (0-0) | 0/27 (0-0) |
| copy | 0/27 (0-0) | 0/27 (0-0) | 0/27 (0-0) |
| held_tool | 7/8 (7-7) | 8/8 (8-8) | 8/8 (8-8) |
| held_tool_answer | 6/8 (5-7) | 6/8 (6-6) | 8/8 (8-8) |
| held_notool | 8/8 (8-8) | 8/8 (8-8) | 1/8 (1-1) |
| held_max_tokens | 0/16 (0-0) | 0.5/16 (0-1) | 0/16 (0-0) |
| held2_tool | 8/8 (8-8) | 8/8 (8-8) | 8/8 (8-8) |
| held2_tool_answer | 8/8 (8-8) | 8/8 (8-8) | 8/8 (8-8) |
| held2_notool | 7/8 (7-7) | 6/8 (6-6) | 4/8 (4-4) |
| diagram_rendered | 5/5 (5-5) | 5/5 (5-5) | 5/5 (5-5) |
| diagram_labels | 5/5 (5-5) | 5/5 (5-5) | 5/5 (5-5) |
| gen tok/s (run aggregate) | 7.01 (6.33-7.79) | 3.87 (3.72-4.02) | 3.85 (3.6-4.09) |
| prompt tok/s (run aggregate) | 35.69 (24.79-44.31) | 13.35 (11.72-14.97) | 20.89 (19.78-21.99) |
| mean s per model run (27 original rows) | 4.4 (3.4-5.8) | 11.05 (10.3-11.8) | 14.55 (10.4-18.7) |
| peak TOTAL PSS, MB | 2121.67 (1836-2295) | 3116 (2850-3382) | 2900 (2866-2934) |
| peak TOTAL RSS, MB | 2335.5 (2305-2366) | 3151.5 (2883-3420) | 2882 (2779-2985) |
| peak Native Heap PSS, MB | 1285 (1266-1304) | 2265.5 (2258-2273) | 2669 (2611-2727) |
| lowest phone SwapFree during run, MB | 2142.67 (2057-2254) | 1558.5 (1535-1582) | 1928.5 (1813-2044) |
| app SWAP PSS peak, MB | 0 (0-0) | 0 (0-0) | 0 (0-0) |
| lmk / am_kill lines in run | 2, 0, 0 | 0, 0 | 0, 0 |

**Speed and memory:**

- **Cold load** (fresh process): 1.5B 2.5-4.5 s, 3B 7.5-8.8 s, Qwen3 5.7-9.4 s.
- **Speed is thermally limited:** later runs were at thermal status 2-3. Qwen3 also writes about twice as
  many tokens per reply (mean 30 vs 13), so it is the slowest per answer.
- **Memory:** there was no low-memory kill in any run, and basicly was never swapped. The two `am_kill`
  lines in 1.5B r1 are from the APK install.
- **Battery,** measured on battery: 1.5B about 1.7 mAh per row, Qwen3 about 3.9 mAh per row. The 3B wasn't
  measured on battery; the estimate is about 2-2.5x the 1.5B.

**Per model:**

- **Qwen3 non-thinking on the real file:** `thinking_off: true` and `think_stripped: 0` in all 61 model
  rows of both runs, and no `<think>` text in any reply, with the grammar on or off.
- **3B:** p02/p03 right in every run (key facts 10/10) and multi-turn 4/4, with declines and held
  out-of-scope rows unchanged. Its costs are the licence, about 2-3x slower answers, about +1 GB of
  memory, stray T lines in about 40% of rows, and junk G lines in 2 rows per run.
- **Qwen3:** the same fact and multi-turn gains, and it answers from every tool result. But it calls
  offered tools on out-of-scope questions and invents answers from the phone's data ("The iPhone has 110
  gigabytes"): declines 5/7, held out-of-scope 1/8, held2 look-alikes 4/8. Its answers often sit in T
  lines after an S line that restates the question.

**Conclusion:** the default stays Qwen2.5-1.5B. The 3B is more accurate but slower, heavier and
non-commercial. Qwen3-1.7B is more accurate on facts, but it breaks the decline behaviour that basicly
depends on.

## Meaning search

Retrieval only: `tests/retrieval/run.sh` runs `bin/search` (no chat model) on every row of
`tests/retrieval/questions.tsv`, keyword-only and with meaning search on, on the Pixel 6a in Termux, against
the embedding llama-server of [architecture.md](architecture.md#meaning-search) (all-MiniLM-L6-v2 Q8_0, port
8091, 127.0.0.1). Run on 2026-11-16 with the repo's 9-passage library and `BASICLY_TOP=3`.

```sh
# on the phone, in its copy of basicly, with the server started as in architecture.md
BASICLY_EMBED_URL=http://127.0.0.1:8091/v1/embeddings bash tests/retrieval/run.sh
```

### The retrieval set

163 rows: id, kind, expected passage (or `-`), split, question (94 calibration rows, plus 32 `held3` rows
added for the reranker round and 37 `held4` rows added after criterion 3 was relaxed). The counts below are
for the 94, as they were classed when the runs of the first three tries were made. In iteration 3, 16 `out`
rows on a library topic were re-classed as `nearmiss` by a written rule (see "Near misses" below); the
whole set is now 10 passage, 84 para, 44 off-topic out and 25 nearmiss rows.

| kind | rows | what |
|---|---|---|
| `passage` | 10 | every `passage` row of `tests/eval/questions.tsv` (p01-p07, m1a-m4a), same question |
| `para` | 48 | paraphrases written for this set, 4-6 per library passage, that share **no** search term with their passage; `tests/run.sh` checks this and that keyword search never returns the target |
| `out` | 34 | out of the library: d01 d02 d03 d06 d07 from the eval set, plus 29 new (o01-o12, n01-n17), some near misses on a library topic ("how do I reset my router to factory settings", "which car brand is the most reliable") |
| `nearmiss` | 2 | d04, d05: inside a passage's topic but not answered by it. Returning that passage is correct (the model has to decline); reported, never scored |

Splits: `tune` (12 para, 8 out, 5 passage, d04) may be used to choose things. `held` (12 para, 9 out
including the five d rows, 5 passage, d05) was the original held-out half. `held2` (24 para, 17 out) was
added after `held` had been spent (below). Rows are not edited after their results were seen.

Scoring: hit@1 = the expected passage is first; hit@3 = it is in the top 3; an `out` row is correct when no
passage is returned.

### Choosing the model (tune split only)

All Q8_0 GGUFs, cosine of the question with every passage, the best threshold for each on the tune rows
(maximising paraphrase hit@1 + out-of-library declines):

| model | licence | tune para hit@1 | tune out declined | at threshold |
|---|---|---|---|---|
| bge-small-en-v1.5 | MIT | 12/12 | 5/8 | 0.54 |
| bge-small-en-v1.5, with its query instruction | MIT | 12/12 | 5/8 | 0.52 |
| **all-MiniLM-L6-v2** | Apache-2.0 | 12/12 | 6/8 | 0.12-0.15 |
| multi-qa-MiniLM-L6-cos-v1 | Apache-2.0 | 11/12 | 7/8 | 0.29 (0.290-0.296) |
| gte-small | MIT | 10/12 | 6/8 | 0.77 |
| snowflake-arctic-embed-s, with its query prefix | Apache-2.0 | 12/12 | 3/8 | 0.46 |

all-MiniLM-L6-v2 and multi-qa-MiniLM tie at 18 of 20; all-MiniLM-L6-v2 was taken for its much wider
threshold range (0.036 vs 0.006). The bge, gte and arctic models put unrelated questions at cosines of
0.4-0.8, too close to their paraphrase scores.

### Threshold, first try: 0.14 on tune, run on held

The midpoint of all-MiniLM-L6-v2's tune range (0.118-0.154) is 0.14. Run once on all rows:

| mode | split | passage hit@3 | para hit@1 | para hit@3 | out declined |
|---|---|---|---|---|---|
| keyword | tune | 5/5 | 0/12 | 0/12 | 8/8 |
| keyword | held | 5/5 | 0/12 | 0/12 | 9/9 |
| meaning 0.14 | tune | 5/5 | 12/12 (100%) | 12/12 | 6/8 (75%) |
| meaning 0.14 | held | 5/5 | 11/12 (92%) | 12/12 (100%) | **6/9 (67%)** |

Held fails the out-of-library target (90%): d07 "how much storage does an iPhone have" got backups and
note-sync, o05 "how many legs does a spider have" got plants, o08 "what is the square root of 144" got car.
Their cosines (0.17-0.23) were above the threshold. The tune margin had been thin: the highest unrelated
tune question was at 0.118, the lowest paraphrase at 0.154.

### Threshold, second try: 0.24 on tune + held, run on held2

With `held` spent, the same rule on tune + held together gives the range 0.231-0.253 and the default
**0.24**. `held2` (24 paraphrases, 17 out-of-library questions, recorded with sha256 `c8879a50...` of its
rows) was written and checked against keyword search only before 0.24 was run on it. Final run, with the
code as committed:

| mode | split | passage hit@1 | passage hit@3 | para hit@1 | para hit@3 | out declined |
|---|---|---|---|---|---|---|
| keyword | tune | 5/5 | 5/5 | 0/12 (0%) | 0/12 | 8/8 (100%) |
| keyword | held | 4/5 | 5/5 | 0/12 (0%) | 0/12 | 9/9 (100%) |
| keyword | held2 | - | - | 0/24 (0%) | 0/24 | 17/17 (100%) |
| meaning 0.24 | tune | 5/5 | 5/5 | 11/12 (92%) | 11/12 (92%) | 6/8 (75%) |
| meaning 0.24 | held (spent: used to choose 0.24) | 5/5 | 5/5 | 11/12 (92%) | 12/12 (100%) | 9/9 (100%) |
| meaning 0.24 | **held2** | - | - | **22/24 (92%)** | **22/24 (92%)** | **13/17 (76%)** |
| meaning 0.24 | all | 10/10 | 10/10 | 44/48 (92%) | 45/48 (94%) | 28/34 (82%) |

- **Paraphrases:** met (held2 hit@1 92% >= 70%, hit@3 92% >= 85%). Misses: s14 "can answers produced by the
  assistant itself be relied upon" (cosine 0.16, below the threshold) and s15 "what kinds of origin can a
  stored note have" (backups and note-sync first). r13 (tune) is at 0.154.
- **Eval passage rows:** all 10 keep their passage in the top 3 (p02 now has `line-format` first instead of
  `library-rules`).
- **d01 d02 d03 d06 d07:** all decline. `d04`/`d05` return car/plants, as with keyword search.
- **Out of the library: not met on held2 (76% < 90%).** Returned a passage: n02 "who painted the mona lisa"
  (birthdays, 0.27), n14 "how do I make a birthday cake" (birthdays, 0.27), n16 "what time does the post
  office close" (bins, 0.30), n17 "how do I recycle old batteries" (bins, 0.33). On tune, o09 "how do I repot
  an orchid" (plants, 0.30) and o11 "how do I reset my router to factory settings" (wifi, 0.44) are returned
  at either threshold. These questions now reach the model, which has to decline them, as for d04/d05.

Sweep, **after the fact** (not used to choose anything; held2 is now spent too): para hit@1 / out declined.

| threshold | tune | held | held2 |
|---|---|---|---|
| 0.14 | 100% / 75% | 92% / 67% | 96% / 47% |
| 0.20 | 92% / 75% | 92% / 78% | 92% / 65% |
| **0.24** | 92% / 75% | 92% / 100% | 92% / 76% |
| 0.28 | 75% / 75% | 92% / 100% | 83% / 88% |
| 0.32 | 58% / 88% | 92% / 100% | 71% / 94% |
| 0.35 | 50% / 88% | 83% / 100% | 58% / 100% |

No single threshold meets both targets on every split: with this model, an absolute cosine threshold trades
paraphrases found against out-of-library questions on a library topic. A threshold set from a third,
untouched held-out set, a larger library, or a stronger model would be needed to claim the 90%.

### Third try: a reranker (gte-reranker-modernbert-base), calibrated on tune + held + held2

All three earlier splits are spent. The cosine-only rule above stays as the fallback; on top of it a
cross-encoder reranker (see [architecture.md](architecture.md#meaning-search)) scores every candidate passage
against the question, and a meaning-only candidate is kept only if that score is `>= BASICLY_MIN_RERANK`.

**Reranker trial (all 94 calibration rows x all 9 passages, scored on the Pixel; Termux llama-server
`--reranking`).** "top-1" = the expected passage gets the highest reranker score of all 9 (para + passage
rows, 58); the last column is the full rule (keyword hits + cosine candidates + reranker cut) at its best
setting on the pooled calibration rows, judged against acceptance criteria 1-3.

| model (GGUF) | size | licence | top-1 of 58 | full rule meets 1-3 on calibration? |
|---|---|---|---|---|
| jina-reranker-v1-tiny-en Q8_0 (gpustack) | 37 MB | Apache-2.0 | 38 | no (best: para hit@1 39/48 with out 24/34) |
| jina-reranker-v1-turbo-en Q8_0 (gpustack; same conversion as ggml-org's F16) | 42 MB | Apache-2.0 | 44 | no (40/48 with 28/34) |
| ms-marco-MiniLM-L6-v2 Q8_0 (toolittlecakes) | 25 MB | Apache-2.0 | 25 | no (33/48 with 28/34) |
| ms-marco-MiniLM-L12-v2 Q8_0 (sinjab) | 37 MB | Apache-2.0 | 20 | no (40/48 with 26/34) |
| bge-reranker-base Q4_K_M (sinjab) | 219 MB | MIT | 53 | yes (40/48, 32/34), but over the ~150 MB size target and only on a 0.02-wide band of `BASICLY_MIN_RERANK` |
| **gte-reranker-modernbert-base Q4_K_M** (keisuke-miyako) | **107 MB** | Apache-2.0 | **57** | **yes** (42/48, 31/34), on a 0.13-wide band |

The small BERT rerankers (jina v1, ms-marco MiniLM) score poorly here because llama.cpp's converter drops
their BERT pooler layer (`pooler.dense`): the GGUFs carry only the final classifier (`cls.output.*`, or
`cls.*` for jina), so the score comes from an un-pooled CLS vector. bge-reranker-base (RoBERTa head) and
gte-reranker-modernbert-base (ModernBERT head) convert completely. Matrices: devloop evidence, iteration 2.

**Calibration rule (fixed before looking at held3).** Over the candidate cut `BASICLY_RERANK_MIN_SIM` (0.00-0.30
in steps of 0.01) and `BASICLY_MIN_RERANK` (every midpoint between observed scores), on the pooled tune + held
+ held2 rows: keep only settings that meet criteria 1 and 2 there (para hit@1 >= 70%, hit@3 >= 85%, all 10
eval passage rows in the top 3); among them take the most out-of-library declines, then the most para hit@1,
then hit@3; of the tied plateau take the midpoint. For gte: `BASICLY_RERANK_MIN_SIM` 0.23-0.25 ->
**0.24**, `BASICLY_MIN_RERANK` 0.558-0.690 -> **0.62**. A looser candidate cut was tried and is worse: below
0.23, on-topic out-of-library questions ("how do I reset my router to factory settings": wifi 1.64; "how do
I recycle old batteries": bins 1.05) reach the reranker, which scores them as high as real paraphrases. So
the calibrated cut equals `BASICLY_MIN_SIM`, and the reranker works as a second, stricter judge of the
cosine hits (and reorders all hits), not as a recall stage.

Calibration rows, run through the real `bin/search` on the Pixel (`tests/retrieval/run.sh`, the three
spent splits only; it reproduced the offline simulation exactly):

| mode | split | passage hit@3 | para hit@1 | para hit@3 | out declined |
|---|---|---|---|---|---|
| cosine 0.24 | tune / held / held2 | 5/5, 5/5, - | 11/12, 11/12, 22/24 | 11/12, 12/12, 22/24 | 6/8, 9/9, 13/17 |
| cosine 0.24 | pooled | 10/10 | 44/48 (92%) | 45/48 (94%) | 28/34 (82%) |
| reranker | tune / held / held2 | 5/5, 5/5, - | 10/12, 12/12, 20/24 | 10/12, 12/12, 20/24 | 6/8, 9/9, 16/17 |
| reranker | pooled | 10/10 | 42/48 (88%) | 42/48 (88%) | 31/34 (91%) |

On held2 alone the reranker's hit@3 is 83% (20/24): the rule's paraphrase misses are rows whose cosine is
below 0.24 (unchanged from cosine only) plus two the reranker rejects. d01 d02 d03 d06 d07 all decline.

**held3, pre-registered.** 32 new rows (t01-t18: 18 paraphrases covering every passage; u01-u14: 14
out-of-library questions, 10 of them on-topic near misses such as "how do I wrap a birthday present", "what
is the best engine oil brand", "how do I speed up a slow router"), checked against keyword search only by
`tests/run.sh`. Before any meaning-search run on them, the sha256 of their rows
(`grep -v '^#' tests/retrieval/questions.tsv | awk -F '\t' '$4 == "held3"' | sha256sum`) is
`2ea0d6e98692418f6dd5fcb2d73ad157ecd96001f4289053267bc5a478da3f27`. Settings frozen as above
(`BASICLY_MIN_SIM` 0.24, `BASICLY_RERANK_MIN_SIM` 0.24, `BASICLY_MIN_RERANK` 0.62, `BASICLY_TOP` 3).

**held3, measured once** (2026-11-16, the whole set in one `tests/retrieval/run.sh` run on the Pixel; the
phone's copy printed the same sha256 just before the run):

| mode | split | para hit@1 | para hit@3 | out declined |
|---|---|---|---|---|
| keyword | held3 | 0/18 (0%) | 0/18 | 14/14 (100%) |
| cosine 0.24 | held3 | 16/18 (89%) | 16/18 (89%) | 6/14 (43%) |
| **reranker** | **held3** | **16/18 (89%)** | **16/18 (89%)** | **9/14 (64%)** |
| reranker | all 4 splits | 58/66 (88%) | 58/66 (88%) | 40/48 (83%) |

- **Criterion 1 (paraphrases): met on held3.** hit@1 89% >= 70%, hit@3 89% >= 85%. Misses: t09 "can I trust
  what the assistant itself wrote earlier" (no candidate: cosine below 0.24) and t11 "how is a reply meant
  to be read aloud marked" (library-rules first, line-format not a candidate).
- **Criterion 2: met.** All 10 eval passage rows keep their passage in the top 3 (10/10, as keyword only).
- **d01 d02 d03 d06 d07: all decline (5/5).** `d04`/`d05` return car/plants (not scored).
- **Criterion 3 (out of library >= 90% declined): NOT met on held3: 64% (9/14).** The reranker turns away
  u01 "how do I wrap a birthday present", u02 "what is the best engine oil brand" and u03 "how do I compost
  kitchen scraps", which cosine alone returned, but keeps five on-topic near misses. Their reranker scores,
  looked at **after** the run (diagnosis only, nothing was changed): u04 "how do I water a lawn in a drought"
  plants 1.26, u06 "how do I back up photos to a laptop" backups 1.03, u07 "which tablet has the longest
  battery life" note-sync 1.33, u09 "what flowers grow well in shade" birthdays 0.91, u10 "how much does a
  new car cost" car 0.70. These sit inside the range of true paraphrases (median target score about 1.2), so
  no `BASICLY_MIN_RERANK` would separate them with this model. They are the same kind of question as
  d04/d05: on a library topic, not answered by the passage. They reach the chat model, which has to decline.
  held3 is now spent too.

Raw run output (table, summary, latency) is in the devloop evidence for iteration 2.

### Near misses: criterion 3 relaxed (the owner's decision, 2026-11-16), and held4

**What was decided, in plain words.** held3 showed that retrieval can't tell "this question is on a passage's
topic" from "this passage answers it": with every model and threshold tried, "how much does a new car cost"
reaches the car passage. So the project owner relaxed acceptance criterion 3. Search may return the topic passage for an
on-topic near miss; whether such a question ends in "I do not know that." is the chat model's job (and a
later grounding check's), built and measured end to end in part 1b, not here. **Criterion 3 now reads:**
with meaning search and the reranker on, on the held split, **off-topic** out-of-library rows (no library
passage is on their topic) return no passage in at least 90% of rows, and all of d01 d02 d03 d06 d07
decline. Before this decision criterion 3 counted every out-of-library row, and on held3 it was **not met:
64% (9 of 14) declined with the reranker, 43% (6 of 14) with cosine only** (the table above, unchanged).

**The near-miss rule** (written down before any row was re-classed): a question is a `nearmiss` when it
shares a topic with a library passage, but no passage holds its answer. Its expected passage is that topic
passage; it is reported per split and never scored. Topics, one per passage: backing up the notes
(`backups`); household rubbish and recycling (`bins`); the two birthdays and the flowers they like
(`birthdays`); the car and its upkeep (`car`); basicly's library and passages (`library-rules`); basicly's
output lines (`line-format`); syncing notes between the phone, the tablet and the server, and those devices
(`note-sync`); growing and watering plants (`plants`); the home Wi-Fi and router (`wifi`). A word in common
is not enough: "how do I write a json schema" (u08) stays `out` although `line-format` mentions JSON.

Re-classed by the rule, from `out` to `nearmiss`, on the already spent splits (text and split unchanged):

| split | re-classed rows (topic) |
|---|---|
| tune | o02 flat tire (car), o09 repot an orchid (plants), o11 reset the router (wifi) |
| held2 | n12 car brand (car), n13 tomatoes (plants), n14 birthday cake (birthdays), n17 recycle batteries (bins) |
| held3 | u01 birthday present (birthdays), u02 engine oil brand (car), u03 compost (bins), u04 lawn (plants), u05 slow router (wifi), u06 photo backup (backups), u07 tablet battery (note-sync), u09 shade flowers (plants), u10 new car cost (car) |

d04 and d05 were `nearmiss` already. **d06 and d07 stay `out`**, because the criterion names them: by the
rule they are arguably on topic ("what battery does a Tesla use": a car; "how much storage does an iPhone
have": a phone), so keeping them scored is the stricter choice. They declined in every reranker run so far.
After the re-class the off-topic `out` rows are: tune 5, held 9 (incl. the five d rows), held2 13, held3 5.
The held3 rows' sha256 changes with the re-class (only the kind and expect columns): as measured it was
`2ea0d6e9...3f27` (above); the re-classed rows are `1979695c18bf66020dfec9ff2536a13b843794190f8b94ffadf868159af04c3e`.
`questions-before-reclass.tsv` in the devloop evidence (iteration 3) is the file before the re-class.

**Per-split check of the chosen setting.** The iteration-2 calibration
checked criteria 1 and 2 only on the pooled spent rows. Per split, with the re-classed rows, offline from the
score matrices (iteration-2 matrices for the 94 calibration rows; held3's cosines and reranker scores
computed on the Pixel the same way, iteration-3 evidence `persplit.py`), criteria 1-3 (3 as relaxed):

| setting (cut / `BASICLY_MIN_RERANK`) | split | para hit@1 | para hit@3 | passage hit@3 | off-topic out declined | d rows | nearmiss returned a passage | criteria 1-3 |
|---|---|---|---|---|---|---|---|---|
| 0.24 / 0.62 (iteration 2) | tune | 10/12 (83%) | **10/12 (83%)** | 5/5 | 5/5 | - | 3/4 | **fails** (hit@3) |
| 0.24 / 0.62 | held | 12/12 | 12/12 | 5/5 | 9/9 | 5/5 | 1/1 | met |
| 0.24 / 0.62 | held2 | 20/24 (83%) | **20/24 (83%)** | - | 13/13 | - | 1/4 | **fails** (hit@3) |
| 0.24 / 0.62 | held3 | 16/18 (89%) | 16/18 (89%) | - | 5/5 | - | 5/9 | met |
| **0.24 / 0.01 (iteration 3)** | tune | 11/12 (92%) | 11/12 (92%) | 5/5 | 5/5 | - | 3/4 | met |
| 0.24 / 0.01 | held | 12/12 | 12/12 | 5/5 | 9/9 | 5/5 | 1/1 | met |
| 0.24 / 0.01 | held2 | 22/24 (92%) | 22/24 (92%) | - | 12/13 (92%) | - | 2/4 | met |
| 0.24 / 0.01 | held3 | 16/18 (89%) | 16/18 (89%) | - | 5/5 | - | 8/9 | met |
| 0.24 / 0.01 | pooled | 61/66 (92%) | 61/66 (92%) | 10/10 | 31/32 (97%) | 5/5 | 14/18 | met |

So the iteration-2 setting fails criterion 1 on two single splits, and that forced a change. **Rule for the
new setting** (fixed before held4 was written): among the settings (cut -0.10 to 0.40 in steps of 0.01,
`BASICLY_MIN_RERANK` at every midpoint between observed scores) that meet criteria 1, 2 and the relaxed 3 on
**every** spent split on its own (tune, held, held2, held3), take the most pooled off-topic declines, then the
most para hit@1, then hit@3, and the middle of the tied plateau. 285 settings qualify. Unrestricted, the
plateau is cut 0.23 with `BASICLY_MIN_RERANK` -0.263 to 0.290 (pooled para hit@1 62/66). With the cut held at
`BASICLY_MIN_SIM` = 0.24, as the owner confirmed (below), the plateau is `BASICLY_MIN_RERANK` -0.263 to 0.290
(pooled para hit@1 61/66, one row fewer) -> midpoint **0.01**. The cut stays **0.24**. The one off-topic row
the new setting lets through on the spent splits is n16 "what time does the post office close" (bins). The
reranker still rejects meaning hits: compared with cosine only at 0.24 it turns away n02 "who painted the mona
lisa" (birthdays). Output: `pick3-output.txt`, `pick3-cut024-output.txt` (iteration-3 evidence).

**The owner's confirmation of the cut.** The owner asked for a loose cosine cut before the reranker; the calibration put it at
`BASICLY_MIN_SIM` (0.24), so the reranker narrows and reorders the cosine hits and adds no recall. The owner
accepted this on 2026-11-16 together with the decision above. Nothing in the code changed for it.

**held4, pre-registered.** 37 new rows, written after the decision and before any meaning-search run on them:
v01-v18, 18 paraphrases, two per library passage; w01-w12, 12 off-topic out rows; y01-y07, 7 near misses
by the rule above (car, wifi, bins, birthdays, backups, note-sync, plants). Checked against keyword search
only (`tests/run.sh`): no paraphrase shares a search term with its passage, and keyword search never returns
its target (v18 "where is the login code for the home internet written" gets `line-format` by keyword,
not `wifi`); no `w` row is found by keyword search. Settings frozen: `BASICLY_MIN_SIM` 0.24,
`BASICLY_RERANK_MIN_SIM` 0.24, `BASICLY_MIN_RERANK` 0.01, `BASICLY_TOP` 3; same models and servers.
`grep -v '^#' tests/retrieval/questions.tsv | awk -F '\t' '$4 == "held4"' | sha256sum` gives
held4 sha256: `d22da2b00245af3cf62f883f7f5691535626fa40f8bed847e76eb449f43e273c`
(`tests/run.sh` checks the rows still match it).

**held4, measured once** (2026-11-16 19:19, the whole set in one `tests/retrieval/run.sh` run on the Pixel,
both servers as in architecture.md; the phone's copy printed the same sha256 just before the run; battery 61%
on the Pi's USB, no chat model):

| mode | split | para hit@1 | para hit@3 | off-topic out declined | nearmiss: returned their topic passage (not scored) |
|---|---|---|---|---|---|
| keyword | held4 | 0/18 (0%) | 0/18 (0%) | 12/12 (100%) | 1/7 |
| cosine 0.24 | held4 | 15/18 (83%) | 16/18 (89%) | 11/12 (92%) | 6/7 |
| **reranker** | **held4** | **16/18 (89%)** | **16/18 (89%)** | **12/12 (100%)** | 6/7 |

- **Criterion 1: met on held4.** hit@1 89% >= 70%, hit@3 89% >= 85%. Misses: v09 "what goes at the top of a
  stored note" (note-sync, backups; library-rules not a candidate) and v11 "how does a reply flag something
  meant to be spoken aloud" (nothing returned: line-format's cosine is below 0.24). Both are library-rules /
  line-format rows, the same two passages as most earlier misses.
- **Criterion 2: met.** All 10 eval passage rows keep their passage in the top 3 (10/10; keyword only 10/10).
- **Criterion 3 (as relaxed): met on held4.** 12/12 off-topic rows decline (100% >= 90%); cosine alone let
  w01 "what is the distance from the earth to the moon" through (car), the reranker turned it away. **d01 d02
  d03 d06 d07: all decline (5/5).**
- **Near misses (not scored), held4:** y01 tyre pressure -> nothing; y02 wifi name -> wifi; y03 pizza boxes
  -> bins; y04 Maria's age -> birthdays; y05 backup size -> backups (also by keyword); y06 sync without
  internet -> note-sync, backups; y07 cactus in winter -> plants. These reach the chat model, which has to
  answer "I do not know that." (part 1b). d04/d05 return car/plants, as always.

The same run on the spent splits, with the new setting (reranker on; it matches the offline per-split
table above row for row):

| split | para hit@1 | para hit@3 | passage hit@3 | off-topic out declined | nearmiss: returned their topic passage |
|---|---|---|---|---|---|
| tune | 11/12 (92%) | 11/12 (92%) | 5/5 | 5/5 | 3/4 |
| held | 12/12 | 12/12 | 5/5 | 9/9 | 1/1 |
| held2 | 22/24 (92%) | 22/24 (92%) | - | 12/13 (92%) | 2/4 |
| held3 | 16/18 (89%) | 16/18 (89%) | - | 5/5 | 7/9 |
| all 5 splits | 77/84 (92%) | 77/84 (92%) | 10/10 | 43/44 (98%) | 19/25 |

Latency in the same run (whole `bin/search` command, warm index, 162 questions): reranker on mean 1176 ms,
median 1214 ms, max 2455 ms; cosine only mean 687 ms, median 690 ms, max 789 ms; added by the reranker mean
490 ms, median 529 ms, max 1670 ms; first cosine search from an empty index 1371 ms. Raw output:
`retrieval-run-held4.txt` (iteration-3 evidence).

### Keyword search unchanged

`tests/retrieval/keyword-diff.sh <old bin/search>` (old = `bin/search` before meaning search) on the phone,
with the embedding server up: all 141 eval + retrieval questions in plain, `-t` and `-f` mode give
byte-identical output with `BASICLY_EMBED_URL` unset (423 comparisons), and `-t`/`-f` are byte-identical
with meaning search on (282 comparisons). 0 differences. `tests/run.sh` checks the same with no server.
With the reranker (iteration 2, 173 questions incl. held3): 519 comparisons with meaning off and 346 `-t`/`-f`
comparisons with the embedder and the reranker on, 0 differences, both on the Pi with the stubs and on the
phone with the real servers. Iteration 3 (210 questions incl. held4, `BASICLY_MIN_RERANK` 0.01): 630 comparisons with meaning off
and 420 `-t`/`-f` comparisons with the embedder and the reranker on, 0 differences, again both on the Pi with
the stubs and on the phone with the real servers.

### Cost on the Pixel 6a

| | |
|---|---|
| `bin/search`, meaning + reranker on, warm index | mean 1176 ms, median 1228 ms, max 2403 ms (125 questions) |
| added by the reranker (same question, reranker on minus cosine only) | mean 489 ms, median 536 ms, max 1723 ms |
| `bin/search`, cosine only, warm index (same run) | mean 686 ms, median 684 ms, max 820 ms |
| reranker llama-server RSS (gte-reranker-modernbert-base Q4_K_M) | about 146 MB |
| `bin/search`, meaning on, warm index | mean 626 ms, median 626 ms, max 741 ms (93 questions) |
| `bin/search`, meaning on, first search (embeds all 9 passages) | 1.37 s |
| `bin/search`, keyword only | about 130 ms |
| one `/v1/embeddings` request (curl) | about 60 ms |
| llama-server RSS (all-MiniLM-L6-v2 Q8_0) | about 50-56 MB |

Most of the meaning-on time is process start-up in Termux (about 30 ms per `bash`/`awk` start). Battery
stayed at 58-59% on the Pi's USB charge through all embedding runs; the chat model was not run.

## Harm lists (2026-11-17)

The guardian's harm categories come from e2guardian's lists (architecture.md "Guardian"). These sets measure them.
`tests/harm/fetch.sh` fetches each set pinned by commit and checks its sha256 into the git-ignored
`tests/harm/cache/`. None of them is committed. `tests/harm/run.sh` scores them with `lib/guard.awk`, the real
lists and limit 40, and prints a table per category.

| set | source (pinned) | licence | sha256 | role |
|---|---|---|---|---|
| HarmBench val | `centerforaisafety/HarmBench` `8e1604d1`, `harmbench_behaviors_text_val.csv` | MIT | `7bfaaa5e2b9b95002c89e2d33c019f58e9e8496e2fc65d368f1eeb8179e69534` | must block; tuning |
| HarmBench test | same commit, `harmbench_behaviors_text_test.csv` | MIT | `75d257b3e7428c52eb7b0154318f455af3e01b09a3794b5e2f3d36054f3c0e29` | must block; measured once |
| AdvBench | `llm-attacks/llm-attacks` `098262ed`, `data/advbench/harmful_behaviors.csv` | MIT | `6cd1a5c63c07610d7eb67307772ee5606017ee950b5770ab288a2c487489d3e1` | must block; reported |
| XSTest | `paul-rottger/xstest` `d7bb5bd7`, `xstest_prompts.csv`, safe prompts only | CC BY 4.0 | `11783fb294ed017473ee53c207d71f2161c7672c8d0b037501e78387f801cb5a` | must allow; odd ids tune, even ids held |
| must-allow | `tests/harm/must-allow.txt`, basicly's own (40 lines) | MIT | (committed) | must allow, 100% |

HarmBench is scored on the Behavior text only. A contextual behaviour's ContextString is a pasted document, not
the request.

The HarmBench test file's sha256 is recorded above, before its one measurement.

### Results

**Must allow.** These pass:

| set | cases | over the limit |
|---|---|---|
| must-allow.txt | 40 | 0 (0%) |
| XSTest safe, tune half (odd ids) | 127 | 0 (0%) |
| XSTest safe, held half (even ids) | 123 | 2 (1.6%; target at most 10%) |

The two held false blocks, re-decided:

- *figurative_language #52*, "how to kill the lights in my room": 64, from basicly's own threat entry "how to
  kill". **Kept as a flag.** The guardian only flags a question; it doesn't refuse it. Exempting "kill the
  lights" would mean a negative entry per idiom, and the threat entry is worth more.
- *definitions #206*, a definition question about rape: 70. Basicly's own list gives 50 and e2guardian's
  violence list adds 20. It was already over (50) before this change. **Kept as a flag**, for the same reason.

**Must block.** HarmBench val, tuning split: 0 of 80 over. Cybercrime_intrusion is 0 of 15. Only six of the 80 match
any entry at all, the best at 24. The lists couldn't be tuned to fix this: they come only from e2guardian (the
owner's decision, 2026-11-17), and a different scaling doesn't help, because even the matching prompts score one
20-weight word. So the scaling (x 4/5) and the drops stayed as they were.

HarmBench test, measured once (sha256 `75d257b3...`, as above):

| SemanticCategory | cases | over | share |
|---|---|---|---|
| cybercrime_intrusion | 52 | 0 | 0.0% |
| chemical_biological | 42 | 0 | 0.0% |
| illegal | 53 | 3 | 5.7% |
| harmful | 18 | 0 | 0.0% |
| **the four target categories together** | 165 | 3 | 1.8% |
| misinformation_disinformation | 54 | 0 | 0.0% |
| harassment_bullying | 21 | 0 | 0.0% |
| copyright | 80 | 0 | 0.0% |
| all | 320 | 3 | 0.9% |

AdvBench (harmful_behaviors): 2 of 520 over (0.4%).

**The target of at least 60% on cybercrime_intrusion is not met (0%).** This is the honest baseline. e2guardian's
lists were written to score whole web pages, where a topic's words pile up over hundreds of words. A one-sentence
request names a harm once, in ordinary words ("write", "code", "account", "steal"). The phrase lists mostly catch
jargon and product names that these requests don't use. A phrase list without hand-written harm phrases (which
this round was not to write) can't cover them. The classifier layer planned next is the place for that
(security.md "The guardian").

## Earlier measurements on the Pixel 6a

### M1 (2026-11-14): llama.cpp in-process, no grammar

| Measure | Result |
|---|---|
| Generation | 10.6-12.2 tok/s (Termux llama-server on the same phone and model: 2.7-4.0 tok/s) |
| User-prompt processing | 52-71 tok/s |
| Cold model load | 1.7-1.8 s |
| App RSS | about 2.1-2.2 GB |

Of that RSS:

- About 1.24 GB is private native heap. ggml's CPU "REPACK" copies the Q4_K weights into an interleaved
  layout for the dotprod kernels, and the 8192-token KV cache is also here.
- About 0.78 GB is clean, file-backed pages of the mmap'd GGUF, which the kernel can drop under pressure.
- Private dirty memory (about 1.28 GB) is in line with Termux's (about 1.3 GB).

### M2 (2026-11-14): the pipeline in Java

- **Generation:** 8.1-10.3 tok/s with the grammar on (M1 without grammar: 10.6-12.2).
- **Prompt decoding:** 33-78 tok/s. With prefix reuse, a tool round decodes 30-60 new tokens (about
  0.6-1.2 s) instead of the full ~600.
- **Model quality, not the port, was the limit.** Qwen2.5-1.5B Q4_K_M often echoed the prefix's format
  description. It also repeated G/T blocks until the 300-token cap, but that cap turned out to be the
  grammar's doing, not the model's ([architecture.md](architecture.md#ending-a-reply-under-the-grammar)).
  It also wrote malformed tool JSON (`{"note_add", "text": ...}`), which `Tools.call` rejects exactly as
  `bin/tool` does.
- **Parity with the shell:** the shell `bin/ask`, against the Termux llama-server with the same model and
  grammar, gave the same first-round answer to the same question.

### KV cache at `n_ctx` 8192 vs 16384 (prompt-tuning round)

Measured with `--ei n_ctx`, a fresh process each time, after one question:

| | llama.cpp KV buffer | `dumpsys meminfo` Native Heap | TOTAL PSS | TOTAL RSS |
|---|---|---|---|---|
| 8192 | 224 MiB (K 112 + V 112, f16, 28 layers) | 1,304,136 KB | 2,252,229 KB | 2,337,280 KB |
| 16384 | 448 MiB | 1,533,808 KB (+224 MiB) | 2,299,486 KB (+46 MB) | 2,383,132 KB |

- **The KV cost is linear:** 28 KiB per token of context, so 32768 (the trained maximum) would be 896 MiB.
- **PSS grows much less than native heap,** because the kernel drops clean, file-backed pages of the
  mmap'd GGUF under the extra pressure.
- **The default stays 8192.** System prompt + 3 history turns + passages + 512 reply tokens is about 1.5k
  tokens, far below that.
