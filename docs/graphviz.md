# The G channel in the app: Graphviz

M4 renders the G channel in the Android app. The pieces are:

- **The library.** Graphviz **16.1.1**, from the pinned release tarball (sha256-checked) with 4 small
  patches. It is built for arm64-v8a over the cluster as a second JNI library, `libbasicly-gv.so`, which
  contains dot layout and xdot output only.
- **Isolation.** The library runs in an **isolated service process** (`:gv`), with a watchdog for time and
  memory.
- **Drawing.** A pure-Java xdot parser feeds an Android `Canvas`, which draws a PNG of at most 320x240 into
  `out/`. The transcript shows the picture inline.
- **Diagram first.** A question that asks for a diagram is forced to start with one. This is app only.

The security side (untrusted DOT, the isolated process) is in [security.md](security.md#untrusted-dot).

```
model G lines ─> Basicly.gfxFlush ─> Graphics.check (channels.sh's rules, unchanged, always first)
   ─> Graphviz.Sink: stricter check, byte limit ─> out/<ts>-<n>.dot
   ─> GvClient ══binder══> :gv process (isolated) ─> libbasicly-gv.so: agmemread, node/edge/label limits,
                                                     gvLayout "dot", gvRenderData "xdot"   (watchdog: time, memory)
   <── xdot text ── out/<ts>-<n>.xdot ─> Xdot.parse ─> Xdot.fit (320x240) ─> CanvasRaster ─> out/<ts>-<n>.png
   ─> "[graphics: <out>/<ts>-<n>.png]" (the transcript shows the PNG under it)
```

## The Graphviz build

### Pin

The source is Graphviz **16.1.1** (the latest stable release, from 2026-11-08), taken from the upstream
release tarball:
`https://gitlab.com/api/v4/projects/4207231/packages/generic/graphviz-releases/16.1.1/graphviz-16.1.1.tar.xz`,
sha256 `52e7fb9a57b52b5c67f41dba6504ba3231e118258779421cb8f4f99104de71f6` (the same value as the release's
own `.sha256` file).

`build.sh` handles the source like this:

1. It downloads the tarball once into `$BASICLY_SRC_DIR/graphviz-dl/` and checks the sha256 on every
   build.
2. It extracts the tarball to `$BASICLY_SRC_DIR/graphviz-16.1.1/`.
3. It applies `patches/graphviz/*.patch` in name order (`patch -p1`).

A stamp (the tarball's sha256 plus a hash of the patch series) makes this idempotent. Any mismatch
re-extracts from the tarball.

### No configure step

The tarball is the autotools one and has no CMakeLists.txt. Running its `configure` would run hundreds of
compile probes on the conductor. Instead:

- `native/graphviz/config.h` is written by hand for bionic, with only the macros that the compiled sources
  test.
- `native/graphviz/Makefile` lists the sources from Graphviz's own `lib/*/Makefile.am`.

The release ships the generated parsers (`lib/cgraph/grammar.c`, `scan.c`, `lib/common/htmlparse.c`) and
tables (`colortbl.h`, `entities.h`, `ps_font_equiv.h`), so no bison, flex or python runs either.

### What is built

- The libraries: cdt, cgraph, common, gvc, pathplan, xdot, label, pack, dotgen, and util (helpers that
  every library uses).
- The `core` and `dot_layout` plugins, as **builtins**. `basicly_gv.c` passes them as
  `lt_preloaded_symbols` to `gvContextPlugins(builtins, 0)`, with demand loading off. So there is no
  `dlopen` and no `config8` file at run time.

### What is left out, and why

Each of these is also explained in `config.h`.

| option | why |
|---|---|
| `ENABLE_LTDL` (libltdl, plugin `dlopen`, `config8`) | The two plugins are linked in, so there is nothing to load and nothing to read from disk |
| expat (`HAVE_EXPAT`) | No XML parser: HTML-like labels (`label=<...>`) aren't parsed. Graphviz warns "Not built with libexpat" and draws the plain node name. This also means `<IMG SRC=...>` can never reach the image loader |
| zlib (`HAVE_LIBZ`) | Only compressed output formats (svgz) need it |
| `ORTHO` (lib/ortho) | `splines=ortho` falls back to normal splines with a warning. Ortho is the slowest and least robust router, and a 320x240 picture doesn't need it |
| cairo, pango, gd, fontconfig, freetype, webp, rsvg, poppler, DevIL, GTS, X11, Quartz | No raster or font libraries at all: the PNG is drawn in Java, and text widths come from Graphviz's built-in metrics (`textspan_lut`) |
| neato, fdp, sfdp, circo, twopi, osage, patchwork, gvpr, expr, the command-line tools, Tcl/Python/Java/Lua bindings | Only `dot` layout and `xdot` output are needed |

### Patches

The patches are in `patches/graphviz/`, and all are small. The last three fix upstream bugs that the fuzz
run found (see "Fuzz").

| patch | change |
|---|---|
| `graphviz-no-exit.patch` | `graphviz_exit()` (out of memory, internal errors) and flex's fatal error call `basicly_gv_exit()`, which longjmps back to `layoutXdot` ("fatal"). Nothing calls `exit()` |
| `graphviz-storeline-zero-span.patch` | `lib/common/labels.c`: the first text span of a label was uninitialised heap, because `gv_recalloc(NULL, 1, 2)` zeroes only element 1. A label whose first line is empty (`"\n"`) then kept garbage in `free_layout`, and `free_textspan` **called it**. On the Pixel this gave `SIGBUS pc 0x0061616161616161`: a jump into the bytes of an earlier label (`aaaa...`), which is a control-flow hijack from model text. Fix: zero every new span |
| `graphviz-xlabels-no-abort.patch` | `lib/label/xlabels.c`: two `assert()`s abort on valid input: an edge label made only of empty lines next to an `xlabel`, and centres outside `int` range from huge sizes. They are replaced by a point test that works for those objects, and a clamp |
| `graphviz-xdot-undeclared-attr.patch` | `plugin/core/gvrender_core_dot.c`: xdot output set `_tdraw_`/`_hdraw_`/... with a NULL attribute symbol when the graph produced an op for an attribute it hadn't declared (`minlen=-3` + ports + `fontsize=1e9`), causing SIGSEGV. Now it only sets declared ones |

### Over the cluster

`build.sh gv` runs `cluster-build.sh <tree>/gv -f native/graphviz/Makefile ...`. In a clean
`NOCCACHE=1 build.sh gv --reconfigure` there were 129 compiles, all on a worker. The conductor ran 129
preprocess steps and 0 compiles.

In that round only the step node answered: of the other three workers, two had no route and one refused
ssh/distcc. So `cluster-build.sh` left the others out. `build.sh` now passes only the ssh-reachable
phones as `WORKERS` for the model stand-down; before this, it aborted when a listed phone was down. The
step node's distcc whitelist had also lost `clang`/`clang++` again, and was restored with the cluster
tooling's whitelist script.

### A second library

`libbasicly-gv.so` isn't linked into libai-chat.so, for three reasons:

- It is only ever loaded in the isolated process.
- It rebuilds in seconds without touching llama.cpp.
- Its exports can be checked to be exactly the 4 JNI entry points (`-fvisibility=hidden`).

Its NEEDED list is `libm.so libdl.so libc.so`, with no libc++ and no sibling library. It is 857 KB
unstripped and 737 KB in the APK. The **APK grew from 2,843,941 to 3,224,969 bytes (+381,028, +13.4%)**.
About 315 KB of that is the compressed library, and the rest is the new Java classes.

## JNI and the isolated process

The JNI entry point is
`GvNative.layoutXdot(byte[] dot, maxBytes, maxNodes, maxEdges, maxLabel) -> byte[][] {kind, messages, xdot}`.
`kind` is one of `ok | syntax | limit | layout | render | fatal`.

**Errors and warnings.** `agseterrf` captures every agerr message, in Graphviz's own text (for example
`Error: syntax error in line 1 near '->'`). stdout and stderr (fds 1 and 2) are a non-blocking pipe, which
the library drains into the same messages after each call. A full pipe drops writes rather than blocking,
so nothing reaches a console.

**State.** Each call builds and frees its own `GVC_t` and graph. A mutex serialises calls, and GvService
runs them on one worker thread. After a `fatal` (a longjmp out of Graphviz), its globals may be
half-updated. So `poisoned()` returns 1, and the process ends itself so that the next diagram gets a
fresh one.

**Server mode.** `init()` turns on Graphviz's server mode (`HTTPServerEnVar`), which makes `safefile()`
refuse every file.

**Isolation, the time bound.** Native layout can't be interrupted, so Graphviz runs in its own process.
`GvService` (`android:process=":gv"`, `android:isolatedProcess="true"`) is the only process that loads
libbasicly-gv.so. It runs as a throw-away uid (`u0_i…`, with `Process.isIsolated()` true) and has no access
to the app's files or the network.

- **Watchdog.** While a layout runs, a watchdog thread checks every 25 ms. Past **4 s** (`timeout`) or past
  **+256 MB** of RSS growth (`memory`), it replies to the client and kills the process.
- **Client.** `GvClient`, in the app, sends the request oneway with a reply binder and waits at most
  timeout + 3 s. A process death during the call counts as `crashed`. After any of these outcomes, the
  client binds afresh before the next call. The system's own restart uses a crash back-off of 10 s, then
  up to 30 min.
- **Waits.** The engine thread waits at most 7 s for a diagram, and the UI thread never waits.
- **The model is unaffected.** It stays loaded in the app process and answers the next question normally;
  `device-m4.sh` checks this in "patho".

## Limits (`Graphviz.Limits`)

| limit | value | where | why |
|---|---|---|---|
| DOT size | 8192 bytes (UTF-8) | Java before layout, and native | A 512-token reply is about 2 KB; 4x that is room for any diagram the model can write |
| nodes | 100 | native, after parsing | The picture is 320x240 px, so beyond a few dozen nodes nothing is readable. dot lays out 100 nodes in well under a second on the Pixel |
| edges | 200 | native | The same reasoning; 2 edges per node |
| label length | 200 bytes | native (every attribute whose name contains `label`) | About 50 characters fit across 320 px |
| layout time | 4 s | :gv watchdog | Normal diagrams take 15-120 ms (the first in a new process about 300 ms) |
| memory | +256 MB RSS | :gv watchdog | Normal diagrams add a few MB; the phone also holds a 2 GB model |

Refusals say what was exceeded:

- `[graphics refused: too many nodes: 150 (limit 100)]`
- `[graphics refused: too big: 9804 bytes (limit 8192)]`
- `[graphics refused: label too long: 250 bytes (limit 200)]`
- `[graphics refused: layout used more than 256 MB, stopped]`

A timeout counts as a failure: `[graphics failed to render: <...>.dot]`, followed by
`[graphics error: layout took longer than 4 s, stopped]`.

Two pathological inputs inside the size limits are in `tests/fixtures/pathological/`:

- `mincross-timeout.dot` (3.3 KB: 200 edges between 4 ranks of 25 points, with `mclimit=10000`) is stopped
  after 4.0 s.
- `minlen-memory.dot` (`a -> b [minlen=1000000]`, 36 bytes) is stopped after about 300 ms, at +280 MB.

Both were run on the Pixel, and the app process and the model were untouched.

## The xdot subset (`Xdot.java`) and the picture

**Ops parsed:**

- `E`/`e` ellipse, `P`/`p` polygon, `L` polyline, `B`/`b` B-spline (cubic pieces).
- `T` text: baseline, -1/0/1 alignment, laid-out width.
- `C`/`c` fill and pen colour: `#rrggbb`, `#rrggbbaa`, linear `[...]` and radial `(...)` gradients.
- `F` font size + name.
- `S` style: `solid`, `dashed`, `dotted`, `bold`, `setlinewidth(n)`.
- `t` font flags: bold, italic, underline and strike-through are drawn.
- `I` (image) is parsed and skipped, never loaded.

**Parsing untrusted text.** Strings are read as `n -bytes` on the UTF-8 bytes. The parser treats the text
as untrusted, because it comes from another process:

- Counts and lengths are bounds-checked.
- At most 20,000 ops and 400,000 points are accepted.
- Non-finite coordinates and coordinates above 1e9 are refused.
- Anything malformed raises a `ParseException`, and the diagram counts as failed.

**Size.** The app uses the shell's `-Gsize=3.2,2.4 -Gdpi=100`: 100 dpi, scaled **down** (never up) to fit
320x240 px, with the aspect ratio kept and Graphviz's 4-point pad.

**Drawing.** `CanvasRaster` paints on a white `ARGB_8888` bitmap:

- Filled shapes are filled, then outlined in the pen colour.
- Text is drawn in serif, sans or mono according to the font name, squeezed (`setTextScaleX`) to
  Graphviz's laid-out width.

The transcript shows the PNG under its notice at 1 px = 1 dp (`ImageSpan`).

## Diagram first (app only)

With the existing prompt, the 1.5B model never wrote G lines. "draw a diagram of how notes get to the
tablet" got `S I do not know that.` in 3 phrasings. So, like tool first, the reply is now partly given when
the question asks for a diagram.

**The question test.** `Search.wantsDiagram` matches one of draw, drawing, diagram, flowchart, sketch and
chart. It doesn't match graph or dot, so "what does a G line hold" is unaffected.

**The forced reply** (`ToolGrammar.requireDiagram`), in round 1:

1. `S Here is a diagram.`
2. `G digraph {`
3. 1-6 edges, each `G   "A" -> "B" [label="..."]`, with quoted names and a short label.
4. `G }`
5. At most one T line.

Every reply this grammar allows is valid DOT inside every limit. Tool first wins when both apply, and the
after-tool rule is unchanged: no G after a tool result.

**Tried and dropped:**

- 12 edges with free S/T lines after them: the model filled all 12 with repeats and added a junk
  `S {"tool":"diagram"}`.
- Unquoted names: the model wrote `node -> edge`, which uses DOT keywords and is a syntax error.

`--ez no_diagram_first true` turns diagram first off.

## What the shell does differently

`lib/channels.sh` runs `dot -Tpng`: Termux's Graphviz with every plugin, files readable, no time or size
limit and no isolation. It has neither the stricter check nor diagram first. Its attribute grep treats DOT
comments as text, so `image/**/=` or `image /* x */ =` passes it, while the app refuses both.
`channels.sh` is left as it is and stays the reference for the rules and notices.

The app keeps the shell's refusal rules and notices: `[graphics: <png>]`, `[graphics refused: ...]` and
`[graphics failed to render: <dot>]`. On top of these, the app:

- adds the `[graphics error: ...]` line after a failure;
- adds the limit refusals;
- saves the `.xdot` next to the `.dot` and `.png`.

## Fuzz

`Graphviz.Fuzz` sends inputs straight into the `:gv` process on the Pixel (`--ei gv_fuzz 200`). The inputs
are:

- random bytes;
- truncated and mutated valid graphs;
- token soup, deep nesting and record labels;
- valid graphs with hostile attribute values: `minlen=-3`, `fontsize=1e9`, `sides=100000`,
  `splines=ortho`, ports that don't exist, `href=file:///etc/passwd` ...

**Before the three crash patches,** seed 1 crashed the process **8 times in 200**: the jump to `0x6161...`,
two xlabels aborts, and the xdot NULL symbol. The isolation contained each crash, and each was answered as
`crashed` within the deadline.

**After the patches:** **seeds 1-6, 1,200 inputs, 0 crashes, 0 late**. Every input gave an outcome (`ok`,
`syntax`, `limit`, and a few `timeout`), and `device-m4.sh` runs 200 more each time. The crashing inputs
are kept as `tests/fixtures/crashers/`, and they must render.

A client bug was fixed on the way. After a timeout, the next request went to the dying process and looked
like a crash; the client now binds afresh first.

## Checked on the device

`tests/device-m4.sh` is part of `build.sh device-test`. It covers: render, refusals, limits, pathological
layouts, file access, the crashers, a 200-input fuzz run, and the `trust` section (see
[security.md](security.md#who-may-drive-the-extras)). Results of the M4 eval are in
[evaluation.md](evaluation.md#m4-eval).
