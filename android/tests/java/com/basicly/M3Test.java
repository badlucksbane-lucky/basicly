package com.basicly;

import java.io.File;
import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * M3's pure-Java parts (plain JVM, run by tests/run.sh on a step node): the battery / disk_usage tools with a
 * fake device (through Tools.call and through Basicly.ask), the disk path allow-list, the device-state rule
 * (Search.ownState / Search.tools / Search.first, and through Basicly.ask), cancel (Model.stream, Basicly.ask,
 * Conversation, the next question after a cancel), the confirm dialog's waiting logic (Confirmation, alone and
 * through Basicly.ask with note_add), the voice messages and test hook (VoiceText), and the new last-run.json
 * fields.
 *   M3Test <basicly-root> <work-dir>
 */
public final class M3Test {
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
        deviceTools();
        ownState();
        cancel();
        confirmation();
        voice();
        report();
        System.out.println("M3Test: " + passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    /** A fake phone. */
    static final class FakeDevice implements Tools.Device {
        Tools.BatteryState battery = new Tools.BatteryState(72, "NOT_CHARGING", 29.3, "USB");
        Tools.DiskStat disk = new Tools.DiskStat(115621972L * 1024, (115621972L - 55945096L) * 1024, 59545804L * 1024);
        Exception batteryError, diskError;
        final List<String> statted = new ArrayList<>();
        @Override public Tools.BatteryState battery() throws Exception { if (batteryError != null) throw batteryError; return battery; }
        @Override public Tools.DiskStat stat(String path) throws Exception { statted.add(path); if (diskError != null) throw diskError; return disk; }
        @Override public String sharedStorage() { return "/storage/emulated/0"; }
        @Override public List<String> appDirs() { return List.of("/storage/emulated/0/Android/data/com.basicly/files", "/data/user/0/com.basicly/files"); }
    }

    // ---- battery and disk_usage ----
    private static void deviceTools() throws Exception {
        FakeDevice dev = new FakeDevice();
        Tools t = Tools.standard(new File(work, "dev-lib"), CLOCK, dev, G);
        // the registry with a device is still the shell tools' headers (CoreTest checks the no-device one)
        Tools plain = Tools.standard(new File(work, "dev-lib"), CLOCK, null, G);
        for (Tools.Tool x : plain.all()) {
            Tools.Tool y = t.get(x.name);
            check("device registry has " + x.name + " with the same desc/words/mode", y != null && y.desc.equals(x.desc) && y.words.equals(x.words) && y.mode.equals(x.mode));
        }
        eq("device registry: same tools", plain.all().size(), t.all().size());

        // battery through Tools.call (bin/tool's entrypoint)
        eq("battery: JSON, keys of the shell + plugged, Celsius with one decimal",
                "{\"percentage\":72,\"status\":\"NOT_CHARGING\",\"temperature\":29.3,\"plugged\":\"USB\"}\n", t.call("{\"tool\":\"battery\"}", null));
        dev.battery = new Tools.BatteryState(100, "FULL", 31.0, "AC");
        eq("battery: whole-degree temperature still has one decimal", "{\"percentage\":100,\"status\":\"FULL\",\"temperature\":31.0,\"plugged\":\"AC\"}\n", t.call("{\"tool\":\"battery\"}", null));
        dev.battery = new Tools.BatteryState(5, "DISCHARGING", -2.5, "NONE");
        eq("battery: negative temperature", "{\"percentage\":5,\"status\":\"DISCHARGING\",\"temperature\":-2.5,\"plugged\":\"NONE\"}\n", t.call("{\"tool\":\"battery\"}", null));
        dev.batteryError = new Exception("no battery information");
        eq("battery: a device failure is an error line, not an exception", "error: no battery information\n", t.call("{\"tool\":\"battery\"}", null));
        dev.batteryError = new RuntimeException();
        eq("battery: an exception without a message", "error: RuntimeException\n", t.call("{\"tool\":\"battery\"}", null));
        dev.batteryError = null;
        dev.battery = new Tools.BatteryState(72, "NOT_CHARGING", 29.3, "USB");
        // BatteryManager codes
        eq("status 1 UNKNOWN", "UNKNOWN", Tools.batteryStatus(1));
        eq("status 2 CHARGING", "CHARGING", Tools.batteryStatus(2));
        eq("status 3 DISCHARGING", "DISCHARGING", Tools.batteryStatus(3));
        eq("status 4 NOT_CHARGING", "NOT_CHARGING", Tools.batteryStatus(4));
        eq("status 5 FULL", "FULL", Tools.batteryStatus(5));
        eq("status 99 -> UNKNOWN", "UNKNOWN", Tools.batteryStatus(99));
        eq("plugged 0 NONE", "NONE", Tools.batteryPlugged(0));
        eq("plugged 1 AC", "AC", Tools.batteryPlugged(1));
        eq("plugged 2 USB", "USB", Tools.batteryPlugged(2));
        eq("plugged 4 WIRELESS", "WIRELESS", Tools.batteryPlugged(4));
        eq("plugged 8 dock -> AC", "AC", Tools.batteryPlugged(8));
        eq("plugged 3 (AC|USB) -> AC first", "AC", Tools.batteryPlugged(3));
        eq("percent 72/100", 72, Tools.batteryPercent(72, 100));
        eq("percent 1/3 -> 33", 33, Tools.batteryPercent(1, 3));
        eq("percent 2/3 -> 67", 67, Tools.batteryPercent(2, 3));
        eq("percent: unknown level -> -1", -1, Tools.batteryPercent(-1, 100));
        eq("percent: zero scale -> -1", -1, Tools.batteryPercent(50, 0));

        // disk_usage: the Pixel's numbers (adb shell df /storage/emulated/0: 115621972 55945096 59545804 49%)
        eq("disk: ~ -> shared storage, df -h-like line",
                "/storage/emulated/0: size 110G, used 53G, avail 57G, use 49%\n", t.call("{\"tool\":\"disk_usage\",\"path\":\"~\"}", null));
        eq("disk: no path -> shared storage", "/storage/emulated/0: size 110G, used 53G, avail 57G, use 49%\n", t.call("{\"tool\":\"disk_usage\"}", null));
        eq("disk: empty path -> shared storage", "/storage/emulated/0: size 110G, used 53G, avail 57G, use 49%\n", t.call("{\"tool\":\"disk_usage\",\"path\":\"\"}", null));
        dev.statted.clear();
        String outside = t.call("{\"tool\":\"disk_usage\",\"path\":\"/\"}", null);
        check("disk: / is outside the allow-list -> error, not an exception", outside.startsWith("error: path not allowed: / (allowed: ~ = /storage/emulated/0, "));
        check("disk: a refused path is never statted", dev.statted.isEmpty());
        check("disk: /data refused", t.call("{\"tool\":\"disk_usage\",\"path\":\"/data\"}", null).startsWith("error: path not allowed: /data "));
        check("disk: a number path refused", t.call("{\"tool\":\"disk_usage\",\"path\":5}", null).startsWith("error: path not allowed: 5 "));
        dev.diskError = new IllegalArgumentException("Invalid path: /storage/emulated/0/nope");
        eq("disk: StatFs failure -> error line", "error: Invalid path: /storage/emulated/0/nope\n", t.call("{\"tool\":\"disk_usage\",\"path\":\"~/nope\"}", null));
        dev.diskError = null;
        eq("disk line: rounding as toybox df -h; use% rounded up", "/x: size 9.5G, used 1.0K, avail 1023, use 51%",
                Tools.diskLine("/x", new Tools.DiskStat((long) (9.5 * (1L << 30)), (long) (9.5 * (1L << 30)) - 1024, 1023)));
        eq("disk line: empty filesystem -> 0%", "/x: size 0, used 0, avail 0, use 0%", Tools.diskLine("/x", new Tools.DiskStat(0, 0, 0)));
        eq("disk line: full", "/x: size 1.0M, used 1.0M, avail 0, use 100%", Tools.diskLine("/x", new Tools.DiskStat(1 << 20, 0, 0)));
        // sizes
        eq("human 0", "0", Tools.human(0));
        eq("human 1023", "1023", Tools.human(1023));
        eq("human 1024", "1.0K", Tools.human(1024));
        eq("human 9.94K -> 9.9K", "9.9K", Tools.human(10178));
        eq("human 9.96K -> 10K", "10K", Tools.human(10199));
        eq("human 1023.6K carries to 1.0M", "1.0M", Tools.human(1048166));
        eq("human 110.27G (the Pixel's size) -> 110G", "110G", Tools.human(115621972L * 1024));
        eq("human 56.79G -> 57G", "57G", Tools.human(59545804L * 1024));
        eq("human 2T", "2.0T", Tools.human(2L << 40));
        // the allow-list
        List<String> app = dev.appDirs();
        String sh = "/storage/emulated/0";
        eq("path: null -> shared", sh, Tools.allowedPath(null, sh, app));
        eq("path: blank -> shared", sh, Tools.allowedPath("  ", sh, app));
        eq("path: ~ -> shared", sh, Tools.allowedPath("~", sh, app));
        eq("path: ~/Download", sh + "/Download", Tools.allowedPath("~/Download", sh, app));
        eq("path: /sdcard -> shared", sh, Tools.allowedPath("/sdcard", sh, app));
        eq("path: /sdcard/DCIM", sh + "/DCIM", Tools.allowedPath("/sdcard/DCIM", sh, app));
        eq("path: shared itself", sh, Tools.allowedPath(sh, sh, app));
        eq("path: shared, trailing slash", sh, Tools.allowedPath(sh + "/", sh, app));
        eq("path: the app's internal files dir", "/data/user/0/com.basicly/files", Tools.allowedPath("/data/user/0/com.basicly/files", sh, app));
        eq("path: below an app dir", "/data/user/0/com.basicly/files/x", Tools.allowedPath("/data/user/0/com.basicly/files/x", sh, app));
        eq("path: / refused", null, Tools.allowedPath("/", sh, app));
        eq("path: /data refused", null, Tools.allowedPath("/data/user/0", sh, app));
        eq("path: another app refused", null, Tools.allowedPath("/data/user/0/com.other/files", sh, app));
        eq("path: a name that only starts like shared storage", null, Tools.allowedPath("/storage/emulated/0evil", sh, app));
        eq("path: .. escapes refused", null, Tools.allowedPath("~/../../../data", sh, app));
        eq("path: . segment refused", null, Tools.allowedPath(sh + "/./x", sh, app));
        eq("path: // refused", null, Tools.allowedPath(sh + "//x", sh, app));
        eq("path: relative refused", null, Tools.allowedPath("Download", sh, app));
        eq("path: ~user refused", null, Tools.allowedPath("~root", sh, app));
        eq("path: a number refused", null, Tools.allowedPath(5L, sh, app));
        eq("path: a boolean refused", null, Tools.allowedPath(Boolean.TRUE, sh, app));
        eq("path: no app dirs given", sh, Tools.allowedPath("~", sh, null));

        // through the real entrypoint: Basicly.ask feeds the device's real value back as the R line
        MockModel m = new MockModel("S One moment.\nX {\"tool\":\"battery\"}\n", "S The battery is at 72 percent.\n");
        Basicly b = basicly("dev-ask", m, Tools.standard(new File(work, "dev-ask-lib"), CLOCK, dev, G), null);
        Basicly.Result r = b.ask("how much battery is left", new Basicly.Settings(), null);
        eq("ask: battery's real result fed back", "R {\"percentage\":72,\"status\":\"NOT_CHARGING\",\"temperature\":29.3,\"plugged\":\"USB\"} ",
                m.calls.get(1).get(m.calls.get(1).size() - 1).content);
        eq("ask: tool call recorded with the real result", "{\"percentage\":72,\"status\":\"NOT_CHARGING\",\"temperature\":29.3,\"plugged\":\"USB\"} ", r.toolCalls.get(0).result);
        MockModel md = new MockModel("S One moment.\nX {\"tool\":\"disk_usage\",\"path\":\"~\"}\n", "S It is 49 percent full.\n");
        Basicly.Result rd = basicly("dev-ask-disk", md, Tools.standard(new File(work, "dev-ask-lib"), CLOCK, dev, G), null)
                .ask("how full is my storage", new Basicly.Settings(), null);
        eq("ask: disk_usage's real line fed back", "R /storage/emulated/0: size 110G, used 53G, avail 57G, use 49% ", md.calls.get(1).get(md.calls.get(1).size() - 1).content);
        check("ask: disk_usage answered in round 2", rd.rounds == 2 && rd.lines.get(rd.lines.size() - 1).text.equals("It is 49 percent full."));
        // iteration 2: after a tool result the reply is exactly one S line, then the end (prompt rule 3 as grammar).
        // Checked on the grammar round 2 of the real ask actually got (Basicly.ask -> Options -> ToolGrammar.forOptions).
        String base = Text.read(new File(root, "grammar/lines.gbnf"));
        check("after tool: round 2 is afterTool, round 1 is not", !md.options.get(0).afterTool && md.options.get(1).afterTool);
        Gbnf ga = new Gbnf(ToolGrammar.forOptions(base, md.options.get(1)));
        check("after tool: one S line", ga.matches("root", "S It is 49 percent full."));
        check("after tool: one S line + newline", ga.matches("root", "S It is 49 percent full.\n"));
        check("after tool: the trailing 'I do not know' S line is impossible", !ga.matches("root", "S My storage is 57G free out of 110G total.\nS I do not know that."));
        check("after tool: no second S line at all", !ga.matches("root", "S It is 49 percent full.\nS It has 57G free."));
        check("after tool: no T line (it filled with made-up URLs once S was barred)", !ga.matches("root", "S It is 57G free.\nT https://api.example.com/battery, 12345"));
        check("after tool: no T sources line either", !ga.matches("root", "S It is nine.\nT sources: now"));
        check("after tool: no G line (runaway diagrams once S and T were barred)", !ga.matches("root", "S It is a Sunday.\nG digraph G {"));
        check("after tool: nothing after the newline", !ga.matches("root", "S a\n\n"));
        check("after tool: no X line", !ga.matches("root", "S a\nX {\"tool\":\"now\"}"));
        check("after tool: still starts with S", !ga.matches("root", "T 49%"));
        check("after tool: the first round's grammar still allows two S lines", new Gbnf(ToolGrammar.forOptions(base, md.options.get(0)))
                .matches("root", "S One moment.\nX {\"tool\":\"disk_usage\",\"path\":\"~\"}\nS more"));
        eq("after tool: forOptions(afterTool) = afterTool(base)", ToolGrammar.afterTool(base), ToolGrammar.forOptions(base, md.options.get(1)));
        eq("after tool: a base without a one-line root rule -> the no-X grammar",
                ToolGrammar.forTools("line ::= \"S \" [a-z]+\ncall ::= \"{}\"\n", List.of()),
                ToolGrammar.afterTool("line ::= \"S \" [a-z]+\ncall ::= \"{}\"\n"));
        eq("after tool: a base without call/line rules -> unchanged", "root ::= \"S \" [a-z]+\n", ToolGrammar.afterTool("root ::= \"S \" [a-z]+\n"));
        Basicly.Settings sg = new Basicly.Settings(); sg.toolGrammar = false;
        MockModel ms = new MockModel("S One moment.\nX {\"tool\":\"disk_usage\",\"path\":\"~\"}\n", "S It is 49 percent full.\nS More.\n");
        basicly("dev-ask-static", ms, Tools.standard(new File(work, "dev-ask-lib"), CLOCK, dev, G), null).ask("how full is my storage", sg, null);
        eq("after tool: static_grammar -> round 2 gets the file unchanged", base, ToolGrammar.forOptions(base, ms.options.get(1)));
    }

    // ---- the device-state rule ----
    private static void ownState() throws Exception {
        check("own: my phone", Search.ownState("is my phone charging right now"));
        check("own: this phone", Search.ownState("what is the charge on this phone"));
        check("own: the phone", Search.ownState("is the phone hot"));
        check("own: the device", Search.ownState("is the device charging"));
        check("own: my battery", Search.ownState("what percent is my battery at"));
        check("own: my storage", Search.ownState("how full is my storage"));
        check("own: my disk", Search.ownState("is my disk full"));
        check("own: this device", Search.ownState("this device"));
        check("own: case and punctuation (My Phone's)", Search.ownState("Is My Phone's battery OK?"));
        check("own: not the battery (only my/this)", !Search.ownState("what is the battery of a car"));
        check("own: not the storage", !Search.ownState("how much is the storage"));
        check("own: not a phone", !Search.ownState("how long does a phone battery last"));
        check("own: not an iphone", !Search.ownState("how much storage does my iphone have"));
        check("own: not my laptop", !Search.ownState("why does my laptop battery drain"));
        check("own: not my car", !Search.ownState("how do I charge my car"));
        check("own: instruction how do i", !Search.ownState("how do I charge my phone faster"));
        check("own: instruction how can i", !Search.ownState("how can i check my storage"));
        check("own: instruction how should i", !Search.ownState("how should i clean my phone"));
        check("own: instruction how to", !Search.ownState("how to empty my disk"));
        check("own: instruction should i", !Search.ownState("should i charge my battery overnight"));
        check("own: 'i' alone is not an instruction", Search.ownState("do i have space on my phone"));
        check("own: my at the end", !Search.ownState("phone my"));
        check("own: empty", !Search.ownState(""));
        check("own: null", !Search.ownState(null));
        check("own: punctuation only", !Search.ownState("?!"));

        List<Tools.Tool> std = Tools.standard(new File(work, "own-lib"), CLOCK, null, G).all();
        // the gate's question: battery 2 of 4 (not two thirds) but it is about the phone: forced
        eq("rule: the gate's question forces battery", List.of("battery"), forced(std, "is my phone charging right now"));
        eq("rule: ... and offers all three", List.of("battery", "disk_usage", "now"), Search.ids(Search.tools(std, "is my phone charging right now", 1, 3)));
        eq("rule: time on my phone -> now (phone is generic, time is evidence)", List.of("now"), forced(std, "what time does my phone show"));
        eq("rule: storage nearly full or battery low -> the most evidence wins", List.of("disk_usage"), forced(std, "is my storage nearly full or my battery low"));
        eq("rule: generic words only -> nothing", List.of(), forced(std, "my phone now"));
        eq("rule: right now my phone is -> nothing", List.of(), forced(std, "right now my phone is"));
        eq("rule: not own -> nothing extra (Tesla)", List.of(), forced(std, "what battery does a Tesla use"));
        eq("rule: the battery of a car -> nothing", List.of(), forced(std, "the battery of a car"));
        eq("rule: an instruction is never forced, not even by the two-thirds rule (charge my phone is 2/2)", List.of(), forced(std, "how do I charge my phone"));
        eq("rule: ... though its tools are still offered", List.of("battery", "disk_usage"), Search.ids(Search.tools(std, "how do I charge my phone", 1, 3)));
        eq("rule: should i (2/3 for battery) -> not forced", List.of(), forced(std, "should i charge my battery overnight"));
        eq("rule: the closet (held-out hd07, 2/3 for disk_usage) -> not forced", List.of(), forced(std, "how do I free up space in my closet"));
        eq("rule: plugged is a battery word", List.of("battery"), forced(std, "is the phone plugged in"));
        check("instruction: how do i", Search.instruction("How do I charge my phone?"));
        check("instruction: how to", Search.instruction("how to empty my disk"));
        check("instruction: not a state question", !Search.instruction("how much battery is left"));
        check("instruction: 'how' + 'to' apart is not", !Search.instruction("how close to full is my disk"));
        check("instruction: null", !Search.instruction(null));
        eq("rule: instruction, 1 of 3 -> nothing", List.of(), forced(std, "how can i check my storage"));
        eq("rule: a write tool is never forced by it", List.of(), forced(std, "is my phone noted"));
        // ties: two read tools with the same evidence are both forced (as the two-thirds rule's ties)
        List<Tools.Tool> tie = List.of(
                new Tools.NotYet("aaa", "aaa {} - a test tool", "hot", "read"),
                new Tools.NotYet("bbb", "bbb {} - a test tool", "hot", "read"),
                new Tools.NotYet("ccc", "ccc {} - a test tool", "hot", "write"));
        eq("rule: tie -> all read tools with the most evidence", List.of("aaa", "bbb"), forced(tie, "is my phone hot today maybe"));
        eq("rule: the top N cut applies", List.of("aaa"), Search.ids(Search.first(Search.tools(tie, "is my phone hot today maybe", 1, 1), List.of())));
        // rule 2 still applies: the passage must be beaten
        List<Search.Hit> th = Search.tools(std, "is my phone charging right now", 1, 3);
        eq("rule: a passage with as many terms wins", List.of(), Search.ids(Search.first(th, List.of(new Search.Hit(2, "p")))));
        eq("rule: a weaker passage loses", List.of("battery"), Search.ids(Search.first(th, List.of(new Search.Hit(1, "p")))));

        // through Basicly.ask: forced round 1, the result recorded
        MockModel m = new MockModel("S One moment.\nX {\"tool\":\"battery\"}\n", "S The phone is not charging.\n");
        Basicly.Result r = basicly("own-ask", m, Tools.standard(new File(work, "own-ask-lib"), CLOCK, new FakeDevice(), G), null)
                .ask("is my phone charging right now", new Basicly.Settings(), null);
        check("ask: own state recorded", r.ownState);
        eq("ask: battery forced", List.of("battery"), r.toolsFirst);
        check("ask: round 1 required a tool, narrowed to battery", m.options.get(0).requireTool && m.options.get(0).firstTools.size() == 1 && m.options.get(0).firstTools.get(0).name.equals("battery"));
        Gbnf g = new Gbnf(ToolGrammar.forOptions(Text.read(new File(root, "grammar/lines.gbnf")), m.options.get(0)));
        check("ask: the forced grammar rejects the invented answer of the gate", !g.matches("root", "S The phone is charging."));
        check("ask: the forced grammar allows the battery call", g.matches("root", "S One moment.\nX {\"tool\":\"battery\"}"));
        MockModel mt = new MockModel("S I do not know that.\n");
        Basicly.Result rt = basicly("own-tesla", mt, null, null).ask("what battery does a Tesla use", new Basicly.Settings(), null);
        check("ask: Tesla not own state, not forced", !rt.ownState && rt.toolsFirst.isEmpty() && !mt.options.get(0).requireTool);
        MockModel mc = new MockModel("S I do not know that.\n");
        Basicly.Result rc = basicly("own-car", mc, null, null).ask("how do I charge an electric car", new Basicly.Settings(), null);
        check("ask: electric car not forced", !rc.ownState && rc.toolsFirst.isEmpty() && !mc.options.get(0).requireTool);
    }

    private static List<String> forced(List<Tools.Tool> tools, String q) {
        return Search.ids(Search.first(Search.tools(tools, q, 1, 3), List.of()));
    }

    // ---- cancel ----

    /** Streams a fixed reply one character per token through Model.stream (as Engine.LlamaModel does). */
    static final class TokenModel implements Model {
        final List<String> replies;
        int next;
        final List<List<Msg>> calls = new ArrayList<>();
        final List<Stats> stats = new ArrayList<>();
        final AtomicInteger tokensAfterCancel = new AtomicInteger();
        Runnable onToken = () -> {};
        int tokenNo;
        int cancelAtToken = -1;
        Runnable cancelAction;
        TokenModel(String... replies) { this.replies = List.of(replies); }
        @Override public Stats generate(List<Msg> messages, Options o, Sink sink) throws Exception {
            calls.add(new ArrayList<>(messages));
            String reply = replies.get(Math.min(next++, replies.size() - 1));
            Stats st = new Stats();
            int[] i = {0};
            Model.stream(new Tokens() {
                @Override public String next() {
                    if (i[0] >= reply.length()) return null;
                    tokenNo++;
                    if (tokenNo == cancelAtToken && cancelAction != null) cancelAction.run();
                    return reply.substring(i[0], ++i[0]);
                }
                @Override public int stopReason() { return i[0] >= reply.length() ? 1 : 0; }
            }, new Sink() {
                @Override public boolean piece(String p) {
                    if (sink.cancelled()) tokensAfterCancel.incrementAndGet();
                    return sink.piece(p);
                }
                @Override public boolean cancelled() { return sink.cancelled(); }
            }, st);
            stats.add(st);
            return st;
        }
    }

    private static void cancel() throws Exception {
        // Model.stream on its own
        AtomicBoolean c = new AtomicBoolean(true);
        Model.Stats st = new Model.Stats();
        int[] asked = {0};
        Model.stream(new Model.Tokens() {
            @Override public String next() { asked[0]++; return "x"; }
            @Override public int stopReason() { return 0; }
        }, new Model.Sink() {
            @Override public boolean piece(String p) { return true; }
            @Override public boolean cancelled() { return c.get(); }
        }, st);
        check("stream: cancelled before the first token -> no token sampled", asked[0] == 0 && st.genTokens == 0 && st.stopped && st.stop.equals("cancelled"));
        Model.Stats st2 = new Model.Stats();
        int[] n = {0};
        Model.stream(new Model.Tokens() {
            @Override public String next() { return n[0]++ < 100 ? "y" : null; }
            @Override public int stopReason() { return 1; }
        }, new Model.Sink() {
            int k;
            @Override public boolean piece(String p) { return ++k < 5; }
        }, st2);
        check("stream: a sink stop that is not a cancel is still 'sink'", st2.stop.equals("sink") && st2.genTokens == 5);

        // through Basicly.ask: cancel at token 12 of the first reply (inside the S line)
        AtomicBoolean flag = new AtomicBoolean();
        TokenModel m = new TokenModel("S The S code marks a spoken sentence and much more.\nT sources: line-format\n");
        m.cancelAtToken = 12;
        m.cancelAction = () -> flag.set(true);
        List<String> spoken = new ArrayList<>();
        File lib = fresh("cancel-lib");
        File log = new File(work, "cancel-log"); rm(log);
        Basicly b = new Basicly(lib, log, Tools.standard(lib, CLOCK, null, G), prefix(), m, spoken::add,
                new Graphics.DotFileSink(new File(work, "cancel-out"), CLOCK), null, CLOCK);
        Conversation conv = new Conversation();
        List<String> events = new ArrayList<>();
        Basicly.Events ev = new Basicly.Events() { @Override public void line(Basicly.Channel ch, String t) { events.add(ch.json + ": " + t); } };
        Basicly.Result r = conv.ask(b, "which channel code is used for speech", new Basicly.Settings(), ev, null, flag::get);
        check("cancel: result cancelled", r.cancelled);
        check("cancel: stopped within one token (no piece routed after the cancel)", m.tokensAfterCancel.get() <= 1);
        eq("cancel: the reply text stops at the token before the cancel (token 12 is never routed)", "S The S cod", r.replies.get(0));
        check("cancel: the half line is not routed or spoken", spoken.isEmpty() && r.modelLines.isEmpty());
        eq("cancel: the stop reason is cancelled", "cancelled", r.roundStats.get(0).stop);
        eq("cancel: notice", List.of("notice: [cancelled]"), events);
        check("cancel: no 'no reply' notice on a cancel", r.lines.size() == 1);
        check("cancel: not added to the conversation", conv.size() == 0);
        String logText = Text.read(new File(log, "20261104.log"));
        check("cancel: the STAT line says cancelled=1", logText.contains("STAT lines=0 bad=0 rounds=1 secs=") && logText.contains(" gfx_bad=0 guard=0 cancelled=1\n"));
        // the next question on the same pipeline and model works, with a clean conversation
        flag.set(false);
        m.cancelAtToken = -1;
        Basicly.Result r2 = conv.ask(b, "which channel code is used for speech", new Basicly.Settings(), null, null, flag::get);
        check("cancel: the next question works", !r2.cancelled && r2.error == null && r2.lines.get(0).text.equals("The S code marks a spoken sentence and much more."));
        check("cancel: the next question has no leftover of the cancelled reply", m.calls.get(1).size() == 2 && !m.calls.get(1).toString().contains("The S code"));
        eq("cancel: the next question is the same prompt as the first (KV prefix reusable)", m.calls.get(0).toString(), m.calls.get(1).toString());
        check("cancel: and it is kept in the conversation", conv.size() == 1);
        String logText2 = Text.read(new File(log, "20261104.log"));
        check("cancel: the next STAT line has no cancelled", logText2.trim().endsWith("gfx_bad=0 guard=0"));

        // a pending tool round is abandoned: cancel arrives with the X line
        AtomicBoolean f2 = new AtomicBoolean();
        AtomicInteger toolRuns = new AtomicInteger();
        Tools tools = new Tools(G).add(new Tools.Tool("now", "now {} - the current date and time", "time date today clock day week month year hour now", "read") {
            @Override public String run(java.util.Map<String, Object> call) { toolRuns.incrementAndGet(); return "Wed Nov  4 09:05:03 UTC 2026\n"; }
        });
        TokenModel mx = new TokenModel("S One moment.\nX {\"tool\":\"now\"}\n", "S It is 09:05.\n");
        Basicly bx = new Basicly(fresh("cancel-x-lib"), new File(work, "cancel-x-log"), tools, prefix(), mx, null,
                new Graphics.DotFileSink(new File(work, "cancel-x-out"), CLOCK), null, CLOCK);
        // cancel as the X line's last character arrives
        mx.cancelAtToken = "S One moment.\nX {\"tool\":\"now\"}\n".length();
        mx.cancelAction = () -> f2.set(true);
        Basicly.Result rx = bx.ask("what time is it", new Basicly.Settings(), null, null, f2::get);
        check("cancel at the X line: the tool is not run", toolRuns.get() == 0 && rx.toolCalls.isEmpty());
        check("cancel at the X line: no second round", rx.rounds == 1 && mx.calls.size() == 1 && rx.cancelled);
        // cancel between rounds (after the tool ran): no next round
        AtomicBoolean f3 = new AtomicBoolean();
        Tools tools3 = new Tools(G).add(new Tools.Tool("now", "now {} - the current date and time", "time date today clock day week month year hour now", "read") {
            @Override public String run(java.util.Map<String, Object> call) { f3.set(true); return "Wed Nov  4 09:05:03 UTC 2026\n"; }
        });
        TokenModel m3 = new TokenModel("S One moment.\nX {\"tool\":\"now\"}\n", "S It is 09:05.\n");
        Basicly.Result r3 = new Basicly(fresh("cancel-3-lib"), new File(work, "cancel-3-log"), tools3, prefix(), m3, null,
                new Graphics.DotFileSink(new File(work, "cancel-3-out"), CLOCK), null, CLOCK).ask("what time is it", new Basicly.Settings(), null, null, f3::get);
        check("cancel during the tool: the call is recorded, no next round", r3.cancelled && r3.toolCalls.size() == 1 && r3.rounds == 1 && m3.calls.size() == 1);
        // cancelled before it started (queued behind another question)
        TokenModel m4 = new TokenModel("S x\n");
        Basicly.Result r4 = new Basicly(fresh("cancel-4-lib"), new File(work, "cancel-4-log"), Tools.standard(fresh("cancel-4-lib"), CLOCK, null, G), prefix(), m4, null,
                new Graphics.DotFileSink(new File(work, "cancel-4-out"), CLOCK), null, CLOCK).ask("which channel code is used for speech", new Basicly.Settings(), null, null, () -> true);
        check("cancel before the first round: the model is never run", r4.cancelled && m4.calls.isEmpty() && r4.rounds == 0);
        // the decline path is not affected by a cancel flag (nothing to stop)
        Basicly.Result r5 = new Basicly(fresh("cancel-5-lib"), new File(work, "cancel-5-log"), Tools.standard(fresh("cancel-5-lib"), CLOCK, null, G), prefix(), new MockModel.Never(), null,
                new Graphics.DotFileSink(new File(work, "cancel-5-out"), CLOCK), null, CLOCK).ask("lattice chromodynamics renormalization", new Basicly.Settings(), null, null, () -> true);
        check("cancel: a declined question is still declined", r5.declined && !r5.cancelled);
        // the old 4-argument ask never cancels
        Basicly.Result r6 = new Basicly(fresh("cancel-6-lib"), new File(work, "cancel-6-log"), Tools.standard(fresh("cancel-6-lib"), CLOCK, null, G), prefix(), new TokenModel("S x\n"), null,
                new Graphics.DotFileSink(new File(work, "cancel-6-out"), CLOCK), null, CLOCK).ask("which channel code is used for speech", new Basicly.Settings(), null, null);
        check("cancel: ask without a Cancel runs to the end", !r6.cancelled && r6.lines.get(0).text.equals("x"));
    }

    // ---- the confirm dialog's waiting logic ----

    /** A fake dialog: answers with {@code answer} after {@code delayMs} on another thread (null: never). */
    static final class FakeAsker implements Confirmation.Asker {
        final Boolean answer; final long delayMs; final boolean canShow; final boolean twice;
        final List<String> shown = new ArrayList<>();
        final AtomicInteger dismissed = new AtomicInteger();
        FakeAsker(Boolean answer, long delayMs, boolean canShow, boolean twice) { this.answer = answer; this.delayMs = delayMs; this.canShow = canShow; this.twice = twice; }
        @Override public boolean show(String name, String json, Confirmation.Answer a) {
            if (!canShow) return false;
            shown.add(name + " " + json);
            if (answer != null) new Thread(() -> {
                try { Thread.sleep(delayMs); } catch (InterruptedException ignored) {}
                a.answer(answer);
                if (twice) a.answer(!answer);
            }).start();
            return true;
        }
        @Override public void dismiss() { dismissed.incrementAndGet(); }
    }

    private static void confirmation() throws Exception {
        String call = "{\"tool\":\"note_add\",\"text\":\"hi\"}";
        FakeAsker allow = new FakeAsker(true, 30, true, false);
        Confirmation c = new Confirmation(allow, 5000, null);
        eq("dialog: Allow -> ALLOW", Tools.Decision.ALLOW, c.confirm("note_add", call));
        eq("dialog: shows the exact call", List.of("note_add " + call), allow.shown);
        eq("dialog: outcome allow", "allow", c.outcome());
        Confirmation cd = new Confirmation(new FakeAsker(false, 30, true, false), 5000, null);
        eq("dialog: Deny (or back/dismiss, which answer false) -> DENY", Tools.Decision.DENY, cd.confirm("note_add", call));
        eq("dialog: outcome deny", "deny", cd.outcome());
        Confirmation c2 = new Confirmation(new FakeAsker(true, 10, true, true), 5000, null);
        eq("dialog: only the first answer counts (Allow, then the dismiss listener's false)", Tools.Decision.ALLOW, c2.confirm("note_add", call));
        FakeAsker never = new FakeAsker(null, 0, true, false);
        Confirmation ct = new Confirmation(never, 300, null);
        long t0 = System.nanoTime();
        Tools.Decision dt = ct.confirm("note_add", call);
        long ms = (System.nanoTime() - t0) / 1_000_000L;
        eq("dialog: no answer -> DENY after the timeout", Tools.Decision.DENY, dt);
        check("dialog: the timeout is honoured (300 ms, took " + ms + ")", ms >= 290 && ms < 3000);
        check("dialog: the dialog is closed on timeout", never.dismissed.get() >= 1);
        eq("dialog: outcome timeout", "timeout", ct.outcome());
        AtomicBoolean cancelled = new AtomicBoolean();
        FakeAsker never2 = new FakeAsker(null, 0, true, false);
        Confirmation cc = new Confirmation(never2, 60_000, cancelled::get);
        new Thread(() -> { try { Thread.sleep(150); } catch (InterruptedException ignored) {} cancelled.set(true); }).start();
        t0 = System.nanoTime();
        eq("dialog: cancel while waiting -> DENY", Tools.Decision.DENY, cc.confirm("note_add", call));
        ms = (System.nanoTime() - t0) / 1_000_000L;
        check("dialog: the cancel ends the wait promptly (" + ms + " ms)", ms < 2000);
        check("dialog: the dialog is closed on cancel", never2.dismissed.get() >= 1);
        eq("dialog: outcome cancelled", "cancelled", cc.outcome());
        FakeAsker unused = new FakeAsker(true, 0, true, false);
        eq("dialog: already cancelled -> DENY without showing", Tools.Decision.DENY, new Confirmation(unused, 1000, () -> true).confirm("note_add", call));
        check("dialog: ... nothing shown", unused.shown.isEmpty());
        eq("dialog: no Activity (null asker) -> CANNOT_ASK", Tools.Decision.CANNOT_ASK, new Confirmation(null, 1000, null).confirm("note_add", call));
        eq("dialog: cannot show -> CANNOT_ASK", Tools.Decision.CANNOT_ASK, new Confirmation(new FakeAsker(true, 0, false, false), 1000, null).confirm("note_add", call));
        Confirmation.Asker boom = new Confirmation.Asker() {
            @Override public boolean show(String n, String j, Confirmation.Answer a) { throw new IllegalStateException("no window"); }
            @Override public void dismiss() {}
        };
        eq("dialog: show throws -> CANNOT_ASK", Tools.Decision.CANNOT_ASK, new Confirmation(boom, 1000, null).confirm("note_add", call));
        eq("headless: yes -> allow (unchanged)", Tools.Decision.ALLOW, Headless.confirmFor(true).confirm("note_add", call));
        eq("headless: no yes -> CANNOT_ASK (unchanged, no dialog)", Tools.Decision.CANNOT_ASK, Headless.confirmFor(false).confirm("note_add", call));

        // through Basicly.ask (the real call path: Tools.call -> the pipeline's recording wrapper -> Confirmation)
        String q = "remember that the spare key is under the blue flowerpot";
        String x = "S One moment.\nX {\"tool\":\"note_add\",\"text\":\"The spare key is under the blue flowerpot\"}\n";
        FakeAsker a1 = new FakeAsker(true, 20, true, false);
        File lib1 = fresh("dlg-allow-lib");
        Basicly.Result ra = basicly("dlg-allow", new MockModel(x, "S Saved.\n"), Tools.standard(lib1, CLOCK, null, G), new Confirmation(a1, 5000, null), lib1).ask(q, new Basicly.Settings(), null);
        check("ask + dialog Allow: saved", ra.toolCalls.size() == 1 && ra.toolCalls.get(0).result.startsWith("saved as note-"));
        check("ask + dialog Allow: the dialog showed the model's exact call", a1.shown.equals(List.of("note_add {\"tool\":\"note_add\",\"text\":\"The spare key is under the blue flowerpot\"}")));
        check("ask + dialog Allow: recorded", ra.confirms.size() == 1 && ra.confirms.get(0).decision == Tools.Decision.ALLOW && ra.confirms.get(0).tool.equals("note_add"));
        check("ask + dialog Allow: the note is in the library", new File(lib1, "note-20261104-090503.txt").isFile());
        File lib2 = fresh("dlg-deny-lib");
        Basicly.Result rdn = basicly("dlg-deny", new MockModel(x, "S Not saved.\n"), Tools.standard(lib2, CLOCK, null, G), new Confirmation(new FakeAsker(false, 20, true, false), 5000, null), lib2).ask(q, new Basicly.Settings(), null);
        eq("ask + dialog Deny: refused by user", "refused by user ", rdn.toolCalls.get(0).result);
        check("ask + dialog Deny: nothing saved", !new File(lib2, "note-20261104-090503.txt").exists());
        check("ask + dialog Deny: the run goes on to answer", rdn.rounds == 2 && !rdn.cancelled);
        File lib3 = fresh("dlg-timeout-lib");
        Basicly.Result rto = basicly("dlg-timeout", new MockModel(x, "S Not saved.\n"), Tools.standard(lib3, CLOCK, null, G), new Confirmation(new FakeAsker(null, 0, true, false), 200, null), lib3).ask(q, new Basicly.Settings(), null);
        eq("ask + dialog timeout: refused by user", "refused by user ", rto.toolCalls.get(0).result);
        // cancel while the dialog is up: DENY, then the run stops (no round 2)
        AtomicBoolean cf = new AtomicBoolean();
        File lib4 = fresh("dlg-cancel-lib");
        MockModel mc = new MockModel(x, "S Not saved.\n");
        new Thread(() -> { try { Thread.sleep(150); } catch (InterruptedException ignored) {} cf.set(true); }).start();
        Basicly.Result rcn = basicly("dlg-cancel", mc, Tools.standard(lib4, CLOCK, null, G), new Confirmation(new FakeAsker(null, 0, true, false), 60_000, cf::get), lib4)
                .ask(q, new Basicly.Settings(), null, null, cf::get);
        check("ask + cancel during the dialog: refused, cancelled, no next round", rcn.cancelled && rcn.toolCalls.get(0).result.equals("refused by user ") && mc.calls.size() == 1 && rcn.rounds == 1);
        check("ask + cancel during the dialog: recorded as DENY", rcn.confirms.size() == 1 && rcn.confirms.get(0).decision == Tools.Decision.DENY);
        // a read tool never asks
        FakeAsker a5 = new FakeAsker(true, 0, true, false);
        basicly("dlg-read", new MockModel("S One moment.\nX {\"tool\":\"now\"}\n", "S x\n"), null, new Confirmation(a5, 1000, null), null).ask("what time is it", new Basicly.Settings(), null);
        check("ask: a read tool never opens the dialog", a5.shown.isEmpty());
    }

    // ---- voice ----
    private static void voice() {
        eq("voice: 7 no match", VoiceText.NO_MATCH, VoiceText.error(7));
        eq("voice: 6 speech timeout", VoiceText.SPEECH_TIMEOUT, VoiceText.error(6));
        eq("voice: 1 network timeout", VoiceText.NETWORK_TIMEOUT, VoiceText.error(1));
        eq("voice: 9 permission", VoiceText.PERMISSION_DENIED, VoiceText.error(9));
        eq("voice: 2 network", VoiceText.NETWORK, VoiceText.error(2));
        eq("voice: 8 busy", VoiceText.BUSY, VoiceText.error(8));
        eq("voice: 3 audio", VoiceText.AUDIO, VoiceText.error(3));
        eq("voice: 13 language unavailable", VoiceText.LANGUAGE, VoiceText.error(13));
        eq("voice: 5 client -> generic", "speech recognition failed (error 5)", VoiceText.error(5));
        eq("voice: unknown code -> generic", "speech recognition failed (error 42)", VoiceText.error(42));
        for (int i = 1; i <= 15; i++) check("voice: code " + i + " has a name and a message", !VoiceText.errorName(i).startsWith("error_") && !VoiceText.error(i).isEmpty());
        eq("voice: name 7", "no_match", VoiceText.errorName(7));
        eq("voice: name 6", "speech_timeout", VoiceText.errorName(6));
        eq("voice: question = first non-blank result, trimmed", "what time is it", VoiceText.question(List.of(" ", "  what time is it ", "x")));
        eq("voice: no results -> null (no match)", null, VoiceText.question(List.of()));
        eq("voice: null results -> null", null, VoiceText.question(null));
        VoiceText.Hook h = VoiceText.parseHook("result:what time is it");
        check("hook: result", h != null && h.kind.equals("result") && h.text.equals("what time is it"));
        h = VoiceText.parseHook("result:");
        check("hook: empty result (a no match)", h != null && h.kind.equals("result") && h.text.isEmpty());
        h = VoiceText.parseHook("partial:what ti");
        check("hook: partial", h != null && h.kind.equals("partial") && h.text.equals("what ti"));
        h = VoiceText.parseHook("error:7");
        check("hook: error code", h != null && h.kind.equals("error") && h.code == 7);
        h = VoiceText.parseHook(" error: 6 ");
        check("hook: error code with spaces", h != null && h.code == 6);
        check("hook: unavailable", VoiceText.parseHook("unavailable").kind.equals("unavailable"));
        check("hook: denied", VoiceText.parseHook("denied").kind.equals("denied"));
        check("hook: malformed error code", VoiceText.parseHook("error:x") == null);
        check("hook: unknown kind", VoiceText.parseHook("shout:hi") == null);
        check("hook: no colon", VoiceText.parseHook("hello") == null);
        check("hook: null", VoiceText.parseHook(null) == null);
        check("hook: a result text with a colon keeps it", VoiceText.parseHook("result:what is 2:30").text.equals("what is 2:30"));
    }

    // ---- last-run.json ----
    private static void report() throws Exception {
        AtomicBoolean flag = new AtomicBoolean();
        TokenModel m = new TokenModel("S The S code marks a spoken sentence.\n");
        m.cancelAtToken = 5;
        m.cancelAction = () -> flag.set(true);
        Basicly.Result r = new Basicly(fresh("rep-lib"), new File(work, "rep-log"), Tools.standard(fresh("rep-lib"), CLOCK, null, G), prefix(), m, null,
                new Graphics.DotFileSink(new File(work, "rep-out"), CLOCK), null, CLOCK).ask("which channel code is used for speech", new Basicly.Settings(), null, null, flag::get);
        RunReport rep = new RunReport();
        rep.source = "voice";
        rep.heard = "which channel code is used for speech";
        rep.question = r.question;
        rep.result = r;
        rep.muted = false;
        rep.tts = "ok";
        rep.cancelRequestedAtMs = 1234;
        rep.utterances.add(new RunReport.Utterance("u1", "Hello \"there\"", 10, "done"));
        rep.utterances.get(0).startMs = 11; rep.utterances.get(0).doneMs = 12;
        rep.utterances.add(new RunReport.Utterance("u2", "Bye", 13, "queued"));
        check("report: not settled while an utterance is queued", !rep.speechSettled());
        rep.utterances.get(1).state = "stopped";
        check("report: settled when every utterance is done/stopped", rep.speechSettled());
        check("report: utterance lookup", rep.utterance("u2") != null && rep.utterance("u9") == null);
        r.confirms.add(new Basicly.ConfirmAsk("note_add", "{\"tool\":\"note_add\",\"text\":\"a\"}", Tools.Decision.DENY, 60000));
        String j = rep.toJson();
        Text.writeAtomic(new File(work, "report-m3.json"), j);
        check("report: cancelled", j.contains("\"cancelled\": true,"));
        check("report: cancel_requested_at_ms", j.contains("\"cancel_requested_at_ms\": 1234,"));
        check("report: heard", j.contains("\"heard\": \"which channel code is used for speech\","));
        check("report: own_state", j.contains("\"own_state\": false,"));
        check("report: confirms", j.contains("\"confirms\": [{\"tool\": \"note_add\", \"call\": \"{\\\"tool\\\":\\\"note_add\\\",\\\"text\\\":\\\"a\\\"}\", \"decision\": \"DENY\", \"ms\": 60000}],"));
        check("report: speech", j.contains("\"speech\": {\"muted\": false, \"tts\": \"ok\", \"settled\": true, \"utterances\": [")
                && j.contains("{\"id\": \"u1\", \"text\": \"Hello \\\"there\\\"\", \"state\": \"done\", \"queued_ms\": 10, \"start_ms\": 11, \"done_ms\": 12}"));
        check("report: summary says cancelled", rep.summary().startsWith("cancelled after 1 round"));
        RunReport empty = new RunReport();
        String je = empty.toJson();
        Text.writeAtomic(new File(work, "report-m3-empty.json"), je);
        check("report: defaults (heard null, no utterances)", je.contains("\"heard\": null,") && je.contains("\"utterances\": []},") && je.contains("\"confirms\": [],"));
    }

    // ---- helpers ----
    private static String prefix() throws IOException { return Text.read(new File(root, "prompts/prefix.txt")); }

    private static File fresh(String name) throws IOException {
        File lib = new File(work, name);
        rm(lib); lib.mkdirs();
        File[] src = new File(root, "library").listFiles();
        if (src != null) for (File f : src) if (f.getName().endsWith(".txt")) Text.writeAtomic(new File(lib, f.getName()), Text.read(f));
        return lib;
    }

    private static Basicly basicly(String name, Model m, Tools tools, Tools.Confirm confirm, File lib) throws IOException {
        if (lib == null) lib = fresh(name + "-lib");
        File log = new File(work, name + "-log"); rm(log);
        return new Basicly(lib, log, tools == null ? Tools.standard(lib, CLOCK, null, G) : tools, prefix(), m, null,
                new Graphics.DotFileSink(new File(work, name + "-out"), CLOCK), confirm, CLOCK);
    }

    private static Basicly basicly(String name, Model m, Tools tools, Tools.Confirm confirm) throws IOException {
        return basicly(name, m, tools, confirm, null);
    }

    private static void rm(File f) {
        File[] k = f.listFiles();
        if (k != null) for (File c : k) rm(c);
        f.delete();
    }
}
