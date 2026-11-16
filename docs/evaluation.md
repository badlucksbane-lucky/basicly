# Evaluation

The eval set, every measured run, the model trial, and what has and hasn't been tested. All device numbers
come from one Pixel 6a with the default model (Qwen2.5-1.5B-Instruct Q4_K_M), unless a table says
otherwise. Run names such as `eval-m3` and `g4-a` refer to evidence directories in the author's private
development records. Those records aren't published, but the names are kept so that the tables stay
traceable.

## What has and hasn't been tested

**Shell, with a stand-in model** (`bash tests/run.sh`): search, declining, line routing, the tool loop,
tool confirmation, diagram rendering and refusal, the log and stats.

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
