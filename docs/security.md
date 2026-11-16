# Security notes

What basicly treats as untrusted, and what keeps it contained. The model's output is untrusted throughout:
a tool call, a DOT diagram or a path argument can come straight from the model.

## Tool calls

- **Grammar.** The grammar only allows X lines that are a JSON object with `"tool"` first and a name
  matching `^[a-z][a-z0-9_]*$`. The app also narrows the X line to the tools and argument keys that search
  offered ([architecture.md](architecture.md#per-question-grammar-app)).
- **`bin/tool` / `Tools.call`.** These check the name again and refuse unknown tools
  (`error: no such tool: <name>`). They cap output at 2000 characters.
- **Modes.** Any tool whose mode isn't `read` needs confirmation: a yes on the terminal in the shell, or
  the confirm dialog in the app.
- **`disk_usage` path allow-list (app).** Only shared storage and the app's own dirs are allowed. Anything
  else (`/`, `/data`, `..`, `//`, prefix tricks, numbers) gives
  `error: path not allowed: <path> (allowed: ...)` without reading anything. The full rules are in
  [architecture.md](architecture.md#tools).

## The guardian (shell)

The guardian keeps uncouth text (profanity, slurs, crude sexual content, insults/harassment, threats) out
of what basicly stores, uses and says. It scores text against `guard/phrases.txt`, a weighted phrase list
written for basicly (the method is DansGuardian/e2guardian's; no list was copied). It applies in four
places:

- `note_add` denies an over-limit note and writes nothing, even after a yes or with `BASICLY_YES=1`.
- `bin/search` never returns an over-limit passage.
- `bin/ask` withholds over-limit S/T lines and stops routing a reply once the reply is over (no further
  lines, diagrams or tool calls).
- Flagged turns get `GUARD` records and `STAT ... guard=1`, so they are never used as training material.

It fails closed: if the list or the limit is broken, notes are denied, no passage is returned and every
line is withheld. It is a keyword filter, not a classifier: it misses what isn't on the list and can't
see intent. The exact rule is in [architecture.md](architecture.md#guardian). The Android app doesn't have
it yet.

## The confirm dialog

A question typed or spoken in the UI that reaches a tool whose mode isn't `read` (`note_add`) shows an
`AlertDialog` titled `Allow note_add?`, with the exact call.

**Outcomes:**

| Action | Result |
|---|---|
| Allow | `ALLOW` |
| Deny, back, tapping outside, or any other dismiss | `DENY` (`refused by user`) |
| No answer within **60 s** (`Confirmation.DEFAULT_TIMEOUT_MS`) | `DENY`, and the dialog is closed |
| Stop while the dialog is up | `DENY`, and the run stops |
| No Activity on screen | `CANNOT_ASK` |

The pipeline thread waits on the dialog (`Confirmation`, polling every 100 ms); the UI thread is never
blocked.

**Headless runs.** These never show a dialog. `--ez yes true` allows the call; otherwise the result is
`CANNOT_ASK`. The `yes` extra is itself guarded (see the next section).

`last-run.json` `.confirms` records each decision. This was proven on the Pixel with `tests/device-dialog.sh`:
it typed a question, used `uiautomator dump` to find the buttons, and tapped them with `input tap`. Allow
saved the note, and Deny and back refused it.

## Who may drive the extras

`MainActivity` is exported, because it is the launcher activity, so any installed app can start it. Many
extras are powerful:

- `prompt` with `yes` runs `note_add` with no confirm dialog.
- `gv_raw` sends raw DOT into Graphviz with no Java checks.
- There are also the fuzz, voice, TTS, cancel, mute, context and grammar extras.

So every extra is honoured only when the platform says the intent came from the shell or from basicly
itself (`Headless.extrasAllowed`):

- **Allowed:** a uid with appId 2000 (the shell), or the app's own uid.
- **Refused:** any other uid, and an unknown one (`-1`).

The uid comes from the platform: `ComponentCaller.getUid()` per intent on API 35+ (the activity is
`singleTop`, so later intents can come from other senders), and `getLaunchedFromUid()` on API 34. It is
never taken from `getReferrer()`/`getCallingPackage()`, which the sender controls or which are null for
`startActivity`. Any other launch opens the app normally, with every extra dropped and a logcat warning
(`launch from uid ... ignoring its extras [...]`). The UI's own paths are unchanged.

**The headless entry point and the DUMP guard.** The platform only reports the launching uid when it is
the app's own, or when the sender opted in with `ActivityOptions.setShareIdentityEnabled(true)`. `am start`
can't opt in. On the Pixel (API 36), a direct `am start -n com.basicly/.MainActivity` from adb reports
`-1` and is refused like any other app.

So adb uses **`com.basicly/.HeadlessActivity`**. This is an exported activity with no UI, and its manifest
entry requires `android.permission.DUMP`. That permission is `signature|privileged|development`: the
shell holds it, an ordinary app can't get it, and granting it would need a `pm grant` from adb.
`HeadlessActivity`:

- forwards its extras to `MainActivity` from basicly's uid, with `NEW_TASK|CLEAR_TOP|SINGLE_TOP`, so a
  running instance gets `onNewIntent` as before;
- then finishes;
- has its own empty task affinity, so a repeated `am start` isn't swallowed by the existing task.

Every script in the repo (`tests/device-*.sh`, `tests/eval/run.sh`) uses it.

**Proven on the Pixel:**

- adb via HeadlessActivity, cold and warm: caller uid 10129, extras honoured.
- adb straight to MainActivity: `-1`, extras ignored. `tests/device-m4.sh` section `trust` checks this on
  every run.
- Termux (uid 10314) to HeadlessActivity: `Permission Denial ... requires android.permission.DUMP`.
- Termux straight to MainActivity, with the Pixel locked: never reached the app at all, because of
  Android's background-activity-launch block (`BAL_BLOCK`). Had it been delivered, it would report `-1`
  or 10314, and both are refused.

`M4Test` "trust: ..." covers every case of the decision.

## Untrusted DOT

G lines are model output that ends up in a native C library, so the app checks them in layers. The
Graphviz build itself is described in [graphviz.md](graphviz.md).

1. **`Graphics.check` runs first.** It applies channels.sh's per-line rules: DOT only, and
   `image|shapefile|fontpath|imagepath|fontname =` refused.
   - The check runs on the text as written (the shell's behaviour) **and** on the text with DOT comments
     removed, the way Graphviz's lexer (`lib/cgraph/scan.l`) removes them. That means `/* ... */` (to the
     end if unclosed), and `//` and `#` to the end of the line, but nothing inside a `"..."` (with
     `\"`/`\\` escapes) or a nested `<...>` HTML string.
   - Each comment becomes one space, so `image/**/=` and `image /* x */ =` are refused, while a `//` inside
     a quoted URL label is kept.
   - The stripped text is only ever an extra pass, so a stripping mistake can't hide what the plain pass
     sees.
2. **A stricter check** (`Graphviz.strictCheck`) catches what the per-line regex misses:
   - `"image"=...` (a quoted name);
   - a name and its `=` on different lines;
   - `"ima" + "ge"` and `"ima\` + newline + `ge"`.

   It also refuses `<IMG` and xdot's own `_draw_`-family attributes; a user-written `_draw_` would be
   copied into the output as if Graphviz had drawn it. This check too runs on both the text as written and
   the comment-stripped text, so the cross-line and join forms with a comment in them
   (`image // c` + newline + `=`, `"ima" /* */ + "ge"`) are refused as well.
3. **Graphviz itself:**
   - It runs in server mode, so every `image`, `shapefile` or `imagepath` lookup goes through `safefile()`,
     which returns nothing ("file loading is disabled because the environment contains SERVER_NAME").
   - There is no expat, so HTML labels and their `<IMG>` are never parsed.
   - There is no plugin loading and no config file.
   - DOT has no include mechanism; cgraph's `#` lines only set the file name used in messages.

   This was checked with `--es gv_raw`, which skips the Java checks: an `image` and a `shapefile` naming a
   real app file load nothing, and `<IMG SRC=...>` loads nothing.
4. **The isolated process** can't open the app's files or reach the network, even if all of the above
   failed.
5. **`URL`, `href`, `tooltip`, `target`.** The xdot renderer has no anchor callbacks, so these are only
   copied through as plain attributes of the output text and appear in no draw op. The Java parser reads
   only `bb` and the `_*draw_` attributes, and nothing in the app opens a URL. This is checked by the
   fixture `url-href` and by the device check "files".

**Size and time limits.** These are in [graphviz.md](graphviz.md#limits-graphvizlimits). The isolated
`:gv` process, its watchdog (4 s, +256 MB) and its crash handling are in
[graphviz.md](graphviz.md#jni-and-the-isolated-process). The fuzz run that found three memory-safety bugs
in upstream Graphviz, including a control-flow hijack from model text, is in
[graphviz.md](graphviz.md#fuzz).

**The shell is weaker.** `lib/channels.sh` runs Termux's full `dot` with no size or time limit and only its
per-line attribute check, which a DOT comment between the name and `=` gets past. Treat the shell's G
channel as trusted-input only.

## Native library hygiene

`build.sh` smoke-checks both `.so`s on every build:

- only platform libraries in NEEDED;
- no RPATH/RUNPATH;
- no `com.termux` string;
- exactly the expected JNI symbols. libbasicly-gv.so exports nothing else; libai-chat.so hides
  static-library symbols with `-Wl,--exclude-libs,ALL`.

Both upstream sources are pinned: llama.cpp by commit, and Graphviz by version and sha256.

## Publishing: the leak check

No site-specific value is committed. The Android build and the device/eval scripts take every site value
from environment variables, loaded from the git-ignored `basicly/local.env`
([android-build.md](android-build.md#local-config-basiclylocalenv)). These values include the device
serial, the step-node ssh host, the cluster scripts' directory, the toolchain/NDK/source/output
directories, the model directory on the step node, and the LAN address used by a device test. Without
`local.env`, the scripts use generic defaults (adb's only attached device, toolchains under
`$HOME/toolchains`) or stop with a message naming the missing variable.

Before publishing, run:

```
bash scripts/check-public.sh --strict
```

It greps every file that would be committed (tracked files, plus untracked files that aren't ignored, but
never `local.env`) for these:

- any `192.168.` address;
- home-directory paths;
- any gmail address;
- the personal values. The script itself never contains these, not even hashed:
  - the values that `local.env` sets for the device serial, step node, workers and test LAN address,
    matched as fixed strings;
  - every `<check>:<value>` entry of `CHECK_PUBLIC_TOKENS` (from `local.env` or the environment), with
    check `hosts`, `email`, `name` or `checkout` (see `local.env.example`). Examples are host aliases, an
    e-mail user name, a first name and a private checkout directory.

It prints every hit and exits 1 if there is one.

**Without any `CHECK_PUBLIC_TOKENS` entry** (for example, no `local.env` on that machine), the
personal-value checks are off. The script warns on stderr ("personal-value checks disabled"). With
`--strict` (or `CHECK_PUBLIC_REQUIRE_LOCAL=1`), it exits 2 instead of passing, so a publish step run with
`--strict` can't pass by accident.

**Allow-list.** A genuinely needed match goes in `scripts/check-public.allow`, as
`<path glob> :: <ERE> :: <reason>`. The reason is mandatory.

**Testing the check.** `bash scripts/test-check-public.sh` tests the check and the `local.env` loading. It
uses fake values, and also the real ones in `local.env` where that file exists.
