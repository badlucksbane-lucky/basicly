package com.basicly;

import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Tests for the prompt-tuning round (plain JVM, run by tests/run.sh on a step node):
 *  - grammar/lines.gbnf (via the Gbnf interpreter): a reply may end after a line's text; X lines are a JSON
 *    object whose first key is "tool"; every grammar-valid call is accepted by Tools.call (and written to
 *    <work>/grammar-calls.txt so tests/run.sh can feed the same calls to bin/tool);
 *  - the conversation history: Conversation.ask (the path Engine runs) feeding Basicly.ask, the turn cap,
 *    the token budget and the context fit (oldest dropped first, never grown back within a question), reset,
 *    search on the current question only, what an exchange keeps, last-run.json's history fields;
 *  - the new settings (max tokens 512, n_ctx default/min/trained clamp, new_conversation) and tool lines.
 *   TuningTest <basicly-root> <work-dir>
 */
public final class TuningTest {
    private static int passed, failed;
    private static final List<Boolean> flags = new ArrayList<>();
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
        grammar();
        toolGrammar();
        settings();
        conversationUnits();
        history();
        System.out.println("TuningTest: " + passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    // ---- grammar/lines.gbnf ----
    private static void grammar() throws Exception {
        Gbnf g = new Gbnf(Text.read(new File(root, "grammar/lines.gbnf")));
        String[] good = {
            "S hi", "S hi\n", "S hi\nT x", "S hi\nT x\n", "S a\nS b\nT sources: x\nG digraph { a -> b }",
            "S a\nX {\"tool\":\"now\"}", "S a\nX {\"tool\":\"now\"}\n",
            "S a\nX {\"tool\":\"note_add\",\"text\":\"The gate code is 4417.\"}",
            "S a\nX { \"tool\" : \"disk_usage\" , \"path\" : \"~\" }",
            "S a\nX {\"tool\":\"x\",\"n\":-1.5e3,\"b\":true,\"c\":false,\"z\":0}",
            "S a\nX {\"tool\":\"x\",\"t\":\"1\",\"to\":\"2\",\"too\":\"3\",\"tools\":\"4\",\"toolx\":\"5\",\"tol\":\"6\",\"_k\":\"7\",\"text\":\"8\"}",
            "S a\nX {\"tool\":\"x\",\"text\":\"say \\\"hi\\\" \\\\ \\/ \\n\\t\"}",
            "S a\nX {\"tool\":\"x\",\"text\":\"\"}",
            "S a\nX {\"tool\":\"x\"}\nS more after a call",
        };
        for (String s : good) check("grammar accepts " + RunReport.quote(s), g.matches("root", s));
        String[] bad = {
            "", "T x", "S ", "S", "S hi\n\n", "S hi\nT", "S hi\nT ", "S hi\nQ x", "S h\u00e9llo", "S hi\tthere",
            "\nS hi", "S a\nX {\"note_add\", \"text\": \"a\"}", "S a\nX {}", "S a\nX {\"text\":\"a\",\"tool\":\"now\"}",
            "S a\nX {\"tool\":\"Now\"}", "S a\nX {\"tool\":\"\"}", "S a\nX {\"tool\":\"../bin/ask\"}", "S a\nX {\"tool\":\"1now\"}",
            "S a\nX {\"tool\":\"now\",\"tool\":\"x\"}", "S a\nX {\"tool\":\"now\",\"n\":[1]}", "S a\nX {\"tool\":\"now\",\"o\":{\"a\":1}}",
            "S a\nX {\"tool\":\"now\",\"n\":null}", "S a\nX {\"tool\":\"now\"} trailing", "S a\nX {\"tool\":\"now\",}",
            "S a\nX {\"tool\":\"now\",\"text\":\"\\u0041\"}", "S a\nX {\"tool\":\"now\",\"n\":01}", "S a\nX {\"tool\":\"now\",\"Text\":\"a\"}",
            "S a\nX {\"tool\":\"now\",\"text\":\"a\nb\"}", "S a\nX {\"tool\":now}", "S a\nX {'tool':'now'}", "S a\nX  {\"tool\":\"now\"}",
            "S a\nX {\"tool\":\"now\"  }", "S a\nX {\"tool\":\"now\",\"text\":\"bad \\q escape\"}",
        };
        for (String s : bad) check("grammar rejects " + RunReport.quote(s), !g.matches("root", s));

        // every grammar-valid call is accepted by Tools.call (never "bad tool call"); also written for bin/tool
        Random rnd = new Random(42);
        Tools tools = Tools.standard(new File(work, "calls-lib"), CLOCK, null, G);
        new File(work, "calls-lib").mkdirs();
        int n = 300, inGrammar = 0, accepted = 0;
        try (PrintWriter w = new PrintWriter(new File(work, "grammar-calls.txt"), StandardCharsets.UTF_8)) {
            for (int i = 0; i < n; i++) {
                String call = randomCall(rnd);
                if (g.matches("root", "S a\nX " + call)) inGrammar++;
                else System.out.println("  generated call not in the grammar: " + call);
                String out = tools.call(call, Tools.REFUSE);
                if (!out.startsWith("error: bad tool call")) accepted++;
                else System.out.println("  Tools.call rejected a grammar-valid call: " + call);
                w.println(call);
            }
        }
        eq("random grammar-valid calls: all match the grammar", n, inGrammar);
        eq("random grammar-valid calls: Tools.call accepts all (no 'bad tool call')", n, accepted);
        eq("Tools.call: the M2 malformed call is still rejected", "error: bad tool call\n",
                tools.call("{\"note_add\", \"text\": \"a\"}", Tools.REFUSE));
        eq("Tools.call: escaped text reaches note_add", "saved as note-20261104-090503\n",
                tools.call("{\"tool\":\"note_add\",\"text\":\"a \\\"b\\\" \\\\ c\"}", Tools.ALLOW));
        eq("note_add saved the unescaped text", "source: user\ndate: 2026-11-04\n\na \"b\" \\ c\n",
                Text.read(new File(work, "calls-lib/note-20261104-090503.txt")));
    }

    private static final String[] NAMES = {"now", "note_add", "xyz", "a", "zz_9", "now2"};
    private static final String[] KEYS = {"text", "path", "t", "to", "too", "tools", "toolbox", "_x", "n1", "a_b"};
    private static String sp(Random r) { return r.nextBoolean() ? " " : ""; }
    private static String randomCall(Random r) {
        StringBuilder b = new StringBuilder("{").append(sp(r)).append("\"tool\"").append(sp(r)).append(':').append(sp(r))
                .append('"').append(NAMES[r.nextInt(NAMES.length)]).append('"').append(sp(r));
        int k = r.nextInt(4);
        for (int i = 0; i < k; i++) {
            b.append(',').append(sp(r)).append('"').append(KEYS[r.nextInt(KEYS.length)]).append('"').append(sp(r))
             .append(':').append(sp(r)).append(randomValue(r)).append(sp(r));
        }
        return b.append('}').toString();
    }
    private static String randomValue(Random r) {
        switch (r.nextInt(5)) {
            case 0: return "true";
            case 1: return "false";
            case 2: {
                String[] nums = {"0", "-0", "7", "-12", "3.25", "1e9", "-2.5E-3", "10E+2"};
                return nums[r.nextInt(nums.length)];
            }
            default: {
                StringBuilder s = new StringBuilder("\"");
                int len = r.nextInt(12);
                for (int i = 0; i < len; i++) {
                    int c = r.nextInt(8);
                    if (c == 0) { String[] e = {"\\\"", "\\\\", "\\/", "\\b", "\\f", "\\n", "\\r", "\\t"}; s.append(e[r.nextInt(e.length)]); }
                    else { char ch; do { ch = (char) (0x20 + r.nextInt(0x5f)); } while (ch == '"' || ch == '\\'); s.append(ch); }
                }
                return s.append('"').toString();
            }
        }
    }

    // ---- the per-question grammar (ToolGrammar) ----
    private static void toolGrammar() throws Exception {
        String base = Text.read(new File(root, "grammar/lines.gbnf"));
        Tools tools = Tools.standard(new File(work, "tg-lib"), CLOCK, null, G);
        eq("argKeys: now has none", List.of(), ToolGrammar.argKeys(tools.get("now").desc));
        eq("argKeys: note_add", List.of("text"), ToolGrammar.argKeys(tools.get("note_add").desc));
        eq("argKeys: disk_usage", List.of("path"), ToolGrammar.argKeys(tools.get("disk_usage").desc));
        eq("argKeys: not a desc", List.of(), ToolGrammar.argKeys("weird thing"));
        Gbnf now = new Gbnf(ToolGrammar.forTools(base, List.of(tools.get("now"))));
        check("tg now: accepts the call", now.matches("root", "S a\nX {\"tool\":\"now\"}"));
        check("tg now: accepts spaces", now.matches("root", "S a\nX { \"tool\" : \"now\" }\nS b"));
        check("tg now: rejects a tool not offered", !now.matches("root", "S a\nX {\"tool\":\"note_add\",\"text\":\"x\"}"));
        check("tg now: rejects extra args", !now.matches("root", "S a\nX {\"tool\":\"now\",\"x\":\"1\"}"));
        check("tg now: rejects an invented tool", !now.matches("root", "S a\nX {\"tool\":\"backup\"}"));
        Gbnf na = new Gbnf(ToolGrammar.forTools(base, List.of(tools.get("note_add"))));
        check("tg note_add: accepts text", na.matches("root", "S a\nX {\"tool\":\"note_add\",\"text\":\"The spare key is under the pot.\"}"));
        check("tg note_add: accepts empty text and spaces", na.matches("root", "S a\nX { \"tool\" : \"note_add\" , \"text\" : \"\" }"));
        check("tg note_add: text is required", !na.matches("root", "S a\nX {\"tool\":\"note_add\"}"));
        check("tg note_add: no other key", !na.matches("root", "S a\nX {\"tool\":\"note_add\",\"note\":\"x\"}"));
        check("tg note_add: no extra key", !na.matches("root", "S a\nX {\"tool\":\"note_add\",\"text\":\"x\",\"b\":\"y\"}"));
        check("tg note_add: text must be a string", !na.matches("root", "S a\nX {\"tool\":\"note_add\",\"text\":5}"));
        Gbnf two = new Gbnf(ToolGrammar.forTools(base, List.of(tools.get("disk_usage"), tools.get("now"))));
        check("tg two: either tool", two.matches("root", "S a\nX {\"tool\":\"now\"}") && two.matches("root", "S a\nX {\"tool\":\"disk_usage\",\"path\":\"~\"}"));
        check("tg two: disk_usage needs path", !two.matches("root", "S a\nX {\"tool\":\"disk_usage\"}"));
        Gbnf none = new Gbnf(ToolGrammar.forTools(base, List.of()));
        check("tg none: no X line at all", !none.matches("root", "S a\nX {\"tool\":\"now\"}"));
        Gbnf full = new Gbnf(base);
        String[] plain = {"S a", "S a\n", "S a\nT sources: bins", "S a\nS b\nT c\nG digraph { a }\n", "S I do not know that.", "S x\nT X is text here"};
        String[] notPlain = {"T a", "S a\n\n", "S a\nQ b", "S \u00e9"};
        for (Gbnf gg : new Gbnf[]{now, na, two, none}) {
            for (String r : plain) check("tg: a no-tool reply is still allowed: " + RunReport.quote(r), gg.matches("root", r) && full.matches("root", r));
            for (String r : notPlain) check("tg: still rejected: " + RunReport.quote(r), !gg.matches("root", r));
        }
        // every call the narrowed grammar allows is accepted by Tools.call (random texts for note_add)
        Random rnd = new Random(7);
        int ok = 0;
        for (int i = 0; i < 100; i++) {
            String text = randomValue(rnd);
            if (!text.startsWith("\"")) text = "\"" + text + "\"";
            String call = "{\"tool\":\"note_add\"," + sp(rnd) + "\"text\":" + sp(rnd) + text + "}";
            if (na.matches("root", "S a\nX " + call) && !tools.call(call, Tools.REFUSE).startsWith("error: bad tool call")) ok++;
            else System.out.println("  narrowed call problem: " + call);
        }
        eq("tg note_add: 100 random narrowed calls match and are accepted", 100, ok);

        // through the real pipeline: Basicly.ask -> Options -> ToolGrammar.forOptions (what Engine calls)
        MockModel mt = new MockModel("S Checking.\nX {\"tool\":\"now\"}\n", "S It is nine.\n");
        basicly("tg-ask", mt).ask("what time is it", new Basicly.Settings(), null);
        Model.Options o = mt.options.get(0);
        check("tg via ask: the offered tool reaches the options", o.toolGrammar && o.tools.size() == 1 && o.tools.get(0).name.equals("now"));
        String gq = ToolGrammar.forOptions(base, o);
        check("tg via ask: the grammar names only now", gq.contains("tool-now ::=") && !gq.contains("tool-note-add"));
        check("tg via ask: the grammar parses and allows the call (tool first: no passage)", o.requireTool && new Gbnf(gq).matches("root", "S One moment.\nX {\"tool\":\"now\"}"));
        MockModel mp = new MockModel("S Backups run at 2 AM.\n");
        basicly("tg-ask2", mp).ask("when do backups run", new Basicly.Settings(), null);
        check("tg via ask: no tool offered -> no X line", !new Gbnf(ToolGrammar.forOptions(base, mp.options.get(0))).matches("root", "S a\nX {\"tool\":\"now\"}"));
        Basicly.Settings st = Headless.settings(false, false, 0, 0); st.toolGrammar = false;
        MockModel ms = new MockModel("S x\n");
        basicly("tg-ask3", ms).ask("when do backups run", st, null);
        eq("tg via ask: static_grammar -> the file unchanged", base, ToolGrammar.forOptions(base, ms.options.get(0)));
        Basicly.Settings sn = Headless.settings(true, false, 0, 0);
        MockModel mn = new MockModel("S x\n");
        basicly("tg-ask4", mn).ask("what time is it", sn, null);
        check("tg via ask: grammar off -> null", ToolGrammar.forOptions(base, mn.options.get(0)) == null);
        // tool first: search found tools but no passage -> round 1 must be S then an X line calling one of them
        Gbnf rq = new Gbnf(ToolGrammar.requireCall(base, List.of(tools.get("now"))));
        check("tool first: S then the X call", rq.matches("root", "S One moment.\nX {\"tool\":\"now\"}"));
        check("tool first: S, X, then more lines allowed", rq.matches("root", "S One moment.\nX {\"tool\":\"now\"}\nS b"));
        check("tool first: the first line is fixed (a free S line could run on forever)", !rq.matches("root", "S a\nX {\"tool\":\"now\"}"));
        check("tool first: an answer without a call is not allowed", !rq.matches("root", "S It is nine."));
        check("tool first: two S lines before the call are not allowed", !rq.matches("root", "S One moment.\nS b\nX {\"tool\":\"now\"}"));
        check("tool first: only offered tools", !rq.matches("root", "S One moment.\nX {\"tool\":\"battery\"}"));
        eq("tool first: nothing offered -> the no-X grammar", ToolGrammar.forTools(base, List.of()), ToolGrammar.requireCall(base, List.of()));
        MockModel mf = new MockModel("S Checking.\nX {\"tool\":\"now\"}\n", "S It is nine.\n");
        Basicly.Result rf = basicly("tf-ask", mf).ask("what time is it", new Basicly.Settings(), null);
        check("tool first via ask: 2 rounds", rf.rounds == 2 && mf.options.size() == 2);
        // Options is one object reused across rounds: check the flag as each round saw it
        MockModel mf2 = new MockModel("S Checking.\nX {\"tool\":\"now\"}\n", "S It is nine.\n") {
            final List<Boolean> seen = new ArrayList<>();
            @Override public Stats generate(List<Msg> m, Options o, Sink sk) { seen.add(o.requireTool); flags.add(o.requireTool); return super.generate(m, o, sk); }
        };
        flags.clear();
        basicly("tf-ask2", mf2).ask("what time is it", new Basicly.Settings(), null);
        eq("tool first via ask: forced in round 1 only", List.of(true, false), flags);
        flags.clear();
        MockModel ma = new MockModel("S Checking.\nX {\"tool\":\"now\"}\n", "S It is nine.\n") {
            @Override public Stats generate(List<Msg> m, Options o, Sink sk) { flags.add(o.afterTool); return super.generate(m, o, sk); }
        };
        basicly("tf-after", ma).ask("what time is it", new Basicly.Settings(), null);
        eq("after a tool result: round 2 is afterTool", List.of(false, true), flags);
        Model.Options ao = new Model.Options(); ao.afterTool = true; ao.tools.add(tools.get("now"));
        check("after a tool result: no X line in the grammar", !new Gbnf(ToolGrammar.forOptions(base, ao)).matches("root", "S a\nX {\"tool\":\"now\"}")
                && new Gbnf(ToolGrammar.forOptions(base, ao)).matches("root", "S It is nine."));
        Basicly.Settings sx = new Basicly.Settings(); sx.toolGrammar = false;
        flags.clear();
        MockModel ma2 = new MockModel("S Checking.\nX {\"tool\":\"now\"}\n", "S It is nine.\n") {
            @Override public Stats generate(List<Msg> m, Options o, Sink sk) { flags.add(o.afterTool); return super.generate(m, o, sk); }
        };
        basicly("tf-after2", ma2).ask("what time is it", sx, null);
        eq("after a tool result: static_grammar -> not set", List.of(false, false), flags);
        flags.clear();
        MockModel mp2 = new MockModel("S x\n") {
            @Override public Stats generate(List<Msg> m, Options o, Sink sk) { flags.add(o.requireTool); return super.generate(m, o, sk); }
        };
        basicly("tf-ask3", mp2).ask("how often does the phone send notes to the server", new Basicly.Settings(), null);
        eq("tool first via ask: a passage found -> not forced (battery is offered too)", List.of(false), flags);
        flags.clear();
        Basicly.Settings so = new Basicly.Settings(); so.toolFirst = false;
        MockModel mo = new MockModel("S x\n") {
            @Override public Stats generate(List<Msg> m, Options o, Sink sk) { flags.add(o.requireTool); return super.generate(m, o, sk); }
        };
        basicly("tf-ask4", mo).ask("what time is it", so, null);
        eq("tool first via ask: no_tool_first -> not forced", List.of(false), flags);
        flags.clear();
        Basicly.Settings sg = new Basicly.Settings(); sg.toolGrammar = false;
        MockModel mg = new MockModel("S x\n") {
            @Override public Stats generate(List<Msg> m, Options o, Sink sk) { flags.add(o.requireTool); return super.generate(m, o, sk); }
        };
        basicly("tf-ask5", mg).ask("what time is it", sg, null);
        eq("tool first via ask: static_grammar -> not forced", List.of(false), flags);
        Model.Options fo = new Model.Options(); fo.requireTool = true; fo.tools.add(tools.get("now"));
        eq("forOptions: requireTool -> requireCall", ToolGrammar.requireCall(base, List.of(tools.get("now"))), ToolGrammar.forOptions(base, fo));
        eq("tg: a base without call/line rules is used unchanged", "root ::= \"S \" [a-z]+\n", ToolGrammar.forTools("root ::= \"S \" [a-z]+\n", List.of(tools.get("now"))));
    }

    // ---- settings, intent extras, tool lines ----
    private static void settings() {
        Basicly.Settings d = new Basicly.Settings();
        eq("default max tokens 512", 512, d.maxTokens);
        eq("default context 8192", 8192, d.contextSize);
        eq("default history: 3 turns", 3, d.historyTurns);
        eq("default history: 1024 tokens", 1024, d.historyTokens);
        eq("Model.Options default max tokens 512", 512, new Model.Options().maxTokens);
        eq("headless default max tokens = 512", 512, Headless.settings(false, false, 0, 0).maxTokens);
        eq("headless n_ctx absent -> 8192", 8192, Headless.settings(false, false, 0, 0, 0).contextSize);
        eq("headless n_ctx 16384", 16384, Headless.settings(false, false, 0, 0, 16384).contextSize);
        eq("headless n_ctx below the minimum -> 1024", 1024, Headless.nCtx(100));
        eq("headless n_ctx negative -> default", 8192, Headless.nCtx(-5));
        eq("n_ctx clamped to the trained context", 32768, Headless.clampToTrained(65536, 32768));
        eq("n_ctx under the trained context unchanged", 16384, Headless.clampToTrained(16384, 32768));
        eq("n_ctx: unknown trained context (0) -> unchanged", 16384, Headless.clampToTrained(16384, 0));
        check("new_conversation: runs on a fresh intent", Headless.shouldRun(true, false, false));
        check("new_conversation: not when absent", !Headless.shouldRun(false, false, false));
        check("new_conversation: not on re-creation from saved state", !Headless.shouldRun(true, true, false));
        check("new_conversation: not when relaunched from Recents", !Headless.shouldRun(true, false, true));
        eq("tool line: no args", "X {\"tool\":\"now\"} - the current date and time", Prompt.toolLine("now {} - the current date and time"));
        eq("tool line: args", "X {\"tool\":\"note_add\",\"text\":\"...\"} - save", Prompt.toolLine("note_add {\"text\":\"...\"} - save"));
        eq("tool line: other shapes unchanged", "Weird {} thing", Prompt.toolLine("Weird {} thing"));
        eq("tool line: no braces unchanged", "now - the time", Prompt.toolLine("now - the time"));
    }

    // ---- Conversation ----
    private static Basicly.Result result(String q, String... modelLines) {
        Basicly.Result r = new Basicly.Result();
        r.question = q;
        r.modelLines.addAll(List.of(modelLines));
        return r;
    }
    private static void conversationUnits() {
        Conversation.Turn t = Conversation.turnOf(result("q", "S a", "X {\"tool\":\"now\"}", "S b", "G digraph {", "G }", "T sources: now", "junk"));
        check("turn: kept", t != null);
        eq("turn: only S and T lines, codes kept, each with a newline", "S a\nS b\nT sources: now\n", t.answer);
        eq("turn: the question", "q", t.question);
        Basicly.Result dec = result("q", "S x"); dec.declined = true;
        check("turn: a declined question adds nothing", Conversation.turnOf(dec) == null);
        Basicly.Result err = result("q", "S x"); err.error = "boom";
        check("turn: a failed run adds nothing", Conversation.turnOf(err) == null);
        check("turn: no S/T line adds nothing", Conversation.turnOf(result("q", "X {\"tool\":\"now\"}", "G a")) == null);
        check("turn: null result adds nothing", Conversation.turnOf(null) == null);
        Conversation c = new Conversation();
        for (int i = 0; i < Conversation.MAX_STORED + 3; i++) c.add(result("q" + i, "S a" + i));
        eq("conversation: at most MAX_STORED kept", Conversation.MAX_STORED, c.size());
        eq("conversation: the oldest are dropped", "q3", c.turns().get(0).question);
        c.reset();
        eq("conversation: reset empties it", 0, c.size());
        List<Model.Msg> m = Conversation.messages(List.of(new Conversation.Turn("one", "S 1\n"), new Conversation.Turn("two", "S 2\n")));
        eq("messages: user/assistant pairs", "[user: Question: one, assistant: S 1\n, user: Question: two, assistant: S 2\n]", m.toString());
    }

    // ---- history through Conversation.ask -> Basicly.ask (the path Engine runs) ----

    /** A MockModel that counts tokens as content length + 10 per message (deterministic) and has a context. */
    static final class CountingModel extends MockModel {
        int ctx;                          // 0: does not say
        int counts;
        boolean failCount;
        CountingModel(int ctx, String... replies) { super(replies); this.ctx = ctx; }
        @Override public int countTokens(List<Msg> messages) {
            counts++;
            if (failCount) throw new IllegalStateException("countTokens failed");
            int n = 0;
            for (Msg x : messages) n += x.content.length() + 10;
            return n;
        }
        @Override public int contextSize() { return ctx; }
    }

    private static File lib(String name) throws IOException {
        File lib = new File(work, name);
        rm(lib);
        lib.mkdirs();
        for (File f : new File(root, "library").listFiles()) Text.writeAtomic(new File(lib, f.getName()), Text.read(f));
        return lib;
    }
    private static void rm(File f) {
        File[] k = f.listFiles();
        if (k != null) for (File c : k) rm(c);
        f.delete();
    }
    private static Basicly basicly(String name, Model m) throws IOException {
        File lib = lib(name + "-lib");
        File log = new File(work, name + "-log"); rm(log);
        return new Basicly(lib, log, Tools.standard(lib, CLOCK, null, G), Text.read(new File(root, "prompts/prefix.txt")), m, null,
                new Graphics.DotFileSink(new File(work, name + "-out"), CLOCK), null, CLOCK);
    }
    private static List<String> roles(List<Model.Msg> m) {
        List<String> r = new ArrayList<>();
        for (Model.Msg x : m) r.add(x.role);
        return r;
    }

    /** A fresh conversation of 5 exchanges (ask() adds to a conversation, so every check gets its own). */
    private static Conversation fiveTurns() {
        Conversation five = new Conversation();
        for (int i = 1; i <= 5; i++) five.add(result("question " + i, "S answer " + i));
        return five;
    }

    private static void history() throws Exception {
        // the follow-up flow, exactly as Engine runs it (Conversation.ask), with the default settings
        CountingModel m = new CountingModel(0, "S The recycling goes out on Tuesday.\nT sources: bins\n",
                "S The garbage is collected on Friday.\nT sources: bins\n", "S Backups run at 2 AM.\nT sources: backups\n");
        Basicly b = basicly("hist", m);
        Conversation conv = new Conversation();
        boolean[] added = new boolean[1];
        Basicly.Settings s = new Basicly.Settings();
        Basicly.Result r1 = conv.ask(b, "when does the recycling go out", s, null, added);
        eq("history: the first question has none", List.of("system", "user"), roles(m.calls.get(0)));
        check("history: no counting without history", m.counts == 0);
        check("history: first exchange added", added[0] && conv.size() == 1);
        eq("history: report fields with none", 0, r1.history.size() + r1.historyAvailable + r1.historyDropped + r1.historyTokens);
        Basicly.Result r2 = conv.ask(b, "and the garbage?", s, null, added);
        List<Model.Msg> c2 = m.calls.get(1);
        eq("history: follow-up gets the earlier exchange as chat turns", List.of("system", "user", "assistant", "user"), roles(c2));
        eq("history: earlier question", "Question: when does the recycling go out", c2.get(1).content);
        eq("history: earlier answer (S/T lines)", "S The recycling goes out on Tuesday.\nT sources: bins\n", c2.get(2).content);
        check("history: the current question last, with its passages", c2.get(3).content.startsWith("Passages:\n[passage bins]") && c2.get(3).content.endsWith("Question: and the garbage?"));
        eq("history: search ran on the current question only", List.of("bins"), r2.passages);
        eq("history: result.history", 1, r2.history.size());
        check("history: result.historyTokens is the count difference", r2.historyTokens == c2.get(1).content.length() + 10 + c2.get(2).content.length() + 10);
        eq("history: context from the settings when the model does not say", 8192, r2.contextSize);
        RunReport rep = new RunReport();
        rep.result = r2; rep.contextRequested = 8192; rep.contextSize = 8192; rep.trainedContext = 32768; rep.historyAdded = true;
        String j = rep.toJson();
        Text.writeAtomic(new File(work, "report-history.json"), j);
        check("report: history in last-run.json", j.contains("\"history\": [\n    {\"question\": \"when does the recycling go out\", \"answer\": \"S The recycling goes out on Tuesday.\\nT sources: bins\\n\"}\n  ],"));
        check("report: history counters", j.contains("\"history_available\": 1,\n  \"history_dropped\": 0,\n  \"history_tokens\": ") && j.contains("\"history_added\": true,"));
        check("report: n_ctx fields", j.contains("\"n_ctx\": 8192,\n  \"n_ctx_train\": 32768,") && j.contains("\"n_ctx\": 8192, \"tool_grammar\": false, \"tool_first\": false, \"diagram_first\": false},"));

        // reset: the next question has no history again
        conv.reset();
        conv.ask(b, "when do backups run", s, null, added);
        eq("reset: the next question has no history", List.of("system", "user"), roles(m.calls.get(2)));

        // search still uses only the current question: a follow-up with no match of its own is declined
        conv.add(result("when do backups run", "S Backups run at 2 AM."));
        Basicly bn = basicly("hist-never", new MockModel.Never());
        Basicly.Result dn = conv.ask(bn, "and why?", s, null, added);
        check("history: a follow-up that matches nothing is declined (search ignores history)", dn.declined && !added[0]);

        // the turn cap: 5 stored, 3 sent (the newest)
        CountingModel m5 = new CountingModel(0, "S ok\n");
        Basicly.Result r5 = fiveTurns().ask(basicly("cap", m5), "when do backups run", s, null, null);
        List<Model.Msg> c5 = m5.calls.get(0);
        eq("cap: 3 turns sent", 8, c5.size());
        eq("cap: the newest three, oldest first", "Question: question 3", c5.get(1).content);
        eq("cap: last history turn is the newest", "Question: question 5", c5.get(5).content);
        check("cap: available 5, dropped 2", r5.historyAvailable == 5 && r5.historyDropped == 2 && r5.history.size() == 3);
        Basicly.Settings s0 = new Basicly.Settings(); s0.historyTurns = 0;
        CountingModel m0 = new CountingModel(0, "S ok\n"); m0.failCount = true;
        Basicly.Result r0 = fiveTurns().ask(basicly("cap0", m0), "when do backups run", s0, null, null);
        check("historyTurns 0: no history, no counting", m0.counts == 0 && r0.error == null && m0.calls.get(0).size() == 2 && r0.historyDropped == 5);

        // the token budget: each turn costs len("Question: question N")+10 + len("S answer N\n")+10 = 20+10+11+10 = 51
        Basicly.Settings sb = new Basicly.Settings(); sb.historyTokens = 110;      // two turns (102) fit, three (153) do not
        CountingModel mb = new CountingModel(0, "S ok\n");
        Basicly.Result rb = fiveTurns().ask(basicly("budget", mb), "when do backups run", sb, null, null);
        eq("budget: two turns kept", 6, mb.calls.get(0).size());
        eq("budget: the oldest is dropped first", "Question: question 4", mb.calls.get(0).get(1).content);
        check("budget: tokens 102, dropped 3", rb.historyTokens == 102 && rb.historyDropped == 3);
        sb.historyTokens = 10;
        CountingModel mz = new CountingModel(0, "S ok\n");
        Basicly.Result rz = fiveTurns().ask(basicly("budget0", mz), "when do backups run", sb, null, null);
        check("budget: nothing fits -> no history, the question still runs", mz.calls.get(0).size() == 2 && rz.history.isEmpty() && rz.historyTokens == 0);

        // the context fit: prompt + max tokens must fit; the model's own (smaller) context wins over the setting
        CountingModel probe = new CountingModel(0, "S ok\n");
        fiveTurns().ask(basicly("probe", probe), "when do backups run", new Basicly.Settings(), null, null);
        int full = probe.countTokens(probe.calls.get(0));                      // system + 3 turns + question
        int ctx = full - 51 + Basicly.CTX_HEADROOM + 512;                      // room for exactly 2 turns + 512
        CountingModel mc = new CountingModel(ctx, "S ok\n");
        Basicly.Result rc = fiveTurns().ask(basicly("ctx", mc), "when do backups run", new Basicly.Settings(), null, null);
        eq("context: one turn dropped to fit prompt + max tokens", 6, mc.calls.get(0).size());
        eq("context: the model's context is used", ctx, rc.contextSize);
        check("context: what is sent fits", mc.countTokens(mc.calls.get(0)) + 512 + Basicly.CTX_HEADROOM <= ctx);
        Basicly.Settings sc = new Basicly.Settings(); sc.contextSize = ctx;
        CountingModel mbig = new CountingModel(1 << 20, "S ok\n");
        Basicly.Result rbig = fiveTurns().ask(basicly("ctx-setting", mbig), "when do backups run", sc, null, null);
        check("context: the setting wins when it is smaller", rbig.contextSize == ctx && mbig.calls.get(0).size() == 6);
        Basicly.Settings sm = new Basicly.Settings(); sm.maxTokens = ctx;            // max tokens alone fill the context
        CountingModel mm = new CountingModel(ctx, "S ok\n");
        Basicly.Result rm = fiveTurns().ask(basicly("ctx-none", mm), "when do backups run", sm, null, null);
        check("context: when nothing fits, history is empty and the model is still asked", mm.calls.size() == 1 && mm.calls.get(0).size() == 2 && rm.history.isEmpty());

        // a tool round: the conversation grows, history is re-fitted per round and never grows back
        Conversation one = new Conversation();
        one.add(result("an earlier question", "S an earlier answer"));
        CountingModel mt = new CountingModel(0, "S Checking.\nX {\"tool\":\"now\"}\n", "S It is nine.\nT sources: now\n");
        Basicly.Settings st = new Basicly.Settings(); st.historyTokens = 1000;
        // round 2 adds the assistant line and the R line; a context that fits round 1 with history but not round 2
        Basicly bt = basicly("tool", mt);
        Basicly.Result rt0 = new Conversation().ask(bt, "what time is it", st, null, null);   // measure: no history
        int r1Tokens = mt.countTokens(mt.calls.get(0)), r2Tokens = mt.countTokens(mt.calls.get(1));
        int turnTokens = "Question: an earlier question".length() + 10 + "S an earlier answer\n".length() + 10;
        int ctxT = r1Tokens + turnTokens + 512 + Basicly.CTX_HEADROOM;          // round 1 fits with history exactly
        check("tool round setup: round 2 is longer than one turn of history", r2Tokens - r1Tokens > 0 && rt0.rounds == 2);
        CountingModel mt2 = new CountingModel(ctxT, "S Checking.\nX {\"tool\":\"now\"}\n", "S It is nine.\nT sources: now\n");
        Basicly.Result rt = one.ask(basicly("tool2", mt2), "what time is it", st, null, null);
        eq("tool round: round 1 had the history", List.of("system", "user", "assistant", "user"), roles(mt2.calls.get(0)));
        eq("tool round: round 2 dropped it to fit", List.of("system", "user", "assistant", "user"), roles(mt2.calls.get(1)));
        check("tool round: round 2 is the question's own rounds", mt2.calls.get(1).get(1).content.startsWith("Passages:") && mt2.calls.get(1).get(3).content.startsWith("R "));
        check("tool round: result.history is the last round's (none)", rt.history.isEmpty() && rt.historyDropped == 1);
        check("tool round: X/R chatter is not kept in the exchange", one.turns().get(1).answer.equals("S Checking.\nS It is nine.\nT sources: now\n"));
        // countTokens failing (e.g. the native count) is a model failure, reported like one
        CountingModel mf = new CountingModel(0, "S ok\n"); mf.failCount = true;
        Basicly.Result rf = one.ask(basicly("countfail", mf), "when do backups run", s, null, added);
        check("count failure: error set, model not asked, not added to history", "countTokens failed".equals(rf.error) && mf.calls.isEmpty() && !added[0]);
    }
}
