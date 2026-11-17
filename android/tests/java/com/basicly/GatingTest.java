package com.basicly;

import java.io.File;
import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/**
 * Tests for the tool-gating round (plain JVM, run by tests/run.sh on a step node): tool first forces a call
 * only when an offered tool explains the question (Search.explains, = bin/search -f); a partial match is
 * offered but not forced. Unit checks on Search.tools / Search.first, then the real entrypoint Basicly.ask
 * with MockModel, checking the Options and the grammar (ToolGrammar.forOptions) each round actually got.
 *   GatingTest <basicly-root> <work-dir>
 */
public final class GatingTest {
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
        if (!ok) System.out.println("  want: " + want + "\n  got:  " + got);
        check(name, ok);
    }

    public static void main(String[] args) throws Exception {
        root = new File(args[0]);
        G = Guard.load(new File(root, Guard.PHRASES), Guard.DEFAULT_LIMIT);
        work = new File(args[1]);
        work.mkdirs();
        units();
        throughAsk();
        System.out.println("GatingTest: " + passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    private static List<String> first(List<Tools.Tool> tools, String q) { return first(tools, q, 1, 3); }
    private static List<String> first(List<Tools.Tool> tools, String q, int min, int top) {
        return Search.ids(Search.first(Search.tools(tools, q, min, top), List.of()));
    }
    private static List<String> offered(List<Tools.Tool> tools, String q) { return Search.ids(Search.tools(tools, q, 1, 3)); }

    /** A test tool: {@code args} goes into the desc after the name, like a real desc line. */
    private static Tools.Tool tool(String name, String args, String words) {
        return new Tools.NotYet(name, name + " " + args + " - a test tool", words, "read");
    }

    // ---- the rule itself ----
    private static void units() {
        List<Tools.Tool> std = Tools.standard(new File(work, "unused-lib"), CLOCK, null, G).all();
        // both sides of the threshold (3 * covered >= 2 * terms)
        eq("1 of 1 -> forced", List.of("now"), first(std, "what time is it"));
        eq("2 of 2 -> forced (week is a now word)", List.of("now"), first(std, "what day of the week is it"));
        eq("2 of 3 (exactly two thirds) -> forced", List.of("now"), first(std, "what is the time right now"));
        eq("1 of 2 -> offered", List.of("battery"), offered(std, "what battery does a Tesla use"));
        eq("1 of 2 -> not forced", List.of(), first(std, "what battery does a Tesla use"));
        eq("1 of 3 -> not forced", List.of(), first(std, "how much storage does an iPhone have"));
        eq("3 of 4 -> forced", List.of("disk_usage"), first(std, "how much free space is on my phone"));
        eq("2 of 4 -> not forced", List.of(), first(std, "how much free space phone cost"));
        // the threshold in integer arithmetic, with a test tool whose words are a..j style terms
        List<Tools.Tool> abc = List.of(tool("abc", "{}", "aaa bbb ccc ddd eee fff ggg"));
        eq("4 of 6 (= 2/3) -> forced", List.of("abc"), first(abc, "aaa bbb ccc ddd xxx yyy"));
        eq("3 of 5 (60%) -> not forced", List.of(), first(abc, "aaa bbb ccc xxx yyy"));
        eq("7 of 10 -> forced", List.of("abc"), first(abc, "aaa bbb ccc ddd eee fff ggg xxx yyy zzz"));
        eq("6 of 10 -> not forced", List.of(), first(abc, "aaa bbb ccc ddd eee fff xxx yyy zzz qqq"));
        // stop-word-only and empty questions: no terms, nothing offered or forced
        eq("stop words only -> nothing offered", List.of(), offered(std, "what is the"));
        eq("stop words only -> nothing forced", List.of(), first(std, "the and for are"));
        eq("empty question -> nothing forced", List.of(), first(std, ""));
        check("explains: no terms -> false", !Search.explains(std.get(0), List.of(), 0));
        // multi-tool matches
        eq("multi-tool: both offered", List.of("battery", "disk_usage"), offered(std, "how much battery is left"));
        eq("multi-tool: only the one that explains it is forced", List.of("battery"), first(std, "how much battery is left"));
        eq("multi-tool tie: both explain it -> both forced, in -t order (score, then id)", List.of("battery", "disk_usage"), first(std, "phone left"));
        eq("multi-tool: forced tools cut to the same top N", List.of("battery"), first(std, "phone left", 1, 1));
        // coverage grows with the score, so only a free-text tool can explain the question with a lower score:
        // when it is cut by the top N it is not forced either
        List<Tools.Tool> cut = List.of(tool("aaa", "{}", "xxx yyy"), tool("zzz", "{\"text\":\"...\"}", "jot"));
        eq("multi-tool: a free-text tool that explains it is forced when inside the top N", List.of("zzz"), first(cut, "jot xxx yyy qqq rrr", 1, 2));
        eq("multi-tool: ... and not when the top N cuts it (same as -t)", List.of(), first(cut, "jot xxx yyy qqq rrr", 1, 1));
        eq("min tool score applies to the forced list too", List.of(), first(std, "what time is it", 2, 3));
        // the first flag on each hit
        List<Search.Hit> h = Search.tools(std, "how much battery is left", 1, 3);
        check("hit flags: battery first, disk_usage not", h.get(0).id.equals("battery") && h.get(0).first && h.get(1).id.equals("disk_usage") && !h.get(1).first);
        eq("hit: toString unchanged (score TAB id)", "2\tbattery", h.get(0).toString());
        // free-text tools (desc shows "...")
        eq("free text: first term is a words word -> forced", List.of("note_add"), first(std, "remember that the spare key is under the blue flowerpot"));
        eq("free text: save a note ... -> forced", List.of("note_add"), first(std, "save a note that the plumber comes at noon"));
        eq("free text: keyword not first -> not forced", List.of(), first(std, "what is a good note taking app"));
        eq("free text: please remember ... -> not forced (please is first)", List.of(), first(std, "please remember the dentist is on friday"));
        eq("free text: keyword later in the question -> not forced", List.of(), first(std, "how long should I keep tax records"));
        eq("free text: a desc word (not a words word) first -> not forced", List.of(), first(std, "library dentist friday plumber"));
        List<Tools.Tool> ft = List.of(tool("jot", "{\"text\":\"...\"}", "jot"), tool("fixed", "{\"path\":\"~\"}", "jot"));
        eq("free text only when the desc shows \"...\": a fixed-argument tool is not", List.of("jot"), first(ft, "jot dentist friday plumber"));
        // the second condition: the tool must match more terms than the best passage
        List<Search.Hit> th = List.of(new Search.Hit(2, "battery", true), new Search.Hit(2, "disk_usage", true), new Search.Hit(1, "now", true), new Search.Hit(3, "x", false));
        eq("vs passage: no passage (null) -> every explaining tool", List.of("battery", "disk_usage", "now"), Search.ids(Search.first(th, null)));
        eq("vs passage: no passage (empty) -> every explaining tool", List.of("battery", "disk_usage", "now"), Search.ids(Search.first(th, List.of())));
        eq("vs passage: passage 1 -> only tools scoring 2", List.of("battery", "disk_usage"), Search.ids(Search.first(th, List.of(new Search.Hit(1, "p")))));
        eq("vs passage: tie (passage 2 = tool 2) -> the passage wins, nothing forced", List.of(), Search.ids(Search.first(th, List.of(new Search.Hit(2, "p")))));
        eq("vs passage: the BEST passage counts (list is best first)", List.of(), Search.ids(Search.first(th, List.of(new Search.Hit(2, "p"), new Search.Hit(1, "q")))));
        eq("vs passage: a non-explaining tool is never forced, even above the passage", List.of(), Search.ids(Search.first(List.of(new Search.Hit(3, "x", false)), List.of())));
    }

    // ---- through the real entrypoint: Basicly.ask -> Options -> ToolGrammar.forOptions ----
    private static Basicly basicly(String name, Model m) throws IOException {
        File lib = new File(work, name + "-lib");
        rm(lib); lib.mkdirs();
        File[] src = new File(root, "library").listFiles();
        if (src != null) for (File f : src) if (f.getName().endsWith(".txt")) Text.writeAtomic(new File(lib, f.getName()), Text.read(f));
        File log = new File(work, name + "-log"); rm(log);
        return new Basicly(lib, log, Tools.standard(lib, CLOCK, null, G), Text.read(new File(root, "prompts/prefix.txt")), m, null,
                new Graphics.DotFileSink(new File(work, name + "-out"), CLOCK), null, CLOCK);
    }
    private static void rm(File f) {
        File[] k = f.listFiles();
        if (k != null) for (File c : k) rm(c);
        f.delete();
    }

    private static void throughAsk() throws Exception {
        String base = Text.read(new File(root, "grammar/lines.gbnf"));

        // a partial match (d06): offered, not forced; the model may decline or call it
        MockModel md = new MockModel("S I do not know that.\n");
        Basicly.Result rd = basicly("g-tesla", md).ask("what battery does a Tesla use", new Basicly.Settings(), null);
        eq("ask, partial: no passage", List.of(), rd.passages);
        eq("ask, partial: battery offered", List.of("battery"), rd.toolsOffered);
        eq("ask, partial: nothing forced", List.of(), rd.toolsFirst);
        check("ask, partial: not declined by search, 1 round", !rd.declined && rd.rounds == 1);
        Model.Options od = md.options.get(0);
        check("ask, partial: round 1 not forced", !od.requireTool);
        check("ask, partial: the tool still reaches the options", od.tools.size() == 1 && od.tools.get(0).name.equals("battery"));
        Gbnf gd = new Gbnf(ToolGrammar.forOptions(base, od));
        check("ask, partial: the grammar allows a reply without a call", gd.matches("root", "S I do not know that."));
        check("ask, partial: the grammar still allows calling the offered tool", gd.matches("root", "S Checking.\nX {\"tool\":\"battery\"}"));
        check("ask, partial: the user message lists the tool", md.calls.get(0).get(md.calls.get(0).size() - 1).content.contains("X {\"tool\":\"battery\"} - battery level"));

        // d07: 1 of 3
        MockModel m7 = new MockModel("S I do not know that.\n");
        Basicly.Result r7 = basicly("g-iphone", m7).ask("how much storage does an iPhone have", new Basicly.Settings(), null);
        check("ask, 1 of 3: offered, not forced", r7.toolsOffered.equals(List.of("disk_usage")) && r7.toolsFirst.isEmpty() && !m7.options.get(0).requireTool);

        // explained, multi-tool: only the explaining tool can be forced, the other stays offered
        MockModel mb = new MockModel("S One moment.\nX {\"tool\":\"battery\"}\n", "S I do not know that.\n");
        Basicly.Result rb = basicly("g-battery", mb).ask("how much battery is left", new Basicly.Settings(), null);
        eq("ask, multi-tool: both offered", List.of("battery", "disk_usage"), rb.toolsOffered);
        eq("ask, multi-tool: battery forced", List.of("battery"), rb.toolsFirst);
        Model.Options ob = mb.options.get(0);
        check("ask, multi-tool: round 1 forced", ob.requireTool);
        check("ask, multi-tool: firstTools = battery only, tools = both",
                ob.firstTools.size() == 1 && ob.firstTools.get(0).name.equals("battery") && ob.tools.size() == 2);
        Gbnf gb = new Gbnf(ToolGrammar.forOptions(base, ob));
        check("ask, multi-tool: the forced grammar allows the battery call", gb.matches("root", "S One moment.\nX {\"tool\":\"battery\"}"));
        check("ask, multi-tool: the forced grammar rejects the merely offered disk_usage call", !gb.matches("root", "S One moment.\nX {\"tool\":\"disk_usage\",\"path\":\"~\"}"));
        check("ask, multi-tool: the forced grammar rejects a reply without a call", !gb.matches("root", "S I do not know that."));
        check("ask, multi-tool: round 2 not forced, no X", rb.rounds == 2 && !mb.options.get(1).requireTool && mb.options.get(1).afterTool);
        // the report records both lists
        RunReport rep = new RunReport();
        rep.question = rb.question; rep.result = rb;
        String j = rep.toJson();
        check("report: tools_offered and tools_first", j.contains("\"tools_offered\": [\"battery\", \"disk_usage\"],") && j.contains("\"tools_first\": [\"battery\"],"));
        RunReport rep2 = new RunReport(); rep2.question = rd.question; rep2.result = rd;
        check("report: tools_first empty for a partial match", rep2.toJson().contains("\"tools_first\": [],"));

        // free text through ask
        MockModel mn = new MockModel("S One moment.\nX {\"tool\":\"note_add\",\"text\":\"x\"}\n", "S Saved.\n");
        Basicly.Result rn = basicly("g-note", mn).ask("remember that the spare key is under the blue flowerpot", new Basicly.Settings(), null);
        check("ask, free text named first: forced note_add", rn.toolsFirst.equals(List.of("note_add")) && mn.options.get(0).requireTool);
        MockModel mg = new MockModel("S I do not know that.\n");
        Basicly.Result rg = basicly("g-noteapp", mg).ask("what is a good note taking app", new Basicly.Settings(), null);
        check("ask, free text not first: offered, not forced", rg.toolsOffered.equals(List.of("note_add")) && rg.toolsFirst.isEmpty() && !mg.options.get(0).requireTool);

        // a passage found: forced only when the explaining tool matches more terms than the best passage
        MockModel mp = new MockModel("S One moment.\nX {\"tool\":\"now\"}\n", "S x\n");
        Basicly.Result rp = basicly("g-passage", mp).ask("what is the date today", new Basicly.Settings(), null);
        check("ask, passage 1 < tool 2: forced, passage still given", rp.passages.equals(List.of("library-rules")) && rp.toolsFirst.equals(List.of("now")) && mp.options.get(0).requireTool
                && mp.calls.get(0).get(mp.calls.get(0).size() - 1).content.contains("[passage library-rules]"));
        check("ask, passage 1 < tool 2: the forced grammar names now", new Gbnf(ToolGrammar.forOptions(base, mp.options.get(0))).matches("root", "S One moment.\nX {\"tool\":\"now\"}"));
        MockModel mm = new MockModel("S x\n");
        Basicly.Result rm = basicly("g-month", mm).ask("what month is it", new Basicly.Settings(), null);
        check("ask, tie passage 1 = tool 1: offered, not forced", rm.passages.equals(List.of("plants")) && rm.toolsOffered.equals(List.of("now")) && rm.toolsFirst.isEmpty() && !mm.options.get(0).requireTool);
        MockModel mr = new MockModel("S x\n");
        Basicly.Result rr = basicly("g-remember-backups", mr).ask("remember when backups run nightly", new Basicly.Settings(), null);
        check("ask, passage 3 > free-text tool 1 (which explains it): not forced", rr.toolsOffered.contains("note_add") && rr.toolsFirst.isEmpty() && !mr.options.get(0).requireTool);
        Basicly.Settings sm = new Basicly.Settings(); sm.minScore = 2;
        MockModel mm2 = new MockModel("S x\n");
        Basicly.Result rm2 = basicly("g-month-min2", mm2).ask("what month is it", sm, null);
        check("ask, a passage below the min score does not count: forced", rm2.passages.isEmpty() && rm2.toolsFirst.equals(List.of("now")) && mm2.options.get(0).requireTool);
        // no_tool_first still turns it off for an explained question
        Basicly.Settings so = new Basicly.Settings(); so.toolFirst = false;
        MockModel mo = new MockModel("S x\n");
        basicly("g-off", mo).ask("what time is it", so, null);
        check("ask, no_tool_first: explained but not forced", !mo.options.get(0).requireTool);
        // the decline path is unchanged: a stop-word-only question never reaches the model
        Basicly.Result rs = basicly("g-stop", new MockModel.Never()).ask("what is the", new Basicly.Settings(), null);
        check("ask, stop words only: declined by search", rs.declined && rs.toolsOffered.isEmpty() && rs.toolsFirst.isEmpty());
    }
}
