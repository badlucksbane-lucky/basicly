package com.basicly;

import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

/**
 * JUnit-free tests for basicly's pure-Java logic (RunReport, Headless, ModelLocator; the pipeline is CoreTest). Run on a step node
 * with plain `java`, never on the Pi: see tests/run.sh. Exit status 1 on any failure.
 * Argument 1 (optional): a path to write a sample last-run.json to, which run.sh then checks with jq.
 */
public final class PureLogicTest {
    private static int passed, failed;

    private static void check(String name, boolean ok) {
        if (ok) passed++; else { failed++; System.out.println("FAIL " + name); }
    }
    private static void eq(String name, Object want, Object got) {
        boolean ok = want == null ? got == null : want.equals(got);
        if (!ok) System.out.println("  want: " + want + "\n  got:  " + got);
        check(name, ok);
    }

    public static void main(String[] args) throws Exception {
        // a locale with a decimal comma: JSON must still use '.'
        Locale.setDefault(Locale.GERMANY);

        // ---- RunReport.tokPerSec ----
        eq("tokPerSec normal", 4.0, RunReport.tokPerSec(20, 5000));
        eq("tokPerSec zero ms", 0.0, RunReport.tokPerSec(20, 0));
        eq("tokPerSec negative ms", 0.0, RunReport.tokPerSec(20, -3));
        eq("tokPerSec zero tokens", 0.0, RunReport.tokPerSec(0, 1000));
        check("tokPerSec finite", Double.isFinite(RunReport.tokPerSec(1, 1)));

        // ---- RunReport.quote ----
        eq("quote plain", "\"abc\"", RunReport.quote("abc"));
        eq("quote null", "\"\"", RunReport.quote(null));
        eq("quote quote+backslash", "\"a\\\"b\\\\c\"", RunReport.quote("a\"b\\c"));
        eq("quote newline/tab/cr", "\"1\\n2\\t3\\r\"", RunReport.quote("1\n2\t3\r"));
        eq("quote backspace/formfeed", "\"\\b\\f\"", RunReport.quote("\b\f"));
        eq("quote control char", "\"\\u0001\\u001f\"", RunReport.quote("\u0001\u001f"));
        eq("quote line separators", "\"\\u2028\\u2029\"", RunReport.quote("  "));
        eq("quote unicode kept", "\"café 😀\"", RunReport.quote("café 😀"));

        // ---- RunReport.toJson / summary (M2 shape: a pipeline result + model stats) ----
        RunReport r = new RunReport();
        r.source = "headless"; r.question = "Say \"hi\"\n";
        r.modelPath = "/sdcard/Android/data/com.basicly/files/models/m.gguf"; r.modelBytes = 1117320736L;
        r.modelLoadedThisRun = true; r.loadMs = 1234; r.maxTokens = 300; r.temperature = 0.2;
        r.systemInfo = "CPU : NEON = 1 |";
        r.result = new Basicly.Result();
        r.result.rounds = 1;
        r.result.replies.add("Hi!\nBye\\");
        Model.Stats ms = new Model.Stats();
        ms.promptTokens = 30; ms.promptMs = 1500; ms.genTokens = 40; ms.genMs = 10000;
        r.result.roundStats.add(ms);
        String j = r.toJson();
        check("json has prompt_tok_s with dot", j.contains("\"prompt_tok_s\": 20.00,"));
        check("json has gen_tok_s with dot", j.contains("\"gen_tok_s\": 4.00,"));
        check("json temperature with dot", j.contains("\"temperature\": 0.20, \"n_ctx\": "));
        check("json error null", j.contains("\"error\": null,"));
        check("json escapes replies", j.contains("\"replies\": [\"Hi!\\nBye\\\\\"],"));
        check("json escapes question", j.contains("\"question\": \"Say \\\"hi\\\"\\n\","));
        check("json model_bytes long", j.contains("\"model_bytes\": 1117320736,"));
        check("json loaded flag", j.contains("\"model_loaded_this_run\": true,"));
        check("json ends with object close", j.trim().endsWith("}"));
        check("json no raw newline inside strings", !j.contains("Hi!\nBye"));
        eq("summary ok", "load 1234 ms | 1 round(s) | prompt 30 tok (+0 cached) in 1500 ms (20.00 tok/s) | gen 40 tok in 10000 ms (4.00 tok/s)", r.summary());
        check("ok() true", r.ok());
        if (args.length > 0) write(args[0], j);

        RunReport e = new RunReport();
        e.error = "no .gguf model in /x \"y\"";
        check("error not ok", !e.ok());
        eq("summary error", "error: no .gguf model in /x \"y\"", e.summary());
        String ej = e.toJson();
        check("json error string escaped", ej.contains("\"error\": \"no .gguf model in /x \\\"y\\\"\","));
        check("json error zero rates", ej.contains("\"gen_tok_s\": 0.00,") && ej.contains("\"prompt_tok_s\": 0.00,"));
        RunReport pe = new RunReport();
        pe.result = new Basicly.Result();
        pe.result.error = "native says no";
        check("pipeline error -> not ok", !pe.ok());
        eq("pipeline error text", "native says no", pe.errorText());
        if (args.length > 1) write(args[1], ej);

        // ---- RunReport.chunk ----
        eq("chunk empty", List.of(""), RunReport.chunk("", 10));
        eq("chunk null", List.of(""), RunReport.chunk(null, 10));
        eq("chunk short", List.of("abc"), RunReport.chunk("abc", 10));
        eq("chunk exact", List.of("abcd", "efgh"), RunReport.chunk("abcdefgh", 4));
        eq("chunk remainder", List.of("abc", "def", "g"), RunReport.chunk("abcdefg", 3));
        // "ab" + U+1F600 (surrogate pair) : a cut at 3 would split the pair, so the first chunk is "ab"
        String emoji = "ab😀cd";
        List<String> ec = RunReport.chunk(emoji, 3);
        eq("chunk keeps surrogate pair", "ab", ec.get(0));
        eq("chunk rejoins", emoji, String.join("", ec));
        boolean threw = false;
        try { RunReport.chunk("abc", 1); } catch (IllegalArgumentException x) { threw = true; }
        check("chunk max<2 throws", threw);

        // ---- Headless ----
        eq("prompt null", null, Headless.promptFrom(null));
        eq("prompt empty", null, Headless.promptFrom(""));
        eq("prompt blank", null, Headless.promptFrom("  \n\t "));
        eq("prompt trimmed", "What is 2+2?", Headless.promptFrom("  What is 2+2? \n"));
        eq("nPredict missing", Headless.DEFAULT_N_PREDICT, Headless.nPredict(0));
        eq("nPredict negative", Headless.DEFAULT_N_PREDICT, Headless.nPredict(-5));
        eq("nPredict kept", 64, Headless.nPredict(64));
        eq("nPredict clamped", Headless.MAX_N_PREDICT, Headless.nPredict(1_000_000));
        check("shouldRun fresh intent", Headless.shouldRun("hi", false, false));
        check("shouldRun no prompt", !Headless.shouldRun(null, false, false));
        check("shouldRun restored (config change)", !Headless.shouldRun("hi", true, false));
        check("shouldRun from recents", !Headless.shouldRun("hi", false, true));

        // ---- ModelLocator ----
        eq("pick null", null, ModelLocator.pick(null, null));
        eq("pick empty", null, ModelLocator.pick(new String[0], null));
        eq("pick none gguf", null, ModelLocator.pick(new String[]{"a.txt", "b.gguf.part", "c.tmp"}, null));
        eq("pick bare .gguf rejected", null, ModelLocator.pick(new String[]{".gguf"}, null));
        eq("pick alphabetical", "a.gguf", ModelLocator.pick(new String[]{"z.gguf", "a.gguf", "m.gguf"}, null));
        eq("pick default beats alphabetical", ModelLocator.DEFAULT_MODEL,
                ModelLocator.pick(new String[]{"a.gguf", ModelLocator.DEFAULT_MODEL}, null));
        eq("pick preferred", "z.gguf", ModelLocator.pick(new String[]{"a.gguf", "z.gguf", ModelLocator.DEFAULT_MODEL}, "z.gguf"));
        eq("pick preferred missing", "a.gguf", ModelLocator.pick(new String[]{"a.gguf", "b.gguf"}, "zz.gguf"));
        eq("pick preferred not gguf", "a.gguf", ModelLocator.pick(new String[]{"a.gguf", "notes.txt"}, "notes.txt"));
        eq("pick upper-case ext", "M.GGUF", ModelLocator.pick(new String[]{"M.GGUF", "readme"}, null));
        eq("pick ignores partial push", "b.gguf", ModelLocator.pick(new String[]{"a.gguf.part", "b.gguf"}, null));
        String[] input = {"z.gguf", "a.gguf"};
        ModelLocator.pick(input, null);
        eq("pick does not reorder caller array", "z.gguf", input[0]);

        System.out.println("PureLogicTest: " + passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    private static void write(String path, String s) throws Exception {
        try (FileOutputStream o = new FileOutputStream(path)) { o.write(s.getBytes(StandardCharsets.UTF_8)); }
    }
}
