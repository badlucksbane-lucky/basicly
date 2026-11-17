package com.basicly;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * JUnit-free tests for basicly's Java core (the bin/ask port). Run on a step node with plain `java`,
 * never on the Pi: see tests/run.sh, which also runs the shell-parity checks.
 *   CoreTest <basicly-root> <work-dir>
 * Every check of basicly's tests/run.sh has an equivalent here (marked "shell:"), using MockModel, the
 * same canned replies as tests/mock-model. Exit status 1 on any failure.
 */
public final class CoreTest {
    private static int passed, failed;
    private static File root, work;
    /** The real guardian: basicly's guard/phrases.txt at the default limit (the APK packages the same file). */
    static Guard G;
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-04T09:05:03Z"), ZoneId.of("UTC"));

    private static void check(String name, boolean ok) {
        if (ok) passed++; else { failed++; System.out.println("FAIL " + name); }
    }
    private static void eq(String name, Object want, Object got) {
        boolean ok = want == null ? got == null : want.equals(got);
        if (!ok) System.out.println("  want: " + show(want) + "\n  got:  " + show(got));
        check(name, ok);
    }
    private static String show(Object o) { return o == null ? "null" : RunReport.quote(o.toString()); }
    private static boolean has(Basicly.Result r, Basicly.Channel ch, String regex) {
        Pattern p = Pattern.compile(regex);
        for (Basicly.Line l : r.lines) if (l.channel == ch && p.matcher(l.text).find()) return true;
        return false;
    }
    private static boolean anyLine(Basicly.Result r, String regex) {
        Pattern p = Pattern.compile(regex);
        for (Basicly.Line l : r.lines) if (p.matcher(l.text).find()) return true;
        return false;
    }

    /** A fresh copy of basicly's library plus the shell test's model-written passage, like tests/run.sh. */
    private static File freshLibrary(String name) throws IOException {
        File lib = new File(work, name);
        rm(lib);
        lib.mkdirs();
        for (File f : new File(root, "library").listFiles()) Text.writeAtomic(new File(lib, f.getName()), Text.read(f));
        Text.writeAtomic(new File(lib, "model-guess.txt"), "source: model\ndate: 2026-11-14\n\nZebras invented the telephone.\n");
        return lib;
    }
    private static void rm(File f) {
        File[] k = f.listFiles();
        if (k != null) for (File c : k) rm(c);
        f.delete();
    }
    private static String prefix() throws IOException { return Text.read(new File(root, "prompts/prefix.txt")); }

    static final class Rig {
        final File lib, log, out;
        final MockModel.Never never = new MockModel.Never();
        final List<String> said = new ArrayList<>();
        final List<String> events = new ArrayList<>();
        final Tools tools;
        Rig(String name) throws IOException {
            lib = freshLibrary(name + "-lib");
            log = new File(work, name + "-log"); rm(log);
            out = new File(work, name + "-out"); rm(out);
            tools = Tools.standard(lib, CLOCK, null, G);
        }
        Basicly with(Model m, Tools.Confirm c) throws IOException {
            return new Basicly(lib, log, tools, prefix(), m, said::add, new Graphics.DotFileSink(out, CLOCK), c, CLOCK);
        }
        Basicly.Events ev() { return (ch, t) -> events.add(ch.json + ": " + t); }
        String logText() throws IOException { return Text.read(new File(log, "20261104.log")); }
    }

