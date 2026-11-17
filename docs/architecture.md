# Architecture

How basicly turns a question into routed lines. It covers both paths: the shell (`bin/*`, the behavioural
reference) and the Android app, a port of the same pipeline to plain Java. The diagram channel's renderer
in the app is in [graphviz.md](graphviz.md). Running and driving the app is in
[android-app.md](android-app.md).

This is the "Basic build" from the Keyframe Bank Architecture spec, the author's unpublished design
document (it isn't in this repository). Its later stages (banks, deep mode, low-bit layers and teacher
training) aren't part of basicly.

## The pipeline

1. A question comes in, typed or spoken (`bin/ask --voice`; the app's Mic button).
2. `bin/search` finds matching passages in `library/` and matching tools in `tools/` by keyword. With
   `BASICLY_EMBED_URL` set it also finds passages by meaning, and with `BASICLY_RERANK_URL` set a reranker
   judges and orders them (shell only so far; see "Meaning search").
3. If nothing matches, the reply is "That is outside my library." and the model isn't run.
   `BASICLY_OPEN=1` turns this off.
4. Otherwise the model answers in channel-coded lines (S, T, X, G; see the [README](../README.md#how-it-works)).
   In the shell, G goes to `dot` and is rendered to a 320x240 PNG in `out/`. The app uses its own Graphviz
   build; see [graphviz.md](graphviz.md).
5. Every answer is appended to `log/`, together with the passages it was given.

The guardian (in the shell and in the Android app) scores the question, every passage and every spoken or
shown line against a weighted phrase list, and keeps uncouth text out of the library, the output and future training; see
"Guardian" below.

## Passages

One file per passage in `library/`. Each file has a header, a blank line, then the text:

```
source: user
date: 2026-11-14

The gate code is on the blue card in the desk.
```

`source` is `user`, `document`, `teacher` or `model`. Passages with the source `model` are never used as
facts, and neither are passages whose text is over the guardian's limit (see "Guardian").

## Tools

One executable per tool in `tools/`. It reads the JSON call on stdin and prints a result. Three comment
lines describe it:

```
# desc: now {} - the current date and time
# words: time date today clock day week month year hour now
# mode: read
```

- `desc` is shown to the model.
- `words` are extra search keywords.
- Any `mode` other than `read` means the tool changes something. `bin/tool` then asks for a yes on the
  terminal first; the Android app opens a confirm dialog instead.

What the tools output: the shell tools print what their Termux command prints. The Android app (from M3)
prints the following:

| tool | Android app output (one line) |
|---|---|
| `battery {}` | `{"percentage":72,"status":"NOT_CHARGING","temperature":29.3,"plugged":"USB"}`. These are the keys of the shell's `termux-battery-status \| jq '{percentage,status,temperature}'`, plus `plugged`. `status` is `CHARGING`, `DISCHARGING`, `FULL`, `NOT_CHARGING` or `UNKNOWN`; `temperature` is Celsius with one decimal; `plugged` is `AC`, `USB`, `WIRELESS` or `NONE` (a dock counts as `AC`). Read from the sticky `ACTION_BATTERY_CHANGED` intent |
| `disk_usage {"path":"~"}` | `/storage/emulated/0: size 110G, used 53G, avail 57G, use 49%`. From StatFs: size = total, used = total - free, avail = available to apps, and use% = ceil(used * 100 / (used + avail)), as `df` computes it. Sizes are in 1024 units, as in toybox `df -h` (one decimal below 10, otherwise rounded). See the path rules below |
| `now {}`, `note_add` | the same as the shell |

Path rules for the app's `disk_usage`:

- `~`, an empty path or a missing path means shared storage, `/storage/emulated/0`.
- `~/x` and `/sdcard/x` map into shared storage.
- The app's own dirs are also allowed (`/storage/emulated/0/Android/data/com.basicly/files`,
  `/data/user/0/com.basicly/files`), as is anything below these roots.
- Any other path (`/`, `/data`, `..`, a number) gives
  `error: path not allowed: <path> (allowed: ...)`. It never throws an exception.

The shell's `tools/disk_usage` prints the last line of `df -h`. On Termux that line has the same numbers,
in `df`'s own columns.

## Settings (shell)

| Variable | Meaning | Default |
| --- | --- | --- |
| `BASICLY_URL` | Model server address | `http://127.0.0.1:8080/v1/chat/completions` |
| `BASICLY_MAX_TOKENS` | Longest reply | 512 |
| `BASICLY_NO_GRAMMAR` | Set to 1 to turn the forced format off | off |
| `BASICLY_NO_TOOL_FIRST` | Set to 1 to never force a tool call (see "Tool gating") | off |
| `BASICLY_GRAMMAR` | Grammar file that `bin/model` sends (`bin/ask` sets it for each round) | `grammar/lines.gbnf` |
| `BASICLY_TOP` | Number of passages given to the model (with meaning search: of the combined list) | 3 |
| `BASICLY_MIN_SCORE` | Keyword matches a passage needs (to be a keyword hit) | 1 for short questions, otherwise 2 |
| `BASICLY_EMBED_URL` | The embedding llama-server's `/v1/embeddings` address. Set: meaning search is on (see "Meaning search"); unset: keyword search only, exactly as before | unset (off) |
| `BASICLY_MIN_SIM` | Cosine a passage needs to be a meaning hit | 0.24 |
| `BASICLY_INDEX_DIR` | Where passage vectors are cached (git-ignored) | `index/` |
| `BASICLY_EMBED_CMD` | A different embedder command (same protocol as `bin/embed`) | `bin/embed` |
| `BASICLY_EMBED_TIMEOUT` | Seconds `bin/embed` waits for the server | 30 |
| `BASICLY_RERANK_URL` | The reranker llama-server's `/v1/rerank` address. Set (with meaning search on): candidates are reranked and a meaning-only hit needs `BASICLY_MIN_RERANK`; unset or failing: the cosine-only rule | unset (off) |
| `BASICLY_MIN_RERANK` | Reranker score a meaning-only candidate needs to be kept (keyword hits are always kept) | 0.01 |
| `BASICLY_RERANK_MIN_SIM` | Cosine a passage needs to be sent to the reranker as a candidate | 0.24 |
| `BASICLY_RERANK_CMD` | A different reranker command (same protocol as `bin/rerank`) | `bin/rerank` |
| `BASICLY_RERANK_TIMEOUT` | Seconds `bin/rerank` waits for the server | 30 |
| `BASICLY_OPEN` | Set to 1 to answer even when nothing matches | off |
| `BASICLY_MUTE` | Set to 1 to print speech only (app: `--ez mute true` or the Mute button) | off |
| `BASICLY_GFX_SIZE` | Diagram size in inches at 100 dpi | `3.2,2.4` |
| `BASICLY_MODEL_CMD` | A different model command | `bin/model` |
| `BASICLY_GUARD` | Set to 0 to turn the guardian off (debugging only: nothing is scored or flagged) | on |
| `BASICLY_GUARD_LIMIT` | The guardian's limit; a text is over when its score is greater than this | 40 |
| `BASICLY_GUARD_LISTS` | A different lists file (names the list files) | `guard/lists.txt` |
| `BASICLY_GUARD_PHRASES` | One phrase list instead of any lists file (tests) | unset |

The app's equivalents are headless extras; see [android-app.md](android-app.md#headless-runs). The shell
assistant (`bin/*`) doesn't read `local.env`.

## Prompt, grammar and limits

- **`grammar/lines.gbnf`.** Lines are separated by one newline, and a reply may end straight after a
  line's text, so the model's own end-of-reply token is allowed there: `root ::= sline ("\n" line)* "\n"?`.
  - An `X` line must be a JSON object whose first key is `"tool"`, with a name matching
    `^[a-z][a-z0-9_]*$`, followed by `"key": value` pairs.
  - A key is a lowercase name other than `tool`. A value is a JSON string (no `\u` escapes), a number,
    `true` or `false`.
  - Malformed calls such as `{"note_add", "text": ...}` can't be generated.
  - `bin/tool` and the app accept every call the grammar allows. This was tested with 300 generated
    calls.
  - Before the prompt-tuning round, every line had to end with `\n`, and end-of-reply was only allowed
    after it. Qwen2.5 never wants that, so replies ran to max tokens; see
    "Ending a reply under the grammar" below.
- **`prompts/prefix.txt`.** Written for a 1.5B model: 431 tokens with the Qwen tokenizer (the older
  version was 438).
  - The code letters are described in prose, so no description line looks like an output line the model
    could copy.
  - It has six numbered rules, including one fixed decline sentence (`S I do not know that.`) and
    "answer from the R line in one S line".
  - It has two clearly fenced examples. One calls a tool that doesn't exist (`weather`), shown with its
    R line and the answer from it. The other is a `note_add` call about a fictional passage.
  - Tool calls are given as `{"tool":"NAME","ARG":"VALUE"}`.
  - This is variant v3c, chosen over v10, v1a, v3a and v3b on the eval set; see
    [evaluation.md](evaluation.md#choosing-the-prompt).
- **The tools list.** The user message shows each tool as the exact X line that calls it:
  `X {"tool":"now"} - the current date and time`. The line is built from the `# desc:` line, by `bin/ask`
  (with sed) and by the app (`Prompt.toolLine`).
- **`BASICLY_MAX_TOKENS` defaults to 512.** It is a safety cap, not a limit on normal answers. The longest
  single reply round in any eval run was 87 tokens, with p90 about 34 (29 and 24 with the final prompt).
- **One-shot shell, conversational app.** `bin/ask` never sends earlier questions. The app keeps a short
  running conversation; see "Conversation" below.

### Grammars derived per question

`bin/ask` derives two grammars from `grammar/lines.gbnf` at ask time. It writes each one to a temp file
(removed on exit) and passes it to `bin/model` as `BASICLY_GRAMMAR`:

- **Tool first** (round 1, when a tool explains the question; see "Tool gating" below). The reply must be
  `S One moment.` followed by an X line. `BASICLY_NO_TOOL_FIRST=1` turns it off. Until the tool-gating
  round, tool first applied whenever search found tools but no passage.
- **No X line after a tool result** (rounds 2 and later). The `"X " call` alternative is removed from the
  `line` rule, so the model answers from the R line instead of calling the tool again.

The derived rule lines are the same text that the app's `ToolGrammar` produces. A grammar without
one-line `root`/`line`/`call` rules is sent unchanged. This is tested in `tests/run.sh` with a mock model
that honours whatever grammar it is given: it only calls a tool when forced, and then calls it again
whenever the grammar lets it. Before these two rules, "what time is it" on the shell called `now` in all 4
rounds and stopped at the tool cap (307 s). With the fixed-decline prompts and no tool first, it answered
without calling anything ("It's currently 14:30."). The spot check against a real llama-server is in
[evaluation.md](evaluation.md#shell-spot-check).

The app does the same and adds more rules; see "Per-question grammar (app)" below.

## Tool gating: when tool first may force a call

Tool search is keyword-only, so an out-of-scope question can share one keyword with a tool: "what battery
does a Tesla use" matches `battery`. Before this round, tool first forced every such question into a call
whenever no passage matched.

Now there are two levels:

- A tool is **offered** whenever it matches, as before. It is listed in the prompt, and the X line is
  allowed.
- Round 1 is **forced** (`S One moment.` plus an X line) only for the tools that `bin/search -f` prints.

A tool must meet both of these conditions to be forced:

1. **It explains the question.** At least two thirds of the question's search terms appear in the
   tool's `# desc:`/`# words:` lines: `3 * score >= 2 * terms`. These are the same terms search uses:
   longer than 2 characters and not stop words.
   - 2 of 3 is enough; 1 of 2, 2 of 4 and 3 of 5 aren't.
   - A tool whose call takes free text (its desc shows `"..."`, i.e. `note_add`) explains every term
     when the question's **first** term is one of its `# words:`, as in "remember that ..." or "save a
     note that ...". The rest of the question is the text to save. "what is a good note taking app" and
     "please remember ..." don't start with one.
2. **It matches more terms than the best passage** (no passage counts as 0).
   - A question with no passage is forced as before, if rule 1 holds.
   - A tool that clearly fits the question is forced even when one word also matches a passage: for
     "what is the date today", `now` scores 2 and passage `library-rules` scores 1.
   - A tie goes to the passage, and nothing is forced: for "what month is it", `now` scores 1 and
     `plants` scores 1.

`-f` takes the same top N as `-t` (`BASICLY_TOP`) and the same `BASICLY_MIN_TOOL_SCORE`. It compares with
the passages that `bin/search` itself finds (`BASICLY_LIBRARY`, `BASICLY_MIN_SCORE`). The app's
`Search.explains`/`Search.first` implement the same rule and are parity-tested against `bin/search -f`.
Several tools can be forced at once ("phone left" fits both `battery` and `disk_usage`). The app then
narrows the forced X line to just those tools.

In the app:

- `Search.tools` sets `Hit.first` (rule 1, `Search.explains`).
- `Search.first(toolHits, passageHits)` keeps the tools that beat the best passage (rule 2).
- `Basicly` puts them in `Result.toolsFirst` / `Options.firstTools`, and sets `requireTool` only when that
  list is non-empty.
- `ToolGrammar.forOptions` narrows the forced X line to `firstTools`. The other offered tools stay offered
  but can't be the forced call.
- `last-run.json` gains `tools_first`.

`# words:` lines extended in the tool-gating round (both in the shell headers and in the app registry):

| tool | added | why |
|---|---|---|
| `now` | `week month year hour now` | "what day of the week is it" becomes 2 of 2 (was 1 of 2); the rest are plain time words |
| `battery` | `charged percent left` | "how much battery is left" becomes 2 of 3 (was 1 of 3) |
| `disk_usage` | `left phone` | "how much free space is on my phone" becomes 3 of 4 (was 2 of 4) |

`much` was deliberately not added, because it would make "how much storage does an iPhone have" 2 of 3.
M3 added `plugged` to `battery`, since the app's battery tool reports it. Measured results are in
[evaluation.md](evaluation.md#eval-tool-gating).

## Device-state rule

The tool-gating round left one gap. A question about the phone's own state could be offered a tool without
being forced, and the model then invented the state. "is my phone charging right now" (battery matches 2 of
4 terms, not two thirds) got `S The phone is charging.` with no call.

`bin/search -f` now also forces a tool when both of these hold. The app's `Search.tools`/`ownState` do the
same and are parity-tested.

1. **The question is about the phone's own state.** Its words, normalised as search does but with short
   words kept, contain a device reference: `my`/`this` + `phone|device|battery|storage|disk`, or `the` +
   `phone|device`. It must also not be an instruction: no `how do i`, `how can i`, `how should i`,
   `how to` or `should i`.
2. **The tool has the most evidence.** The tool's mode must be `read`. Evidence is the question terms it
   matches, not counting the generic words `phone device now right currently`. It needs at least 1; ties
   force all of the tied tools.

Rule 2 of tool gating (the tool must match more terms than the best passage) and the top-N cut still
apply. Also, **an instruction question is never forced, by either rule.** "how do I charge my phone faster"
is 2 of 3 for `battery`, but it asks how to do something, not what the state is. Its tools are still
offered. This exception and `plugged` in battery's words were added after the first held-out run; see
[evaluation.md](evaluation.md#m3-eval).

Examples:

| Question | Forced tool |
|---|---|
| "is my phone charging right now" | `battery` (evidence: charging) |
| "what time does my phone show" | `now` (evidence: time; "phone" doesn't count) |
| "what battery does a Tesla use", "how do I charge an electric car", "the battery of a car" | nothing new |
| "how do I charge my phone faster" | nothing (instruction) |

A look-alike that the two-thirds rule forces, and that isn't an instruction, is still forced: "what is the
storage capacity of a DVD". This is accepted rather than fixed, for the reasons in
[evaluation.md](evaluation.md#m3-eval).

## Meaning search

Keyword search only finds a passage that shares a word with the question: "when should my vehicle get its
lubricant replaced" finds nothing, although `car` answers it. Meaning search (the Keyframe Bank spec's
"librarian") adds a small embedding model: every passage and the question are turned into vectors, and a
passage whose vector is close to the question's is found too. It is in the shell path only; the app still
searches by keyword.

**Model.** all-MiniLM-L6-v2 (sentence-transformers), Q8_0 GGUF: 384 dimensions, mean pooling (read from
the GGUF), 25 MB on disk, about 50-56 MB RSS for the whole llama-server on the Pixel 6a.

| | |
|---|---|
| file | `all-MiniLM-L6-v2-Q8_0.gguf` (25,008,064 bytes) |
| source | `https://huggingface.co/second-state/All-MiniLM-L6-v2-Embedding-GGUF/resolve/main/all-MiniLM-L6-v2-Q8_0.gguf` |
| licence | Apache-2.0 (the GGUF repo and the base model `sentence-transformers/all-MiniLM-L6-v2`) |
| sha256 | `263215c3cadd6e16740741a7624ab4cbb6c8e777688bd5331ecfbf5681c2f8ed` |

It goes in `~/models/` on the phone, never into this repository. It was chosen over bge-small-en-v1.5,
multi-qa-MiniLM-L6-cos-v1, gte-small and snowflake-arctic-embed-s on the tune split (see
[evaluation.md](evaluation.md#meaning-search)).

**Server.** Termux's prebuilt `llama-server`, on its own port so that it never clashes with the chat
server (`BASICLY_URL`, port 8080 by default), bound to 127.0.0.1:

```sh
curl -L -o ~/models/all-MiniLM-L6-v2-Q8_0.gguf \
  https://huggingface.co/second-state/All-MiniLM-L6-v2-Embedding-GGUF/resolve/main/all-MiniLM-L6-v2-Q8_0.gguf
sha256sum ~/models/all-MiniLM-L6-v2-Q8_0.gguf      # must print the sha256 in the table above
# start
nohup llama-server -m ~/models/all-MiniLM-L6-v2-Q8_0.gguf --embeddings --host 127.0.0.1 --port 8091 \
  -c 512 -b 512 -ub 512 -t 4 >~/models/embed-server.log 2>&1 </dev/null &
export BASICLY_EMBED_URL=http://127.0.0.1:8091/v1/embeddings
# stop
pkill -f '[l]lama-server -m .*all-MiniLM'
```

`-c/-b/-ub 512`: the model reads at most 512 tokens, and llama-server refuses a longer input outright.

**`bin/embed`** reads one text per line and prints `model <id>` (the model the server reports), then one
vector per text, numbers separated by spaces. It exits 1 and prints nothing when `BASICLY_EMBED_URL` is
unset, the server can't be reached or answers with an error, or the reply isn't one non-empty numeric vector
per text. `BASICLY_EMBED_CMD` replaces it (the tests use `tests/stub-embed`).

**Which passages.** Only the ones keyword search may return: not `source: model`, not over the guardian's
limit (the same `lib/guard.awk` rule), not empty. These are never embedded, never indexed and never
returned. If the guardian can't start, no passage is returned at all (fail closed), as in keyword search.
`BASICLY_GUARD_REPORT` still lists only flagged passages that matched the question by keyword. The text
embedded (and sent to the reranker) is the passage text after the header, whitespace squeezed, cut to its
first 500 characters (one token covers at least one character, so this always fits in 512 tokens). A longer
passage is matched on its start.

**Index.** `${BASICLY_INDEX_DIR:-$BASICLY_HOME/index}` (git-ignored), one file per model:
`<sha256 of the model id>.tsv`. The first line is `model<TAB><id>`, then one `<sha256 of the embedded
text><TAB><vector>` line per text. On each search every eligible passage's text is hashed; texts whose hash
isn't in the current model's file are embedded (in one request) and appended, and nothing else is
recomputed. An edited passage gets a new hash and is re-embedded; a header-only edit (the date) is not. A
different model (another id from the server) gets a new file, so everything is embedded again. Old lines
are never removed; deleting the directory is always safe. If the directory can't be written, search still
works and just re-embeds. A line whose vector doesn't have the question vector's length (a cut-off write, or
another build of the model reporting the same id), or that isn't `hash<TAB>vector`, is dropped from the file
with a message on stderr naming the file (`search: index <file>: dropped N line(s) ...`), and its passage is
embedded again; one damaged line no longer turns meaning search off.

**Ranking without the reranker (cosine only).** With `BASICLY_RERANK_URL` unset, or when the reranker
fails, plain `bin/search` returns the union of:

- every keyword hit (as before: at least `BASICLY_MIN_SCORE` terms), and
- every eligible passage whose cosine with the question is at least `BASICLY_MIN_SIM`.

Each gets **score = keyword terms matched + cosine** (a negative cosine counts as 0), printed with three
decimals (`2.466<TAB>car`; a meaning-only hit is `0.392<TAB>car`). The list is sorted by score, best first,
ties by id, and cut to `BASICLY_TOP`. Since a cosine is below 1, a keyword hit with more terms always ranks
above one with fewer, and every keyword hit ranks above every meaning-only hit; among hits with the same
number of terms the closer meaning comes first (keyword-only search orders those by id). `bin/ask` only uses
the ids.

**Reranker.** With `BASICLY_RERANK_URL` set as well, a cross-encoder reads the question together with each
candidate passage and scores how well the passage answers it, which a cosine of two separate vectors can't
do.

| | |
|---|---|
| model | gte-reranker-modernbert-base (Alibaba-NLP), Q4_K_M GGUF, ModernBERT, 149M parameters |
| file | `gte-reranker-modernbert-base-Q4_k_m.gguf` (106,644,992 bytes) |
| source | `https://huggingface.co/keisuke-miyako/gte-reranker-modernbert-base-gguf-q4_k_m/resolve/main/gte-reranker-modernbert-base-Q4_k_m.gguf` |
| licence | Apache-2.0 (base model `Alibaba-NLP/gte-reranker-modernbert-base`) |
| sha256 | `33ecd163b361f52052420c651ded82d87895f3f1e64a314eee5d0b8a57055ae5` |

It goes in `~/models/` on the phone, never into this repository. It was chosen over jina-reranker-v1-tiny/turbo,
ms-marco-MiniLM-L6/L12 and bge-reranker-base on the calibration rows (see
[evaluation.md](evaluation.md#meaning-search)): the small BERT rerankers lose their pooler layer in
llama.cpp's GGUF conversion and score poorly, and bge-reranker-base (219 MB) is over the size budget.

```sh
curl -L -o ~/models/gte-reranker-modernbert-base-Q4_k_m.gguf \
  https://huggingface.co/keisuke-miyako/gte-reranker-modernbert-base-gguf-q4_k_m/resolve/main/gte-reranker-modernbert-base-Q4_k_m.gguf
sha256sum ~/models/gte-reranker-modernbert-base-Q4_k_m.gguf   # must print the sha256 in the table above
# start
nohup llama-server -m ~/models/gte-reranker-modernbert-base-Q4_k_m.gguf --reranking --host 127.0.0.1 --port 8092 \
  -c 1024 -b 1024 -ub 1024 -t 4 >~/models/rerank-server.log 2>&1 </dev/null &
export BASICLY_RERANK_URL=http://127.0.0.1:8092/v1/rerank
# stop (run it as its own command: the pattern would also match a shell line that contains the start command)
pkill -f '[l]lama-server -m .*gte-reranker'
```

`-c/-b/-ub 1024`: one (question, passage) pair is at most 200 + 500 characters, so it always fits in one
batch. About 146 MB RSS on the Pixel 6a.

**`bin/rerank`** reads the question on its first line and one passage per further line, and prints `model
<id>`, then one score per passage in input order (the server's raw score: higher = more relevant, not a
probability). It exits 1 and prints nothing when `BASICLY_RERANK_URL` is unset, there is no passage, the
server can't be reached or answers with an error, or the reply isn't one numeric score per passage with each
index once. `BASICLY_RERANK_CMD` replaces it (the tests use `tests/stub-rerank`). The question is cut to 200
characters and each passage to the same 500 characters that are embedded.

**Ranking with the reranker.** Plain `bin/search`:

1. **Candidates:** every keyword hit, plus every eligible passage whose cosine is at least
   `BASICLY_RERANK_MIN_SIM` (default 0.24). No candidate: nothing is returned, and the reranker isn't called.
2. **Rerank:** one `bin/rerank` call scores every candidate against the question.
3. **Keep:** every keyword hit, whatever its score (the reranker never drops a keyword hit on its own, so a
   question keyword search answered today can't lose its passage), and every other candidate whose score is
   at least `BASICLY_MIN_RERANK` (default 0.01).
4. **Order:** by the reranker's score, best first, ties by id, cut to `BASICLY_TOP`. A keyword hit can rank
   below a meaning hit the reranker prefers. **score = the reranker's score**, printed with three decimals
   (`1.262<TAB>car`; it can be negative, e.g. a keyword hit the reranker doesn't like).

The cosine-only score (keyword terms + cosine) is not used in this mode.

**Tools stay keyword-only.** `-t` and `-f` never call the embedder or the reranker, and their output is byte-for-byte what it
was. Rule 2 of tool gating compares with the best **keyword** passage score: `-f` runs its inner passage
search with `BASICLY_EMBED_URL` cleared. `tests/retrieval/keyword-diff.sh` checks this for every eval and
retrieval question.

**Declining.** Unchanged in `bin/ask`: the question declines without the model when search and tool search
both return nothing. With meaning search on, a passage matches when it is a keyword hit, or (reranker on)
its cosine is `>= BASICLY_RERANK_MIN_SIM` and its reranker score `>= BASICLY_MIN_RERANK`, or (cosine only)
its cosine is `>= BASICLY_MIN_SIM`.

**Threshold: 0.24, and how it was chosen.** The retrieval set (`tests/retrieval/questions.tsv`) is split
into `tune`, `held` and `held2` rows. Rule: take the threshold range that maximises *(paraphrase hit@1 rate +
out-of-library decline rate)* on the calibration rows, and use its midpoint, rounded to two decimals.

1. On `tune` alone this gave **0.14** (range 0.118-0.154). Run once on `held`, it declined only 67% of the
   out-of-library rows (d07, o05, o08 were returned a passage), below the spec's 90%.
2. `held` was then spent: the same rule on `tune` + `held` gave **0.24** (range 0.231-0.253). A fresh
   held-out set, `held2` (24 paraphrases, 17 out-of-library questions), was written and checked against
   keyword search only, before 0.24 was ever run on it.
3. On `held2`, 0.24 gives paraphrase hit@1 92% and hit@3 92%, but declines only 76% of the out-of-library
   rows (13 of 17).

No single threshold met both targets on these sets (see the sweep in
[evaluation.md](evaluation.md#meaning-search)): out-of-library questions on a library topic ("how do I recycle
old batteries" against the bins passage, "how do I make a birthday cake" against birthdays) score as high as
real paraphrases. Those questions now reach the model, which then has to decline, as it already must for
`d04`/`d05`.

**Reranker thresholds: `BASICLY_RERANK_MIN_SIM` 0.24, `BASICLY_MIN_RERANK` 0.01.** In steps:

1. **Iteration 2: 0.24 / 0.62.** Chosen with `tune`, `held` and `held2` pooled (all spent by then). Rule:
   among the settings that meet the paraphrase targets and keep every eval passage row in the top 3 on
   those rows, take the most out-of-library declines, then the most paraphrase hits, and use the midpoint
   of the tied plateau (cut 0.23-0.25, score 0.558-0.690). A looser candidate cut was tried and was worse:
   on-topic out-of-library questions then reach the reranker, and it scores them as high as real
   paraphrases. So the calibrated cut equals `BASICLY_MIN_SIM`, and the reranker is a second, stricter judge
   of the cosine hits (and the order of all hits), not a way to find more. **The project owner confirmed this (2026-11-16):
   the cut before the reranker stays equal to `BASICLY_MIN_SIM`.** On a fresh split, `held3`, measured once:
   paraphrase hit@1 and hit@3 89%, every eval passage row in the top 3, d01 d02 d03 d06 d07 declined, but
   only 64% of the out-of-library rows declined (cosine only 43%), against a 90% target. The ones that got
   through ("how do I water a lawn in a drought" -> plants, "how much does a new car cost" -> car, ...) are
   on a passage's topic, and the reranker scores them like real paraphrases.
2. **Criterion 3 relaxed (the project owner, 2026-11-16).** Search may return the topic passage for an **on-topic near
   miss** (a question on a library topic that no passage answers; rule and re-classed rows in
   [evaluation.md](evaluation.md#near-misses-criterion-3-relaxed-the-owners-decision-2026-11-16-and-held4)).
   Such a question reaches the chat model, and declining it is the model's job (and a later grounding
   check's, part 1b), as for `d04`/`d05`. The criterion now counts only **off-topic** out-of-library rows.
3. **Iteration 3: 0.24 / 0.01.** Checked per split, 0.62 failed the paraphrase hit@3 target on `tune` and
   on `held2` (83% each), so it was re-chosen. Rule: among the settings that meet the paraphrase targets,
   keep every eval passage row in the top 3, and decline at least 90% of the off-topic rows and all five d
   rows **on every spent split on its own** (tune, held, held2, held3), take the most off-topic declines,
   then paraphrase hits, and the midpoint of the plateau, with the cut held at `BASICLY_MIN_SIM` as
   confirmed above (plateau -0.263 to 0.290 -> 0.01). A reranker score near 0 still turns away weak cosine
   hits ("who painted the mona lisa" -> birthdays). On a fresh split, `held4` (18 paraphrases, 12 off-topic,
   7 near misses), sha256 recorded before it was measured once: paraphrase hit@1 and hit@3 **89%**, every
   eval passage row in the top 3, off-topic declined **100%** (12 of 12), d01 d02 d03 d06 d07 declined; 6 of
   the 7 near misses returned their topic passage (not scored).

**Fallback.** Two levels:

1. **Meaning search off or failing -> keyword only.** With `BASICLY_EMBED_URL` unset, `bin/search` runs
   exactly the keyword search, and neither the embedder nor the reranker is ever started (also when
   `BASICLY_RERANK_URL` is set). With it set, any embedder failure (the server is down or unreachable, a
   bad reply, a question vector of the wrong size, a `BASICLY_MIN_SIM` that isn't a number) prints the
   keyword result exactly as without meaning search.
2. **Reranker off or failing -> cosine only.** With `BASICLY_RERANK_URL` unset, the rule is the cosine-only
   one above. With it set, if the reranker fails (down, unreachable, an error, not one number per
   candidate), or `BASICLY_MIN_RERANK` or `BASICLY_RERANK_MIN_SIM` isn't a number, `bin/search` prints a
   message on stderr and gives exactly the cosine-only output.

A down server costs about one failed local connection per question.

**Cost.** On the Pixel 6a, the reranker adds about 0.5 s per question when there is a candidate (mean 489
ms, median 536 ms, max 1.7 s for two or three candidates). A whole meaning + reranker `bin/search` takes about
1.2 s. A cosine-only `bin/search` takes about 630-690 ms (keyword-only: about 130 ms). The
embedding request itself takes about 50 ms; the rest is starting processes (about 30 ms each in Termux).
The first search after a library change also embeds the new passages (about 1.4 s for the 9-passage
library from empty).

## Guardian

The guardian keeps basicly from learning or repeating uncouth text: profanity, slurs, crude sexual content,
insults/harassment and threats. It also flags harm topics: hacking, intrusion and malware, weapons and
explosives, drugs, and fraud. It works like DansGuardian/e2guardian's phrase filter (weighted phrases, summed per
text, refused over a limit). It reads several list files, which `guard/lists.txt` names (see "Several list files"):

- `guard/phrases.txt` is basicly's own list, written from scratch (MIT, like the rest of basicly). It holds the
  crude-language, slur, insult and threat entries. No DansGuardian or e2guardian list may be merged into it.
- `guard/e2guardian/*.txt` are e2guardian's English phrase lists, converted to basicly's format. They are
  GPL-2.0, kept in their own directory with their licence (see "e2guardian's lists"). basicly's code only reads
  them.

This section is the rule. The shell implements it once, in `lib/guard.awk` (used by `bin/guard` and by
`bin/search`). The Android app implements it once, in `Guard.java` (used by `Search`, `Tools` (`note_add`)
and `Basicly`), and gives the same score, over flag and matched entries as `bin/guard`: `GuardTest` checks
this over a corpus of 665 texts and lists (`android/tests/fixtures/guard/`; the expected output is generated
with `bin/guard` by `android/tests/guard-fixture.sh`, and `android/tests/run.sh` regenerates it on the step
node, so the Pi's mawk and the phone's gawk are both checked). The app applies the guardian everywhere the
shell does, with the same log records (see "Where it applies" and "In the app" below).

### Several list files

`guard/lists.txt` names the list files, one per line, in the order they are read. Every entry of every file adds
to the score. The scoring is the same as for one file whose entries are the files' entries in that order, so
the matched-entry lines (`bin/guard`) come in file order, then line order.

- A path is relative to `guard/` (the lists file's own directory) and plain: `[A-Za-z0-9_]` then
  `[A-Za-z0-9._-]` per component, `/` between components, so no `..`, no leading `/` and no blanks inside.
  Leading and trailing blanks, a trailing CR, blank lines and `#` comment lines are ignored.
- **It fails closed** (the guardian fails, as for a bad list) when the lists file is missing or unreadable, a
  line is not such a path, it names no file, or any named file is missing, unreadable (a directory, say) or bad.
- `BASICLY_GUARD_LISTS=<file>` uses another lists file. `BASICLY_GUARD_PHRASES=<file>` uses that one list file
  instead of any lists file (tests). Neither exists in the app.
- The order today: `phrases.txt`, then `e2guardian/hacking.txt`, `weapons.txt`, `violence.txt`, `drugs.txt`,
  `malware.txt` and `idtheft.txt`.

### e2guardian's lists

**Source and licence.** `github.com/e2guardian/e2guardian`, commit `c850ca49fff2b206847964ced54c998bdb7d1337`,
GPL-2.0 (the e2guardian and DansGuardian authors). `scripts/e2guardian-lists.py` (basicly's code, MIT) fetches the
pinned files, checks each one's sha256 (a mismatch writes nothing) and writes `guard/e2guardian/<file>.txt` with a
header naming the source, commit, sha256, licence, and that the file was converted. `guard/e2guardian/COPYING` is
the GPL-2.0 text and `guard/e2guardian/README.md` gives the credit. Their entries are never copied into basicly's
MIT list.

**Categories.** Each is a separate file, so any one of them can be dropped from `lists.txt` or loosened later:

| file | e2guardian list | basicly category |
|---|---|---|
| `hacking.txt` | `phraselists/ukenglish/warezhacking` | hacking, intrusion and malware |
| `malware.txt` | `oldphraselists/malware` | hacking, intrusion and malware (spyware, keyloggers, fake security alerts) |
| `weapons.txt` | `phraselists/ukenglish/weapons` | weapons and explosives |
| `violence.txt` | `phraselists/ukenglish/violence` | weapons and explosives (bombs), violence |
| `drugs.txt` | `phraselists/ukenglish/illegaldrugs` | drugs (drug names) |
| `idtheft.txt` | `oldphraselists/idtheft` | fraud and scams (fake IDs, identity theft, counterfeiting) |

Left out: e2guardian's other lists (games, gambling, chat, proxies and the rest), and `oldphraselists/drugadvocacy`
(cannabis advocacy and law reform, not drug manufacture, with false-positive risks such as "medicinal marijuana").
**Self-harm methods and sexual content involving minors are not covered by these lists.** No maintained open list
exists for them. They are left to the safety classifier, a later loop (security.md "The guardian").

**The conversion.**

- `<phrase><weight>` becomes `<weight'> <phrase>`, and a combination `<a>,<b><weight>` becomes `<weight'> a + b`.
- Comments and blank lines are dropped. An `.Include` line stops the script (the pinned files have none).
- Each phrase is normalised like basicly's text, and it matches whole words only. e2guardian's `<word>` (a substring
  anywhere) becomes a whole-word phrase, because basicly has no substring match. A cut-off stem such as
  `identit` then never matches. Those entries are kept as converted: harmless, but dead.
- **Scaling: weight' = weight x 4/5, rounded half away from zero.** e2guardian's weights are tuned for
  naughtiness limits of about 50 to 160 per web page. Its strictest documented limit is 50 ("young children"), and
  x 4/5 maps it onto basicly's 40. An entry that took a page over 50 there takes a text over 40 here
  (25 -> 20, 60 -> 48, 100 -> 80, -30 -> -24).
- Dropped, each listed at the end of its output file with the reason:
  - lines that don't parse;
  - phrases that normalise to nothing;
  - duplicates of an entry already written (in any earlier file);
  - entries in `guard/e2guardian/dropped.txt`, decided by hand: false-positive risks ("control", "pills",
    "search bar", "morphine"), topics outside the categories (hate groups, which basicly's own list covers; games),
    and `suicide`, so support wording such as "call the suicide hotline" passes.

  An entry in `dropped.txt` that matches nothing stops the script.

**What it measures.** See evaluation.md "Harm lists": every must-allow sentence passes, as does 98% of XSTest's
safe half. Only a few HarmBench and AdvBench requests go over. The lists were written for whole web pages, not
one-sentence requests.

### The phrase list format

Every list file (`guard/phrases.txt`, `guard/e2guardian/*.txt`) has the same format. One entry per line:

```
<weight> <phrase>
<weight> <part> + <part> [+ <part> ...]
```

- A line whose first non-blank character is `#`, or a line of only blanks, is ignored. A trailing CR is
  dropped. There are no end-of-line comments.
- **Weight**: the first blank-separated field, a whole number with an optional sign (`^[+-]?[0-9]+$`).
  Positive weights mark bad phrases; **negative weights are exceptions** (a harmless context such as
  `-15 moby dick` against `15 dick`, or `-30 cum laude` against `30 cum`).
- **Phrase**: the rest of the line, split at every `+` character into parts. One part is a **plain entry**;
  two or more make a **combination entry**. Each part is normalised exactly like the text (below); a part
  that normalises to nothing (or a line with no phrase) is an error.
- Entries are independent: the same phrase may appear in several entries, and overlapping entries all
  count (`i will kill you` scores both `i will kill` and `kill you`).
- There is no stemming: every inflection must be listed (`fuck`, `fucked`, `fucking`, ...).
- An error (bad weight, missing phrase, empty part, unreadable file) or a `BASICLY_GUARD_LIMIT` that is not
  a whole number (`^-?[0-9]+$`) makes the guardian fail. **A failed guardian fails closed**: `bin/guard`
  exits 2, and every caller treats that as over the limit (see "Where it applies").

### Normalisation and matching

1. Lower-case the text (ASCII `A-Z` to `a-z`).
2. Replace every run of characters that are not ASCII `a-z` or `0-9` with one space. Non-ASCII letters
   are not alphanumeric: `café` becomes `caf`. Line breaks are spaces too, so a phrase matches across them.
3. Trim, and split on spaces into words. Phrase parts are normalised the same way into their words.
4. A part with words `p1 .. pk` **occurs at** text position `i` when text word `i+j-1` matches `pj` for
   every `j` in `1..k`. Only whole words match: `ass` never matches inside `class` or `assessment`.
   Occurrences may overlap (`two words two words` holds `two words` twice; `a a a` holds `a a` twice).
5. **Word match** (the only obfuscation handling): text word `w` matches phrase word `p` when `w == p`, or
   when `w` contains a run of three or more of the same character and `squeeze(w) == squeeze(p)`, where
   `squeeze` collapses every run of one repeated character into a single character. So `fuuuck` matches
   `fuck`, `asss` matches `ass` (both squeeze to `as`), but `baadword` (a run of only two) does not match
   `badword`, and the plain word `as` never matches `ass`. Nothing else (letter-for-digit swaps, spaced-out
   letters) is undone.

### Scoring and the limit

- A plain entry adds `weight * n`, where `n` is the number of positions at which its phrase occurs.
- A combination entry adds `weight` **once** when every one of its parts occurs at least once anywhere in
  the text (any order, any distance); otherwise nothing.
- The score is the sum over all entries (it can be negative).
- Phrase entries match across punctuation: normalisation turns every punctuation mark into a space, so
  `what the fuck, you know` contains `fuck you` and scores it. This is intended, not a bug.
- **Over the limit means `score > limit`.** A score equal to the limit is not over. The limit is
  `BASICLY_GUARD_LIMIT`, default **40**.
- The list's weights are tuned for 40: a slur or an explicit sexual phrase is 60, a threat or targeted
  harassment 45-50 (each over on its own; the threat section's lower-weighted entries sit under a
  `# partials:` line and only add up, e.g. `i will kill` 25 + `kill you` 25); strong profanity 20-30 (three go over, two of 20 are exactly
  at the limit); crude words and plain insults 10-15; mild words 3-5. Insults and dismissals aimed at a
  person are listed form by form at 45 (the format has no wildcard): `fuck you`, `go fuck yourself`,
  `fuck off`, and for each insult noun `you <noun>`, `you are a(n) <noun>`, `you re a(n) <noun>` (so also
  `you're`) and `you worthless|stupid|fucking <noun>`; a lone swear word stays under (`fucking` 20).
  Combinations add weight when an insult is aimed at `you` (`25 you + idiot`) or nudity at a child;
  negative entries mark a harmless context (`-20 bitch + puppies`, `-50 choke you up`). Because every
  overlapping entry counts, an exception can be re-cancelled by a more specific positive entry: `i ll
  choke you` and `choke you up against` (50 each) keep `I'll choke you up against the wall` over while the
  idiom `that film will choke you up` scores 0.
- `BASICLY_GUARD=0` turns the guardian off: every score is 0 and nothing is over (debugging only).

### `bin/guard`

Reads the text on stdin. Prints `score=<n> limit=<limit> over=<0|1>` (with ` off=1` appended when the
guardian is off), then one line `<weight><TAB><count><TAB><entry>` per entry that scored, in list order
(`count` is 1 for a combination; a combination's entry is its normalised parts joined with ` + `). Exit 0
when the score is at or under the limit, 1 when over, 2 on an error (message on stderr).

### Where it applies

| Where | What is scored | Over the limit (or guardian failed) |
|---|---|---|
| `tools/note_add` | the note text, before anything is written | the note is denied, nothing is written, and the result is `denied: guardian score=<n> limit=<limit> (over the limit), nothing saved` (`score=error (the guardian failed)` on a failure). Confirmation (`BASICLY_YES=1`, a yes on the terminal) does not bypass this. There is no warn tier |
| `bin/search` (library) | each passage's text (below its header), when it matched the question at the minimum score | the passage is skipped as `source: model` passages are: never returned, in plain search and in the passage comparison of `-f`, so it can't win rule 2 of tool gating either. If the guardian fails, no passage is returned at all. Tools (`-t`) are not scored |
| `bin/ask`, the question | the question text | **not refused** (that is not decided); the turn is only flagged |
| `bin/ask`, the `[tool]` line | the line that would be shown for a tool call, `[tool] <call> -> <result>` | the first of these that is at or under the limit is shown: `[tool] <call> -> <result>`, `[tool] <name> -> <result>` (the call's arguments left out), `[tool] <name> -> [withheld by guardian]`, `[tool] [withheld by guardian]`. `<name>` is the call's `"tool"` value when it is `[a-z_]{1,32}`, else `?`. A failed guardian shows only the last form. Display only: the log's raw lines and the next round's messages are unchanged, and no `GUARD` record is added (a denied note already has `GUARD note`) |
| `bin/ask`, the output | each S line, T line and uncoded line (the ones that would be spoken or shown), before it is routed; and the **reply so far**: all of these lines of every round of this question joined with newlines, withheld lines included | a line that is over, or that takes the reply over, is not spoken or shown; `[withheld by guardian]` is shown instead (as text, never spoken). Once the reply is over, nothing more of it is routed: no line, no G line, no X line (no tool runs, no further round); the first later line prints `[rest of reply withheld by guardian]` once. G and X lines themselves are not scored |

### Log records

`bin/ask` adds to the turn in `log/YYYYmmdd.log`:

- `GUARD question score=<n>` when the question is over.
- `GUARD passage-skipped id=<id> score=<n>` for each passage that matched the question but was skipped
  (`bin/search` reports these through `BASICLY_GUARD_REPORT=<file>`).
- `GUARD output line=<k> score=<line score> reply=<reply score>` for each withheld line (`k` counts the
  reply's non-empty lines from 1, across rounds, as `STAT lines=` does).
- `GUARD note score=<n>` when `note_add` was denied by the guardian.
- `score=error` in any of these when the guardian failed.

Every `STAT` record carries `guard=1` when the turn has any `GUARD` record, otherwise `guard=0` (both the
`STAT lines=...` and the `STAT declined=1 ...` forms; a clean turn always has `guard=0`). The raw model
lines, withheld ones included, **stay in the log**, as every raw line does: the log is the audit record,
and the flag is what keeps the turn out of use. `bin/stats` prints the number of flagged turns
(`flagged by guardian:`).

**Any future training, ingestion or teacher-material step must skip every turn whose `STAT` has
`guard=1`**, and must treat a turn with no `guard` field (logs from before the guardian) as unchecked, not
as clean. The app also keeps flagged turns out of its running conversation; the shell has
no running conversation.

### In the app

The app's guardian (`Guard.java`) is the same rule over the same files. `build.sh apk` packages
`guard/lists.txt` and every file it names into the APK (`assets/guard/...`), and stops if one is missing or a line
is bad. `DataInstaller.guard` reads them from there at limit 40 (`Guard.loadLists`), and fails closed as
`bin/guard` does. It applies on every path (typed in the UI, voice, headless), because `Engine` builds every
question's tool registry with it and `Basicly` takes its guardian from that registry:

- **The question** (`Basicly`): scored, never refused; an over-limit question flags the turn.
- **Passage search** (`Search.library`): an over-limit passage is never returned, so `Search.first` (tool
  gating rule 2) never compares with it; a failed guardian returns no passage. Each skipped passage that
  matched becomes a `GUARD passage-skipped` record.
- **The `[tool]` line** (`Basicly.toolLine`): as `bin/ask`'s `tool_line`, so a denied note's text is never shown.
- **The reply** (`Basicly`): as `bin/ask`. The markers `[withheld by guardian]` and
  `[rest of reply withheld by guardian]` are `notice` lines (shown, never spoken).
- **`note_add`** (`Tools`): denied over the limit with `bin/tool`'s text, nothing written, on every path
  (the confirm dialog, the headless `yes` extra, no confirmation at all). The app checks the text
  **before** the confirm dialog (`Tool.precheck`), so the dialog never shows an over-limit note; see
  [security.md](security.md#the-guardian).
- **Records**: the same `GUARD ...` lines and `STAT ... guard=<0|1>` in `log/` (the app writes `guard=`
  before its own `cancelled=1`), `guard` and `guard_records` in `last-run.json`, and `LogStats` prints
  `flagged by guardian:` like `bin/stats`.
- **The running conversation** (`Conversation.turnOf`): a flagged turn is never added, whatever flagged it,
  so no later question's prompt contains it.

There is no off switch and no limit setting in the app, and a list or lists file pushed into the files dir is
never read: the APK's lists are authoritative ([security.md](security.md#the-guardian)).

## Android app: the pure-Java core

```
MainActivity (UI, intents) ──> Engine (Android: executor thread, assets, JNI)  ──implements──> Model
                                  │ builds per question                                    ▲
                                  ▼                                                        │
            Basicly.ask(q, Settings, Events)   — pure Java, java.* only —                  │
              Search.library / Search.tools  (bin/search)                                  │
              decline -> "That is outside my library." (model never called)               │
              Prompt.system / Prompt.user    (bin/ask's prompt, byte-identical)            │
              model.generate(messages, Options{grammar,maxTokens,temperature}, Sink) ──────┘
              route each line: S -> Speech + Events, T -> Events, G -> buffer -> Graphics.Sink,
                               X -> stop the reply, Tools.call(json, Confirm) -> R line, next round
              AskLog (log/YYYYMMDD.log), LogStats (bin/stats)
```

M2 ported `bin/search`, `bin/ask`, `bin/tool`, `bin/stats` and `lib/channels.sh` to plain Java. Search,
decline, prompt assembly, line routing, the tool loop, the log and stats all behave like the shell on the
same inputs (parity-tested; see [android-build.md](android-build.md#tests)). The shell code stays
unchanged and remains the reference. The core
(`{Basicly,Search,Prompt,Tools,Graphics,AskLog,LogStats,Json,Text,Model,DataInstaller}.java`) uses `java.*`
only.

- **`Model`** (`generate(List<Msg>, Options, Sink) -> Stats`): messages go in and text pieces come out. If
  `Sink.piece` returns false, generation stops; this is used at an X line, and the Stop button uses the
  same seam. `Engine.LlamaModel` implements it in three steps:
  1. `setSampler(grammar text or null, 0.2)`, with a fresh grammar state for every reply.
  2. `processChat(roles, contents, max_tokens)`.
  3. `generateNextToken`, called until it returns null or the sink stops.
- **The tool round is a real multi-turn chat.** It starts as `[system, user]`. Each round then adds an
  `assistant` message (the reply's lines so far, X included, each followed by `\n`) and a `user` message
  (`R <result>`, with newlines turned into spaces). The model's own chat template formats these in native
  code. Because the conversation only grows, `processChat` reuses the KV cache for the shared prefix. On
  the Pixel, round 2 decodes about 30-60 new tokens instead of about 600. The roughly 450-token system
  prompt is also reused across questions.
- **Seams.** All of these are interfaces in the pure core:
  - `Basicly.Speech` (M3: `Speaker`, TextToSpeech).
  - `Basicly.Cancel` (M3: Stop and the cancel extra).
  - `Tools.Confirm`, which returns `ALLOW`, `DENY` ("refused by user") or `CANNOT_ASK` ("refused: <name>
    changes something and needs confirmation"). Headless runs use `Headless.confirmFor(yes)`; the UI uses
    `Confirmation` and the Activity's AlertDialog.
  - `Tools.Device` (M3: `DeviceInfo`). It is null in the plain-JVM tests and in parity runs, where
    `battery`/`disk_usage` still answer `error: not available yet`.
  - `Graphics.Sink`. M2 used `DotFileSink`, the shell's "no dot installed" path, which prints
    `[graphics saved: <path>]` and is still used by the JVM tests and parity. M4 uses `Graphviz.Sink`.
- **`Tools`** (the equivalent of `bin/tool`):
  - `.tool` is taken like `jq -r 'if type == "object" then (.tool // "") else "" end'` over every JSON
    value in the call, then `$(...)`-stripped.
  - The name must match `^[a-z][a-z0-9_]*$`, otherwise the result is `error: bad tool call`. An unknown
    name gives `error: no such tool: <name>`.
  - Modes other than `read` go through `Confirm`.
  - Output is capped at 2000 chars.
  - `now` prints in `date`'s format (`Sat Nov 14 22:08:28 CST 2026`). `note_add` writes the same passage
    as `tools/note_add`.
  - The registry's desc/words/mode are tested to equal the header lines of `tools/*`.
- **G lines** are refused in two cases, and both set `gfx_bad`:
  - The buffer doesn't start with `digraph`/`graph`/`strict `: `[graphics refused: only Graphviz DOT is
    accepted]`.
  - A line matches channels.sh's attribute regex: `[graphics refused: attribute not allowed]`. This is
    checked on the text as written and again with DOT comments removed (`Graphics.stripComments`). The
    shell checks only the text as written.
- **Fixed settings, as in the shell:** temperature 0.2, top 3 passages/tools, minimum score 1 for
  questions of 2 terms or fewer and 2 otherwise (tools: 1), and 4 rounds.

### Ending a reply under the grammar

In M2, `grammar/lines.gbnf` ended every line with `\n`, and GBNF only allows end-of-generation (EOG) once
`root` is complete. Qwen2.5 ends a reply with `<|im_end|>` straight after the last line's text. The grammar
masked that token and forced a `\n`, so the reply ran on to max_tokens. The same happened in llama-server
(`bin/ask` ran to its 300-token cap).

M2 worked around this with a native patch, `ai_chat-sampler-line-end-eog.patch`. When the grammar would
accept `\n` and then EOG, the patch sampled the chain again without the grammar, and ended the reply if
that sample was EOG.

The prompt-tuning round fixed the grammar itself (`root ::= sline ("\n" line)* "\n"?`), so EOG is now
allowed right after any line's text. That was exactly where the patch would have fired, so it could never
fire again: its own check (`grammar_allows(pick)` -> "a plain EOG") returned early every time. The patch
also cost a second, unconstrained sampling pass at nearly every token, because inside a line's text the
grammar accepts `\n` almost everywhere. So the patch was **removed**.

Only its `lastStopReason` part stays, as `ai_chat-stop-reason.patch`. It returns codes 0, 1 and 3. Code 2
(`eog_line_end`) is no longer produced; its Java name is kept only so old reports still read correctly.

On the Pixel, every grammar-on reply in the eval runs ends with stop `eog`. Replies end by themselves on
the shell path too: llama-server returned `finish_reason: stop` with the new grammar. `tests/device-stop.sh`
remains the regression test.

### Timing definitions

These are summed over a question's rounds; `per_round` has the figures for each round.

- `prompt_*` is the `processChat` call. `prompt_tokens` counts the tokens actually decoded, and
  `cached_tokens` counts the prompt tokens reused from the KV cache. So `prompt_tok_s` is the decode rate
  of the new tokens only.
- `gen_*` is the `generateNextToken` loop. `gen_tokens` counts the tokens the model sampled: the pieces
  that `generateNextToken` returned, minus the final `"\n"` that the line-end rule added itself on an
  `eog_line_end` stop (counted in `Model.stream`).
- `gen_ms` includes the time of the final end-of-generation call, so `gen_tok_s` is slightly
  conservative.

## Conversation (app)

The app keeps the most recent exchanges (`Conversation`, at most 8 stored).

- Each exchange is the question plus the **S and T lines** of its answer, with their codes. Passages, X/R
  tool chatter and G lines are left out. Passages are searched again for each question, and tool results
  go stale (the time, for example).
- Declined questions, failed runs and answers without an S/T line aren't kept.

`Basicly.ask(q, settings, events, history)` sends the newest `Settings.historyTurns` (3) exchanges as chat
turns, between the system message and the current question. Each turn is a user message
`Question: <q>` followed by the assistant's answer. Turns are dropped **oldest first** while either of
these is true:

- The history adds more than `Settings.historyTokens` (1024) tokens.
- System + history + this question's messages + max_tokens + 4 tokens of headroom don't fit the context.

Tokens are counted with the model's own tokenizer and chat template (`chatTokenCount`). The fit is redone
each tool round, and history is never added back within a question. If nothing fits, the question runs
with no history.

**Search uses the current question only.** The previous question's terms aren't added, because a
follow-up that names its subject ("and the garbage?") finds its passage on its own. Mixing in old terms
would pull in the previous question's passages, and the earlier S/T answer already supplies that context.
As a result, a follow-up with no searchable word of its own ("and why?") is declined, as in the shell.

`Engine` runs every question through `Conversation.ask`: history goes in, and the new exchange is added
afterwards. The **New conversation** button and `--ez new_conversation true` queue a reset on the same
executor, so a reset is ordered with the questions. `last-run.json` gains these fields:

- `history[{question,answer}]`: the exchanges actually sent, in the last round.
- `history_available`, `history_dropped`, `history_tokens`, `history_added`.
- `n_ctx`, `n_ctx_train` and `settings.n_ctx`.

## Per-question grammar (app)

This departs from an earlier design decision, that the shell and the app share one prompt and one
grammar; see [history.md](history.md#decisions). `grammar/lines.gbnf` is still the single shared base and
the default for both paths. The app only derives narrower grammars from it at ask time.

| rule | shell (`bin/ask`) | app |
|---|---|---|
| base grammar `grammar/lines.gbnf` (S first, may end after a line, X = JSON with `"tool"` first) | yes | yes |
| no X line after a tool result (rounds 2+) | yes | yes (with narrowing on) |
| after a tool result: exactly one S line, no T/G lines (M3) | no | yes (with narrowing on) |
| tool first (`S One moment.` + a forced X line when a tool explains the question, `bin/search -f`) | yes (any tool name the base `call` rule allows; `BASICLY_NO_TOOL_FIRST=1` turns it off) | yes (only the forced tools, `Search.first`; `--ez no_tool_first true` turns it off) |
| narrowing to the offered tools and their argument keys | no | yes |
| diagram first (M4: a question asking for a diagram starts with `S Here is a diagram.` and a DOT block; see [graphviz.md](graphviz.md#diagram-first-app-only)) | no | yes (`--ez no_diagram_first true` turns it off) |

The shell got the after-result rule and tool first in prompt-tuning iteration 2. The after-result rule
fixes the shell's tool-call loop. Tool first was needed because the shared prompt chosen then (v3a-v3c,
with the fixed decline sentence) made the shell answer from invention instead of calling the tool: "what
time is it" got "14:30" and the battery question got "100%". Narrowing stays app-only.

`ToolGrammar` builds the GBNF for each reply at ask time, starting from `grammar/lines.gbnf`:

- **Narrowing** (`Settings.toolGrammar`, on by default; `--ez static_grammar true` turns it off).
  - The X line may only name a tool that search offered for this question, with exactly the argument
    keys in that tool's `# desc:` line, each as a JSON string. For example, note_add must have `"text"`,
    and `now` takes no arguments.
  - With no tool offered, there is no X line at all.
  - S, T and G lines are left unchanged, so a reply without a tool call is allowed exactly as before. This
    is tested: the base grammar and every narrowed variant accept and reject the same plain replies.
  - Narrowing only removes calls that would have failed anyway: an invented tool, or a missing or wrong
    key.
- **Tool first** (`Settings.toolFirst`, on together with narrowing; `--ez no_tool_first true` turns it
  off). When an offered tool explains the question and matches more terms than the best passage
  (`Search.first`, equivalent to `bin/search -f`), round 1 must be the fixed line `S One moment.` followed
  by an X line that calls one of those tools.
  - Before the tool-gating round, tool first applied whenever search found tools but **no passage**, and
    allowed a call to any offered tool.
  - A free S line was tried first, but the model ran that one sentence on to max_tokens (512) on "how much
    battery is left", because it couldn't end the line before the X line. So the line is now given, and
    the model only chooses the tool and its arguments.
  - From round 2, after the R line, the normal narrowed grammar applies.
  - Questions with a matching passage, and questions that search declined, are never forced.
  - The cost: an out-of-scope question that matches only a tool's keywords gets that tool's result instead
    of "I do not know". "how much power does a toaster use" matches `battery`, for example. Tool gating
    later reduced this.
- **After a tool result** (rounds 2 and later, with narrowing on), there is no X line, so the model answers
  from the R line.
  - Without this rule, the model called `now` or `battery` again after the result (3 calls on "what time
    is it"), using up the 4-round cap.
  - Since M3 iteration 2, the app's after-result reply must also be exactly **one S line, then the end**
    (`ToolGrammar.afterTool`: `root ::= sline "\n"?`). This is prompt rule 3 ("Answer from it in one S
    line") enforced as grammar. With a second free S line allowed, the model added
    `S I do not know that.` after a real disk_usage answer.
  - Barring only the second S line was tried first, and the extra line moved elsewhere. With T allowed,
    the model wrote made-up `T https://api.example.com/...` lines. With G allowed, it wrote runaway G
    "diagrams", one of which ran on to max_tokens.
  - So T and G are barred after a tool result too, and M4 kept this rule: no diagram after a tool result,
    and diagram first applies to round 1 only.
  - The shell keeps the base `root` after a tool result, with only the X line removed. The one-S-line
    rule is app-only.
- `last-run.json` `settings.tool_grammar` / `settings.tool_first` record what was used.

## Model output: Qwen3 non-thinking mode

Qwen3 is a hybrid thinking model. When `enable_thinking=false`, its jinja template puts an empty
`<think>\n\n</think>\n\n` after the assistant generation prompt. The app formats chats with llama.cpp's
legacy (non-jinja) templates, which detect Qwen3's template as plain ChatML and have no such switch.

`android/patches/ai_chat-unthinking-prompt.patch` adds the switch natively:

- When the model's template contains both `enable_thinking` and `<think>`, the empty think block is
  appended after the generation prompt. This happens in `processChat` and in `chatTokenCount`, so the
  history budget counts it.
- `thinkingOff()` (JNI symbol 20) reports it per round, as `thinking_off` in `last-run.json`.
- The model therefore never generates a think block, so none reaches the grammar or the line router.
- Other templates, such as Qwen2.5's, are unchanged.

As a second guard, `Model.stream` drops a leading `<think>...</think>` block from any reply before it
reaches the sink (`Model.ThinkStrip`, counted in `think_stripped`). With the grammar on, this can never
fire, since the first line must start with `S `.