    public static void main(String[] args) throws Exception {
        Locale.setDefault(Locale.GERMANY);    // decimal comma locale: output must not change
        root = new File(args[0]);
        G = Guard.load(new File(root, Guard.PHRASES), Guard.DEFAULT_LIMIT);
        work = new File(args[1]);
        work.mkdirs();

        shellChecks();
        pipelineDetails();
        searchUnits();
        toolUnits();
        jsonUnits();
        promptUnits();
        statsUnits();
        installerUnits();
        headlessAndReport();
        streamUnits();

        System.out.println("CoreTest: " + passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    // ---- the checks of basicly's tests/run.sh, one for one ----
    private static void shellChecks() throws Exception {
        Rig g = new Rig("shell");
        Basicly.Settings s = new Basicly.Settings();
        Tools tools = g.tools;

        List<Search.Hit> h = Search.library(g.lib, "which channel code is used for speech", null, 3, G, null);
        check("shell: search finds the right passage first", !h.isEmpty() && h.get(0).id.equals("line-format"));
        check("shell: search skips passages written by the model",
                !Search.ids(Search.library(g.lib, "zebras telephone invented", null, 3, G, null)).contains("model-guess"));
        check("shell: tool search matches the clock tool",
                Search.ids(Search.tools(tools.all(), "what time is it today", 1, 3)).contains("now"));

        MockModel mock = new MockModel();
        Basicly never = g.with(g.never, null);
        Basicly.Result d = never.ask("lattice chromodynamics renormalization", s, g.ev());
        check("shell: declines when nothing matches", has(d, Basicly.Channel.DECLINE, "outside my library"));
        eq("decline: exactly one line, the decline", 1, d.lines.size());
        eq("decline: text", "That is outside my library.", d.lines.get(0).text);
        eq("decline: model never run", 0, g.never.calls);
        check("decline: flagged", d.declined && d.rounds == 0);
        eq("decline: spoken through the speech sink", List.of("That is outside my library."), g.said);

        Basicly b = g.with(mock, null);
        Basicly.Result r = b.ask("which channel code is used for speech", s, g.ev());
        check("shell: spoken line is routed to speech", has(r, Basicly.Channel.SPEECH, "^The S code"));
        check("shell: text line is shown without its code", has(r, Basicly.Channel.TEXT, "^sources: line-format"));
        eq("speech line reached the speech sink", "The S code marks a spoken sentence.", g.said.get(1));
        eq("events stream in routing order", List.of("decline: That is outside my library.",
                "speech: The S code marks a spoken sentence.", "text: sources: line-format"), g.events);

        r = b.ask("how full is my storage disk", s, null);
        check("shell: tool call runs and result is shown", has(r, Basicly.Channel.TOOL, "^\\[tool\\] .*disk_usage.* -> "));
        check("shell: output after a tool call is discarded", !anyLine(r, "must never be shown"));
        check("shell: model continues after the tool result", has(r, Basicly.Channel.SPEECH, "storage check is done"));
        check("shell: diagram is rendered (M2: saved as .dot)", has(r, Basicly.Channel.GRAPHICS, "^\\[graphics saved: .*\\.dot\\]$"));
        File[] dots = g.out.listFiles();
        check("diagram file written once", dots != null && dots.length == 1);
        if (dots != null && dots.length == 1) {
            eq("diagram file holds the G lines as DOT", "digraph {\n  phone -> media\n  phone -> apps\n}\n", Text.read(dots[0]));
            eq("diagram file name <ts>-<n>.dot", "20261104-090503-1.dot", dots[0].getName());
        }

        r = b.ask("channel code baddiagram", s, null);
        check("shell: non-DOT graphics are refused", has(r, Basicly.Channel.GRAPHICS, "graphics refused"));
        eq("non-DOT refusal text", "[graphics refused: only Graphviz DOT is accepted]", r.lines.get(r.lines.size() - 1).text);
        eq("refused graphics count as gfx_bad", 1, r.gfxBad);

        b.ask("channel code badformat", s, null);
        String st = LogStats.summarise(g.log);
        check("shell: stats counts a format failure", Pattern.compile("followed line format: +3 of 4").matcher(st).find());
        check("shell: stats counts the declined question", Pattern.compile("declined \\(no match\\): +1").matcher(st).find());

        eq("shell: changing tool is refused without a yes",
                "refused: note_add changes something and needs confirmation\n", tools.call("{\"tool\":\"note_add\",\"text\":\"x\"}", null));
        String saved = tools.call("{\"tool\":\"note_add\",\"text\":\"The gate code is 4417.\"}", Tools.ALLOW);
        check("shell: changing tool runs after a yes", saved.startsWith("saved as note-"));
        check("shell: saved note is found by search",
                Search.ids(Search.library(g.lib, "gate code", null, 3, G, null)).contains("note-20261104-090503"));
        eq("shell: bad tool name is rejected", "error: bad tool call\n", tools.call("{\"tool\":\"../bin/ask\"}", null));
    }

    // ---- bin/ask's routing rules beyond the shell test ----
    private static void pipelineDetails() throws Exception {
        Basicly.Settings s = new Basicly.Settings();
        String q = "which channel code is used for speech";

        // the tool round: messages fed back, the reply stopped at X, the log
        Rig g = new Rig("tool");
        MockModel mock = new MockModel();
        Basicly.Result r = g.with(mock, null).ask("how full is my storage disk", s, null);
        eq("tool loop: two model calls", 2, mock.calls.size());
        eq("tool loop: generation stopped at the X line", true, mock.stoppedBySink.get(0));
        eq("tool loop: second reply ran to its end", false, mock.stoppedBySink.get(1));
        List<Model.Msg> m2 = mock.calls.get(1);
        eq("tool loop: 4 messages in round 2", 4, m2.size());
        eq("tool loop: roles", "system user assistant user", m2.get(0).role + " " + m2.get(1).role + " " + m2.get(2).role + " " + m2.get(3).role);
        eq("tool loop: assistant message = the lines so far, X included",
                "S Checking your storage.\nX {\"tool\":\"disk_usage\",\"path\":\"/\"}\n", m2.get(2).content);
        eq("tool loop: R message (newlines -> spaces)", "R error: not available yet ", m2.get(3).content);
        eq("tool loop: first two messages unchanged", mock.calls.get(0).get(1).content, m2.get(1).content);
        eq("tool loop: tool call recorded", "{\"tool\":\"disk_usage\",\"path\":\"/\"}", r.toolCalls.get(0).json);
        eq("tool loop: rounds", 2, r.rounds);
        eq("tool loop: lines counted (not the discarded one)", 8, r.nlines);
        eq("tool loop: [tool] line", "[tool] {\"tool\":\"disk_usage\",\"path\":\"/\"} -> error: not available yet ", r.lines.get(1).text);
        String log = g.logText();
        String want = "== 2026-11-04T09:05:03\nQ how full is my storage disk\nP \n"
                + "S Checking your storage.\nX {\"tool\":\"disk_usage\",\"path\":\"/\"}\nR error: not available yet \n"
                + "S Your storage check is done.\nT sources: disk_usage\nG digraph {\nG   phone -> media\nG   phone -> apps\nG }\n";
        check("log: bin/ask's format, line for line", log.startsWith(want));
        check("log: STAT line", Pattern.compile("\nSTAT lines=8 bad=0 rounds=2 secs=\\d+ first=\\d+ gfx_bad=0 guard=0\n$").matcher(log).find());
        check("log file named YYYYMMDD.log", r.logFile.endsWith("20261104.log"));

        // decline log, P line with ids
        Rig gd = new Rig("decline");
        gd.with(gd.never, null).ask("lattice chromodynamics renormalization", s, null);
        eq("log: decline", "== 2026-11-04T09:05:03\nQ lattice chromodynamics renormalization\nP \nS That is outside my library.\nSTAT declined=1 guard=0\n", gd.logText());
        Rig gp = new Rig("plog");
        gp.with(new MockModel(), null).ask(q, s, null);
        check("log: P lists the passage ids, space separated", gp.logText().contains("\nP line-format\n"));

        // open: no match, the model still runs, with (none) for both
        Rig go = new Rig("open");
        MockModel om = new MockModel();
        Basicly.Settings open = new Basicly.Settings();
        open.open = true;
        Basicly.Result ro = go.with(om, null).ask("lattice chromodynamics renormalization", open, null);
        check("open: model runs with no match", om.calls.size() == 1 && !ro.declined);
        eq("open: prompt has (none) for passages and tools",
                "Passages:\n(none)\n\nTools:\n(none)\n\nQuestion: lattice chromodynamics renormalization", om.calls.get(0).get(1).content);

        // options reach the model: defaults, and the no-grammar switch, through ask()
        eq("options: grammar on by default", true, om.options.get(0).grammar);
        eq("options: max tokens 512 (the new default)", 512, om.options.get(0).maxTokens);
        eq("options: temperature 0.2", 0.2, om.options.get(0).temperature);
        Basicly.Settings hs = Headless.settings(true, false, 0, 0);
        MockModel nm = new MockModel();
        new Rig("nogrammar").with(nm, null).ask(q, hs, null);
        eq("options: no_grammar extra -> grammar off at the model", false, nm.options.get(0).grammar);
        MockModel tm = new MockModel();
        new Rig("maxtok").with(tm, null).ask(q, Headless.settings(false, false, 64, 0), null);
        eq("options: max_tokens extra reaches the model", 64, tm.options.get(0).maxTokens);
        eq("options: grammar stays on", true, tm.options.get(0).grammar);

        // max rounds
        Rig gm = new Rig("rounds");
        MockModel always = new MockModel("S Again.\nX {\"tool\":\"now\"}\n");
        Basicly.Result rm = gm.with(always, null).ask(q, s, null);
        eq("max rounds: 4 rounds", 4, rm.rounds);
        eq("max rounds: 4 model calls", 4, always.calls.size());
        eq("max rounds: tool run 3 times", 3, rm.toolCalls.size());
        eq("max rounds: last line", Basicly.TOO_MANY_TOOLS, rm.lines.get(rm.lines.size() - 1).text);
        eq("max rounds: last line is a notice", Basicly.Channel.NOTICE, rm.lines.get(rm.lines.size() - 1).channel);
        eq("max rounds: 8 messages in the 4th call", 8, always.calls.get(3).size());
        eq("max rounds: now's result fed back", "R Wed Nov  4 09:05:03 UTC 2026 ", always.calls.get(1).get(3).content);
        check("max rounds: STAT rounds=4", gm.logText().contains(" rounds=4 "));
        Basicly.Settings two = new Basicly.Settings();
        two.maxRounds = 2;
        MockModel always2 = new MockModel("S Again.\nX {\"tool\":\"now\"}\n");
        Basicly.Result r2 = new Rig("rounds2").with(always2, null).ask(q, two, null);
        check("max rounds setting honoured", r2.rounds == 2 && r2.toolCalls.size() == 1);

        // line rules
        Basicly.Result p = run("S hi\nT no newline at the end");
        eq("partial last line is routed", "no newline at the end", p.lines.get(1).text);
        eq("partial last line is counted", 2, p.nlines);
        Basicly.Result e = run("S a\n\n\nT b\n\n");
        eq("empty lines skipped", 2, e.nlines);
        eq("empty lines: nothing routed for them", 2, e.lines.size());
        eq("first line T is bad once", 1, run("T x\nS y\n").bad);
        Basicly.Result j = run("junk\nmore junk\nS ok\nZ z\n");
        eq("first non-coded line counted once, later ones each", 3, j.bad);
        eq("non-coded lines shown as text", Basicly.Channel.TEXT, j.lines.get(0).channel);
        eq("non-coded line shown whole", "junk", j.lines.get(0).text);
        eq("good reply has bad=0", 0, run("S a\nT b\n").bad);
        Basicly.Result sa = run("S\nS a\n");
        check("'S' alone is not an S line: bad once, shown as text", sa.bad == 1 && sa.lines.get(0).channel == Basicly.Channel.TEXT);
        check("formatOk false for a non-coded line", !j.formatOk());
        check("formatOk true for a good reply", run("S a\nT b\nG graph {}\n").formatOk());
        check("formatOk false when the first line is T", !run("T a\nS b\n").formatOk());

        // graphics buffering
        Basicly.Result gg = run("S a\nG digraph {\nG a -> b\nG }\nS b\nG graph { c }\n");
        List<String> gl = texts(gg, Basicly.Channel.GRAPHICS);
        eq("G: two diagrams (flushed by the S line, and at the end)", 2, gl.size());
        eq("G: flushed before the next S line is shown", Basicly.Channel.GRAPHICS, gg.lines.get(1).channel);
        eq("G: the final one flushed at the end", Basicly.Channel.GRAPHICS, gg.lines.get(gg.lines.size() - 1).channel);
        Basicly.Result gx = runMock(new MockModel("S a\nG digraph {\nG }\nX {\"tool\":\"now\"}\n", "S done\n"));
        eq("G: flushed before an X line runs the tool", Basicly.Channel.GRAPHICS, gx.lines.get(1).channel);
        eq("G: then the tool", Basicly.Channel.TOOL, gx.lines.get(2).channel);
        Basicly.Result ga = run("S a\nG digraph { node [image = \"/etc/passwd\"] }\n");
        eq("G: forbidden attribute refused", Graphics.REFUSED_ATTRIBUTE, texts(ga, Basicly.Channel.GRAPHICS).get(0));
        eq("G: forbidden attribute is gfx_bad", 1, ga.gfxBad);
        eq("G: fontname refused, any case", Graphics.REFUSED_ATTRIBUTE, Graphics.check("graph { FontName\t= x }\n"));
        eq("G: strict graph accepted", null, Graphics.check("strict digraph { a }\n"));
        eq("G: 'Digraph' (capital) refused", Graphics.REFUSED_NOT_DOT, Graphics.check("Digraph { a }\n"));
        eq("G: attribute name split over two lines is not matched (grep is per line)", null, Graphics.check("digraph { image\n= x }\n"));
        eq("G: a G line then a T line", Basicly.Channel.GRAPHICS, run("S a\nG digraph { a }\nT t\n").lines.get(1).channel);

        // a failing model
        Rig gf = new Rig("fail");
        Model boom = (msgs, o, sink) -> { sink.piece("S partial\n"); throw new IOException("native says no"); };
        Basicly.Result rf = gf.with(boom, null).ask(q, s, null);
        eq("model failure: error kept", "native says no", rf.error);
        check("model failure: shown as a notice", has(rf, Basicly.Channel.NOTICE, "^\\[error\\] native says no$"));
        check("model failure: lines before it were routed", has(rf, Basicly.Channel.SPEECH, "^partial$"));
        check("model failure: STAT still logged", gf.logText().contains("STAT lines=1 bad=0 rounds=1"));
        Basicly.Result silent = run("");
        eq("no reply: notice", Basicly.NO_REPLY, silent.lines.get(0).text);
        check("no reply: STAT lines=0 first=-", lastRig.logText().contains("STAT lines=0 bad=0 rounds=1 secs=0 first=- gfx_bad=0 guard=0\n"));

        // note_add end to end through ask(): refused by default, runs with the yes hook, then found
        Rig gn = new Rig("note");
        String x = "S I will save that.\nX {\"tool\":\"note_add\",\"text\":\"The blue bike lock code is 9921.\"}\n";
        Basicly.Result nr = gn.with(new MockModel(x, "S Saved.\n"), null).ask("remember the bike lock code is 9921", s, null);
        eq("note_add via ask: refused by default",
                "refused: note_add changes something and needs confirmation ", nr.toolCalls.get(0).result);
        check("note_add via ask: offered as a tool", nr.toolsOffered.contains("note_add"));
        check("note_add via ask: nothing saved", !new File(gn.lib, "note-20261104-090503.txt").exists());
        Basicly.Result ny = gn.with(new MockModel(x, "S Saved.\n"), Headless.confirmFor(true)).ask("remember the bike lock code is 9921", s, null);
        eq("note_add via ask: runs with the yes hook", "saved as note-20261104-090503 ", ny.toolCalls.get(0).result);
        check("note_add via ask: then found by search",
                Search.ids(Search.library(gn.lib, "bike lock code", null, 3, G, null)).contains("note-20261104-090503"));
        Basicly.Result nn = gn.with(new MockModel(x.replace("9921", "1"), "S no\n"), Headless.confirmFor(false)).ask("remember x", s, null);
        check("note_add via ask: confirmFor(false) refuses", nn.toolCalls.get(0).result.startsWith("refused: note_add"));
        Basicly.Result nd = gn.with(new MockModel(x, "S no\n"), (n, js) -> Tools.Decision.DENY).ask("remember x", s, null);
        eq("confirm hook DENY -> refused by user", "refused by user ", nd.toolCalls.get(0).result);
    }

    private static List<String> texts(Basicly.Result r, Basicly.Channel ch) {
        List<String> out = new ArrayList<>();
        for (Basicly.Line l : r.lines) if (l.channel == ch) out.add(l.text);
        return out;
    }
    private static int runs;
    private static Rig lastRig;
    private static Basicly.Result run(String reply) throws Exception { return runMock(new MockModel(reply)); }
    private static Basicly.Result runMock(MockModel m) throws Exception {
        Rig g = new Rig("run" + (runs++));
        lastRig = g;
        return g.with(m, null).ask("which channel code is used for speech", new Basicly.Settings(), null);
    }

    // ---- search ----
    private static void searchUnits() throws Exception {
        eq("terms: lowercase, stop words and short words dropped, de-duplicated",
                List.of("channel", "code", "speech"), Search.terms("Which CHANNEL code is used for speech? speech!"));
        eq("terms: punctuation splits", List.of("gate", "code", "4417"), Search.terms("gate-code:4417"));
        eq("terms: only stop words", List.of(), Search.terms("what is the"));
        eq("terms: null", List.of(), Search.terms(null));
        eq("defaultMin 1 term", 1, Search.defaultMin(1));
        eq("defaultMin 2 terms", 1, Search.defaultMin(2));
        eq("defaultMin 3 terms", 2, Search.defaultMin(3));
        eq("normalize runs to one space", " a b ", Search.normalize("--A,,b!!"));

        File lib = new File(work, "search-lib");
        rm(lib); lib.mkdirs();
        w(lib, "a.txt", "source: user\ndate: zebra\n\nThe gate code is blue.\n");
        w(lib, "b.txt", "source: user\n\ngate\n");
        w(lib, "c.txt", "SOURCE:  Model \t\n\ngate code blue zebra\n");
        w(lib, "d.txt", "source: user\n \t\ngate code blue\n");
        w(lib, "e.txt", "source: user\ngate code blue\n");
        w(lib, ".f.txt", "source: user\n\ngate code blue\n");
        w(lib, "g.md", "source: user\n\ngate code blue\n");
        w(lib, "h.txt", "");
        w(lib, "i.txt", "source: user\n\ngates codes\n");
        new File(lib, "dir.txt").mkdirs();
        List<Search.Hit> h = Search.library(lib, "gate code blue", null, 10, G, null);
        eq("library: score desc, id asc; header not searched; model, dotfile, .md, empty, all-header skipped",
                "[3\ta, 3\td]", h.toString());
        eq("library: header words not searched", List.of(), Search.library(lib, "zebra", null, 10, G, null));
        eq("library: top N", 1, Search.library(lib, "gate code blue", null, 1, G, null).size());
        eq("library: top 0", 0, Search.library(lib, "gate code blue", null, 0, G, null).size());
        eq("library: min override", "[3\ta, 3\td, 1\tb]", Search.library(lib, "gate code blue", 1, 10, G, null).toString());
        eq("library: two terms -> min 1", "[2\ta, 2\td, 1\tb]", Search.library(lib, "gate code", null, 10, G, null).toString());
        eq("library: whole words only", List.of(), Search.library(lib, "gat", null, 10, G, null));
        eq("library: missing dir", List.of(), Search.library(new File(work, "nope"), "gate", null, 3, G, null));
        eq("tools: words line searched", List.of("disk_usage"), Search.ids(Search.tools(Tools.standard(lib, CLOCK, null, G).all(), "storage", 1, 3)));
        eq("tools: the 'desc' header word matches every tool, as in the shell",
                List.of("battery", "disk_usage", "note_add"), Search.ids(Search.tools(Tools.standard(lib, CLOCK, null, G).all(), "desc", 1, 3)));
    }

    private static void w(File dir, String name, String text) throws IOException { Text.writeAtomic(new File(dir, name), text); }

    // ---- tools ----
    private static void toolUnits() throws Exception {
        // the registry vs the shell tools' header lines
        Tools std = Tools.standard(new File(work, "tools-lib"), CLOCK, null, G);
        File[] shell = new File(root, "tools").listFiles();
        List<String> names = new ArrayList<>();
        for (File f : shell) {
            names.add(f.getName());
            Map<String, String> hd = new HashMap<>();
            for (String line : Text.awkLines(Text.read(f))) {
                for (String k : new String[]{"desc", "words", "mode"}) {
                    if (line.startsWith("# " + k + ":") && !hd.containsKey(k)) hd.put(k, line.substring(k.length() + 3).replaceFirst("^[ \\t]+", ""));
                }
            }
            Tools.Tool t = std.get(f.getName());
            check("registry has shell tool " + f.getName(), t != null);
            if (t == null) continue;
            eq("registry desc = tools/" + f.getName(), hd.get("desc"), t.desc);
            eq("registry words = tools/" + f.getName(), hd.get("words"), t.words);
            eq("registry mode = tools/" + f.getName(), hd.get("mode"), t.mode);
        }
        eq("registry has exactly the shell tools", names.size(), std.all().size());

        eq("call: not JSON", "error: bad tool call\n", std.call("now", null));
        eq("call: empty", "error: bad tool call\n", std.call("", null));
        eq("call: null", "error: bad tool call\n", std.call(null, null));
        eq("call: array", "error: bad tool call\n", std.call("[\"now\"]", null));
        eq("call: no .tool", "error: bad tool call\n", std.call("{}", null));
        eq("call: .tool null", "error: bad tool call\n", std.call("{\"tool\":null}", null));
        eq("call: upper case", "error: bad tool call\n", std.call("{\"tool\":\"Now\"}", null));
        eq("call: digit first", "error: bad tool call\n", std.call("{\"tool\":\"1now\"}", null));
        eq("call: path", "error: bad tool call\n", std.call("{\"tool\":\"../bin/ask\"}", null));
        eq("call: number", "error: bad tool call\n", std.call("{\"tool\":5}", null));
        eq("call: true -> a name", "error: no such tool: true\n", std.call("{\"tool\":true}", null));
        eq("call: unknown", "error: no such tool: rm_rf\n", std.call("{\"tool\":\"rm_rf\"}", null));
        eq("call: trailing newline in the name is stripped ($(...))", "Wed Nov  4 09:05:03 UTC 2026\n", std.call("{\"tool\":\"now\\n\"}", null));
        eq("call: a second object makes two names", "error: bad tool call\n", std.call("{\"tool\":\"now\"} {\"tool\":\"now\"}", null));
        eq("call: later duplicate key wins", "error: no such tool: zzz\n", std.call("{\"tool\":\"now\",\"tool\":\"zzz\"}", null));
        eq("call: unterminated", "error: bad tool call\n", std.call("{\"tool\":\"now\"", null));
        eq("now: date's format", "Wed Nov  4 09:05:03 UTC 2026\n", std.call("{\"tool\":\"now\"}", null));
        eq("now: two-digit day", "Sat Nov 14 21:50:12 CST 2026",
                Tools.Now.format(ZonedDateTime.of(2026, 11, 14, 21, 50, 12, 0, ZoneId.of("America/Chicago"))));
        eq("battery: not yet", "error: not available yet\n", std.call("{\"tool\":\"battery\"}", null));
        eq("disk_usage: not yet", "error: not available yet\n", std.call("{\"tool\":\"disk_usage\",\"path\":\"~\"}", null));
        eq("note_add: refused by default", "refused: note_add changes something and needs confirmation\n",
                std.call("{\"tool\":\"note_add\",\"text\":\"hi\"}", Tools.REFUSE));
        eq("note_add: refused with a null hook", "refused: note_add changes something and needs confirmation\n",
                std.call("{\"tool\":\"note_add\",\"text\":\"hi\"}", null));
        eq("note_add: user said no", "refused by user\n", std.call("{\"tool\":\"note_add\",\"text\":\"hi\"}", (n, j) -> Tools.Decision.DENY));
        eq("note_add: no text", "error: no text given\n", std.call("{\"tool\":\"note_add\"}", Tools.ALLOW));
        eq("note_add: empty text", "error: no text given\n", std.call("{\"tool\":\"note_add\",\"text\":\"\"}", Tools.ALLOW));
        boolean[] asked = {false};
        std.call("{\"tool\":\"now\"}", (n, j) -> { asked[0] = true; return Tools.Decision.DENY; });
        check("read tools never ask", !asked[0]);
        File tl = new File(work, "tools-lib");
        rm(tl);
        eq("note_add: saved", "saved as note-20261104-090503\n", std.call("{\"tool\":\"note_add\",\"text\":\"Gate code 4417.\"}", Tools.ALLOW));
        eq("note_add: the passage, as tools/note_add writes it", "source: user\ndate: 2026-11-04\n\nGate code 4417.\n",
                Text.read(new File(tl, "note-20261104-090503.txt")));
        std.call("{\"tool\":\"note_add\",\"text\":42}", Tools.ALLOW);
        eq("note_add: a number is written as jq -r prints it", "source: user\ndate: 2026-11-04\n\n42\n",
                Text.read(new File(tl, "note-20261104-090503.txt")));

        Tools custom = new Tools(G).add(new Tools.Tool("big", "big {}", "big", "read") {
            @Override public String run(Map<String, Object> c) { return "x".repeat(5000); }
        }).add(new Tools.Tool("boom", "boom {}", "boom", "read") {
            @Override public String run(Map<String, Object> c) throws Exception { throw new IOException("kaput"); }
        });
        eq("output capped at 2000 chars", 2000, custom.call("{\"tool\":\"big\"}", null).length());
        eq("a failing tool reports an error", "error: kaput\n", custom.call("{\"tool\":\"boom\"}", null));
    }

    // ---- json ----
    @SuppressWarnings("unchecked")
    private static void jsonUnits() throws Exception {
        Map<String, Object> m = (Map<String, Object>) Json.parse(" {\"a\": [1, -2.5e3, true, false, null], \"b\": \"x\\\"\\u0041\\n\", \"c\": {}} ");
        eq("json: array", "[1,-2.5e3,true,false,null]", Json.compact(m.get("a")));
        eq("json: escapes", "x\"A\n", m.get("b"));
        eq("json: empty object", "{}", Json.compact(m.get("c")));
        eq("json raw: string", "x", Json.raw("x"));
        eq("json raw: null", "", Json.raw(null));
        eq("json raw: false", "", Json.raw(Boolean.FALSE));
        eq("json raw: object", "{\"k\":1}", Json.raw(Json.parse("{\"k\":1}")));
        for (String bad : new String[]{"", "{", "{\"a\"}", "{\"a\":}", "[1,]", "01", "1.", "\"\\x\"", "tru", "{\"a\":1}x", "\"a\nb\""}) {
            boolean threw = false;
            try { Json.parse(bad); } catch (Json.Error e) { threw = true; }
            check("json rejects " + RunReport.quote(bad), threw);
        }
        boolean[] ok = {true};
        eq("json sequence", 2, Json.parseSequence("{} [1]", ok).size());
        check("json sequence complete", ok[0]);
        eq("json sequence stops at garbage", 1, Json.parseSequence("{} xyz", ok).size());
        check("json sequence incomplete", !ok[0]);
    }

    // ---- prompt ----
    private static void promptUnits() throws Exception {
        eq("prompt: system strips trailing newlines only", "a\n\nb", Prompt.system("a\n\nb\n\n\n"));
        eq("prompt: user, passages and tools",
                "Passages:\n[passage p1]\nsource: user\n\nText one.\n\n[passage p2]\nTwo\n\n\nTools:\nX {\"tool\":\"now\"} - the current date and time\n\nQuestion: what?",
                Prompt.user("what?", List.of("p1", "p2"), List.of("source: user\n\nText one.\n\n", "Two"), List.of("now {} - the current date and time")));
        eq("prompt: none", "Passages:\n(none)\n\nTools:\n(none)\n\nQuestion: q", Prompt.user("q", List.of(), List.of(), List.of()));
        Rig g = new Rig("prompt");
        MockModel mm = new MockModel();
        g.with(mm, null).ask("which channel code is used for speech", new Basicly.Settings(), null);
        eq("prompt: system message is prefix.txt (as $(cat))", Text.stripTrailingNewlines(prefix()), mm.calls.get(0).get(0).content);
        eq("prompt: user message for the speech question",
                "Passages:\n[passage line-format]\n" + Text.stripTrailingNewlines(Text.read(new File(root, "library/line-format.txt")))
                        + "\n\n\nTools:\n(none)\n\nQuestion: which channel code is used for speech", mm.calls.get(0).get(1).content);
    }

    // ---- stats ----
    private static void statsUnits() throws Exception {
        File d = new File(work, "stats-empty");
        rm(d); d.mkdirs();
        eq("stats: no logs", "no logs yet in " + d.getPath() + "\n", LogStats.summarise(d));
        File s = new File(work, "stats");
        rm(s); s.mkdirs();
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 8; i++) b.append("== t\nQ q\nSTAT lines=2 bad=").append(i == 0 ? 0 : 1).append(" rounds=1 secs=").append(i < 4 ? 3 : 2).append(" first=- gfx_bad=0\n");
        b.append("== t\nSTAT lines=0 bad=0 rounds=1 secs=0 first=- gfx_bad=0\n== t\nSTAT declined=1\n");
        w(s, "20261101.log", b.toString());
        eq("stats: C rounding (12.5 -> 12), no first-line average when all '-'",
                "questions asked:        10\ndeclined (no match):    1\nflagged by guardian:    0\nanswered by the model:  8\nfollowed line format:   1 of 8 (12%)\n"
                        + "bad graphics:           0\naverage seconds:        2.5\nno reply from model:    1\n", LogStats.summarise(s));
        eq("awk number: prefix", 12.0, LogStats.num("12abc"));
        eq("awk number: none", 0.0, LogStats.num("abc"));
        eq("fixed: half-even on the binary value", "0.1", LogStats.fixed(0.15, 1));   // 0.15 is 0.1499999...
    }

    // ---- data install ----
    private static void installerUnits() throws Exception {
        File dst = new File(work, "install");
        rm(dst);
        Map<String, String> files = new HashMap<>();
        files.put("library/a.txt", "source: document\n\nA\n");
        files.put("library/b.txt", "source: document\n\nB\n");
        files.put(DataInstaller.PREFIX, "prefix v1\n");
        files.put(DataInstaller.GRAMMAR, "root ::= \"S \"\n");
        DataInstaller.Assets a = new DataInstaller.Assets() {
            @Override public String[] list(String dir) {
                List<String> n = new ArrayList<>();
                for (String k : files.keySet()) if (k.startsWith(dir + "/")) n.add(k.substring(dir.length() + 1));
                return n.toArray(new String[0]);
            }
            @Override public InputStream open(String p) throws IOException {
                String v = files.get(p);
                if (v == null) throw new IOException("no asset " + p);
                return new ByteArrayInputStream(v.getBytes(StandardCharsets.UTF_8));
            }
        };
        List<String> wrote = DataInstaller.install(a, dst);
        eq("install: first run writes everything", 4, wrote.size());
        check("install: log/ and out/ created", new File(dst, "log").isDirectory() && new File(dst, "out").isDirectory());
        w(new File(dst, "library"), "a.txt", "source: user\n\nEdited by the user\n");
        w(new File(dst, "library"), "mine.txt", "source: user\n\nAdded by adb push\n");
        new File(dst, "library/b.txt").delete();
        files.put(DataInstaller.PREFIX, "prefix v2\n");
        wrote = DataInstaller.install(a, dst);
        eq("install: second run writes only the missing passage and the changed prefix", List.of("library/b.txt", DataInstaller.PREFIX), wrote);
        eq("install: user-edited passage kept", "source: user\n\nEdited by the user\n", Text.read(new File(dst, "library/a.txt")));
        eq("install: user-added passage kept", "source: user\n\nAdded by adb push\n", Text.read(new File(dst, "library/mine.txt")));
        eq("install: prefix refreshed", "prefix v2\n", Text.read(new File(dst, DataInstaller.PREFIX)));
        eq("install: nothing to do", List.of(), DataInstaller.install(a, dst));
        // from basicly/ itself, the APK's asset source
        File real = new File(work, "install-real");
        rm(real);
        DataInstaller.install(DataInstaller.folder(root), real);
        eq("install from basicly/: prefix byte-identical", Text.read(new File(root, DataInstaller.PREFIX)), Text.read(new File(real, DataInstaller.PREFIX)));
        eq("install from basicly/: grammar byte-identical", Text.read(new File(root, DataInstaller.GRAMMAR)), Text.read(new File(real, DataInstaller.GRAMMAR)));
        eq("install from basicly/: every passage", new File(root, "library").list().length, new File(real, "library").list().length);
    }

    // ---- headless extras and last-run.json ----
    private static void headlessAndReport() throws Exception {
        Basicly.Settings d = Headless.settings(false, false, 0, 0);
        check("headless defaults: grammar on, closed, 512 tokens, 0.2, context 8192", d.grammar && !d.open && d.maxTokens == 512 && d.temperature == 0.2 && d.contextSize == 8192);
        Basicly.Settings x = Headless.settings(true, true, 0, 128);
        check("headless: no_grammar, open, n_predict alias", !x.grammar && x.open && x.maxTokens == 128);
        eq("headless: max_tokens wins over n_predict", 50, Headless.settings(false, false, 50, 128).maxTokens);
        eq("headless: clamp", Headless.MAX_N_PREDICT, Headless.settings(false, false, 99999, 0).maxTokens);
        check("headless: yes -> ALLOW", Headless.confirmFor(true) == Tools.ALLOW);
        check("headless: no yes -> REFUSE", Headless.confirmFor(false) == Tools.REFUSE);
        check("UI default settings = headless defaults", new Basicly.Settings().grammar && new Basicly.Settings().maxTokens == Headless.DEFAULT_N_PREDICT);

        Rig g = new Rig("report");
        MockModel mm = new MockModel() {
            @Override public Stats generate(List<Msg> messages, Options o, Sink sink) {
                Stats s = super.generate(messages, o, sink);
                s.promptTokens = 100; s.promptMs = 2000; s.genMs = 1000; s.cachedTokens = 400;
                s.stop = s.stopped ? "sink" : Stats.stopName(2);   // as Engine.LlamaModel sets it
                return s;
            }
        };
        RunReport r = new RunReport();
        r.source = "headless"; r.question = "how full is my storage disk"; r.maxTokens = 300; r.temperature = 0.2;
        r.result = g.with(mm, null).ask(r.question, new Basicly.Settings(), null);
        String j = r.toJson();
        check("report: question", j.contains("\"question\": \"how full is my storage disk\","));
        check("report: tools offered", j.contains("\"tools_offered\": [\"disk_usage\"],"));
        check("report: tool call", j.contains("\"tool_calls\": [{\"round\": 1, \"call\": \"{\\\"tool\\\":\\\"disk_usage\\\",\\\"path\\\":\\\"/\\\"}\", \"result\": \"error: not available yet \"}],"));
        check("report: a speech line with its channel", j.contains("{\"channel\": \"speech\", \"text\": \"Checking your storage.\"}"));
        check("report: a graphics line", j.contains("{\"channel\": \"graphics\", \"text\": \"[graphics saved: "));
        check("report: rounds", j.contains("\"rounds\": 2,"));
        check("report: prompt tokens summed over rounds", j.contains("\"prompt_tokens\": 200,") && j.contains("\"cached_tokens\": 800,"));
        check("report: prompt tok/s", j.contains("\"prompt_tok_s\": 50.00,"));
        check("report: declined false", j.contains("\"declined\": false,"));
        check("report: format_ok", j.contains("\"format_ok\": true,"));
        check("report: per-round stop flag", j.contains("\"stopped_at_x\": true") && j.contains("\"stopped_at_x\": false"));
        check("report: per-round stop reason (sink at X, then the model's own end at a line end)",
                j.contains("\"stopped_at_x\": true, \"stop\": \"sink\"}") && j.contains("\"stopped_at_x\": false, \"stop\": \"eog_line_end\"}"));
        // the native lastStopReason() codes (patches/ai_chat-sampler-line-end-eog.patch)
        eq("stop name 0", "unknown", Model.Stats.stopName(0));
        eq("stop name 1", "eog", Model.Stats.stopName(1));
        eq("stop name 2", "eog_line_end", Model.Stats.stopName(2));
        eq("stop name 3", "max_tokens", Model.Stats.stopName(3));
        eq("stop name other", "unknown", Model.Stats.stopName(7));
        eq("report: summary", "load 0 ms | 2 round(s) | prompt 200 tok (+800 cached) in 4000 ms (50.00 tok/s) | gen "
                + r.genTokens() + " tok in 2000 ms (" + String.format(Locale.ROOT, "%.2f", r.genTokPerSec()) + " tok/s)", r.summary());
        Text.writeAtomic(new File(work, "report-ok.json"), j);

        RunReport dr = new RunReport();
        dr.question = "lattice";
        dr.result = g.with(g.never, null).ask("lattice chromodynamics renormalization", new Basicly.Settings(), null);
        String dj = dr.toJson();
        check("report: declined true", dj.contains("\"declined\": true,"));
        eq("report: declined summary", "declined (model not run)", dr.summary());
        Text.writeAtomic(new File(work, "report-declined.json"), dj);

        RunReport er = new RunReport();
        er.error = "no .gguf model in /x \"y\"";
        check("report: error", !er.ok() && er.toJson().contains("\"error\": \"no .gguf model in /x \\\"y\\\"\","));
        Text.writeAtomic(new File(work, "report-error.json"), er.toJson());
    }

    // ---- Model.stream: Engine.LlamaModel's token loop (iteration-2 gap 3: the patch's own "\n" is not a token) ----
    /** A fake native token stream: the pieces generateNextToken() would return, then lastStopReason(). */
    static final class FakeTokens implements Model.Tokens {
        final List<String> pieces; final int reason; int pulled;
        FakeTokens(int reason, String... pieces) { this.reason = reason; this.pieces = List.of(pieces); }
        @Override public String next() { return pulled < pieces.size() ? pieces.get(pulled++) : null; }
        @Override public int stopReason() { return reason; }
    }
    private static Model.Stats streamed(FakeTokens t, Model.Sink sink) throws Exception {
        Model.Stats st = new Model.Stats(); Model.stream(t, sink, st); return st;
    }
    /** A model that streams each call's FakeTokens through Model.stream, exactly as Engine.LlamaModel does. */
    static final class TokenModel implements Model {
        final List<FakeTokens> script; int next;
        TokenModel(FakeTokens... s) { script = List.of(s); }
        @Override public Stats generate(List<Msg> messages, Options o, Sink sink) throws Exception {
            Stats st = new Stats(); Model.stream(script.get(next++), sink, st); return st;
        }
    }

    private static void streamUnits() throws Exception {
        StringBuilder got = new StringBuilder();
        Model.Sink all = p -> { got.append(p); return true; };

        Model.Stats a = streamed(new FakeTokens(2, "S hi", " there", "\n"), all);
        eq("stream eog_line_end: the added newline is not counted", 2, a.genTokens);
        eq("stream eog_line_end: stop", "eog_line_end", a.stop);
        eq("stream eog_line_end: the added newline still reaches the sink", "S hi there\n", got.toString());

        Model.Stats b = streamed(new FakeTokens(1, "S hi", "\n"), all);
        eq("stream eog: a sampled newline is counted", 2, b.genTokens);
        eq("stream eog: stop", "eog", b.stop);

        Model.Stats c = streamed(new FakeTokens(3, "S a", "\n", "T b"), all);
        eq("stream max_tokens: every piece counted", 3, c.genTokens);
        eq("stream max_tokens: stop", "max_tokens", c.stop);

        Model.Stats e = streamed(new FakeTokens(1, "S a", "", "\n"), all);
        eq("stream: an empty piece is a token but not sent", 3, e.genTokens);

        // the sink stops at an X line: the rest is never pulled, stop = sink
        FakeTokens xt = new FakeTokens(0, "S a\n", "X {}", "\n", "T never");
        Model.Sink stopAtX = p -> !p.equals("\n");   // stands in for Basicly stopping when an X line completes
        Model.Stats x = streamed(xt, stopAtX);
        check("stream sink stop: stopped, stop = sink", x.stopped && "sink".equals(x.stop));
        eq("stream sink stop: tokens up to the stop", 3, x.genTokens);
        eq("stream sink stop: nothing pulled after it", 3, xt.pulled);
        // the patch's final newline completes an X line and the sink stops on it: still not a sampled token
        Model.Stats xe = streamed(new FakeTokens(2, "S a\n", "X {}", "\n"), stopAtX);
        check("stream sink stop on the added newline: stop = sink", xe.stopped && "sink".equals(xe.stop));
        eq("stream sink stop on the added newline: not counted", 2, xe.genTokens);
        Model.Stats z = streamed(new FakeTokens(2), all);
        eq("stream: an empty reply never goes negative", 0, z.genTokens);

        // through the real entrypoint: Basicly.ask -> Model.generate -> Model.stream -> RunReport
        Rig g = new Rig("stream");
        TokenModel tm = new TokenModel(
                new FakeTokens(0, "S Let me check.\n", "X {\"tool\":\"now\"}", "\n", "T never shown\n"),
                new FakeTokens(2, "S It is", " late.", "\n"));
        RunReport r = new RunReport();
        r.question = "what time is it"; r.maxTokens = 300; r.temperature = 0.2;
        r.result = g.with(tm, null).ask(r.question, new Basicly.Settings(), null);
        eq("stream via ask: 2 rounds", 2, r.result.rounds);
        check("stream via ask: the final S line is shown", has(r.result, Basicly.Channel.SPEECH, "^It is late\\.$"));
        check("stream via ask: the rest of round 1 never shown", !anyLine(r.result, "never shown"));
        eq("stream via ask: gen_tokens = sampled tokens only (3 + 2)", 5, r.genTokens());
        String j = r.toJson();
        check("stream via ask: per_round gen_tokens and stop",
                j.contains("\"gen_tokens\": 3, \"gen_ms\": 0, \"gen_tok_s\": 0.00, \"stopped_at_x\": true, \"stop\": \"sink\"}")
                && j.contains("\"gen_tokens\": 2, \"gen_ms\": 0, \"gen_tok_s\": 0.00, \"stopped_at_x\": false, \"stop\": \"eog_line_end\"}"));
    }
}
