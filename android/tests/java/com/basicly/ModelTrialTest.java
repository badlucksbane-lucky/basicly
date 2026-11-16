package com.basicly;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The model-trial round: model selection ({@link ModelChoice}: name validation, the persisted setting, switching
 * through the same {@code select} / {@code ensureChosen} calls Engine makes) and {@link Model.ThinkStrip} through
 * {@link Model#stream}. Plain JVM, run by tests/run.sh on a step node. Args: [out dir] (sample JSON for jq).
 */
public final class ModelTrialTest {
    private static int passed, failed;

    private static void check(String name, boolean ok) {
        if (ok) passed++; else { failed++; System.out.println("FAIL " + name); }
    }
    private static void eq(String name, Object want, Object got) {
        boolean ok = want == null ? got == null : want.equals(got);
        if (!ok) System.out.println("  want: " + want + "\n  got:  " + got);
        check(name, ok);
    }

    /** Records every loader call in order, with the conversation resets in the same list. */
    static final class FakeLoader implements ModelChoice.Loader {
        final List<String> calls = new ArrayList<>();
        String failOn;                   // a file name whose load throws
        @Override public void unload() { calls.add("unload"); }
        @Override public long load(File f, int ctx) throws IOException {
            calls.add("load " + f.getName() + " " + ctx);
            if (f.getName().equals(failOn)) throw new IOException("llama could not load " + f.getName());
            return 42;
        }
        Runnable reset() { return () -> calls.add("reset"); }
    }

    static void touch(File f) throws IOException {
        try (FileOutputStream o = new FileOutputStream(f)) { o.write("GGUF".getBytes(StandardCharsets.US_ASCII)); }
    }

    public static void main(String[] args) throws Exception {
        File out = new File(args.length > 0 ? args[0] : "tests/out/trial");
        out.mkdirs();

        // ---- validName: plain *.gguf names in models/ only, never a path ----
        String def = ModelLocator.DEFAULT_MODEL;
        eq("valid: the default", def, ModelChoice.validName(def));
        eq("valid: Qwen3 Q8_0", "Qwen3-1.7B-Q8_0.gguf", ModelChoice.validName("Qwen3-1.7B-Q8_0.gguf"));
        eq("valid: trimmed", "a.gguf", ModelChoice.validName("  a.gguf\n"));
        eq("valid: upper-case extension", "A.GGUF", ModelChoice.validName("A.GGUF"));
        for (String bad : new String[]{null, "", "   ", "a/b.gguf", "/sdcard/x.gguf", "../x.gguf", "..", ".", ".hidden.gguf",
                "models\\x.gguf", "x.gguf.part", "x.bin", "gguf", ".gguf", "a\nb.gguf", "a\u0000.gguf", "a\u007f.gguf", "a\tb.gguf",
                ModelChoice.RESET, "x".repeat(196) + ".gguf"}) {
            eq("invalid: " + (bad == null ? "null" : bad.replace("\n", "\\n").replace("\u0000", "\\0")), null, ModelChoice.validName(bad));
        }
        eq("valid: exactly MAX_NAME chars", "x".repeat(195) + ".gguf", ModelChoice.validName("x".repeat(195) + ".gguf"));
        eq("headless extra name", "model", Headless.EXTRA_MODEL);

        // ---- the persisted setting ----
        File files = Files.createTempDirectory("basicly-trial").toFile();
        File models = new File(files, "models");
        models.mkdirs();
        eq("no setting file -> null", null, ModelChoice.read(files));
        ModelChoice.write(files, "b.gguf");
        eq("setting written and read", "b.gguf", ModelChoice.read(files));
        eq("setting file content", "b.gguf\n", Text.read(new File(files, ModelChoice.SETTING_FILE)));
        Text.writeAtomic(new File(files, ModelChoice.SETTING_FILE), "../../etc/x.gguf\n");
        eq("setting holding a path is ignored", null, ModelChoice.read(files));
        Text.writeAtomic(new File(files, ModelChoice.SETTING_FILE), "");
        eq("empty setting is ignored", null, ModelChoice.read(files));
        boolean threw = false;
        try { ModelChoice.write(files, "a/b.gguf"); } catch (IOException e) { threw = true; }
        check("write refuses a path", threw);
        ModelChoice.clear(files);
        check("clear removes the file", !new File(files, ModelChoice.SETTING_FILE).exists());
        ModelChoice.clear(files);        // twice: no error

        // ---- ensure: load / no-op / context change / switch / failure ----
        touch(new File(models, def));
        touch(new File(models, "qwen2.5-3b-instruct-q4_k_m.gguf"));
        touch(new File(models, "Qwen3-1.7B-Q8_0.gguf"));
        touch(new File(models, "half.gguf.part"));
        ModelChoice.Slot slot = new ModelChoice.Slot();
        FakeLoader L = new FakeLoader();
        ModelChoice.Outcome o = ModelChoice.ensureChosen(slot, files, models, 8192, L, L.reset());
        eq("cold: the default model, no unload, no reset", List.of("load " + def + " 8192"), L.calls);
        check("cold: loaded, not switched", o.loaded && !o.switched && !o.conversationReset && o.loadMs == 42 && o.previous == null);
        eq("cold: slot", new File(models, def).getPath(), slot.loadedPath());
        L.calls.clear();
        o = ModelChoice.ensureChosen(slot, files, models, 8192, L, L.reset());
        eq("resident: no native call at all", List.of(), L.calls);
        check("resident: not loaded again", !o.loaded && o.loadMs == 0);
        o = ModelChoice.ensureChosen(slot, files, models, 16384, L, L.reset());
        eq("context change, same model: unload, load, conversation kept", List.of("unload", "load " + def + " 16384"), L.calls);
        check("context change is not a switch", o.loaded && !o.switched && !o.conversationReset);

        // ---- select (the model extra, Engine.selectModel's call) ----
        L.calls.clear();
        ModelChoice.Selection s = ModelChoice.select("../models/x.gguf", slot, files, models, 8192, L, L.reset());
        check("select a path: refused", !s.ok() && s.error.startsWith("not a model file name"));
        eq("select a path: no native call, no reset", List.of(), L.calls);
        eq("select a path: setting unchanged", null, ModelChoice.read(files));
        s = ModelChoice.select("missing.gguf", slot, files, models, 8192, L, L.reset());
        check("select a missing model: refused", !s.ok() && s.error.startsWith("no such model"));
        eq("select a missing model: no native call", List.of(), L.calls);
        s = ModelChoice.select("half.gguf.part", slot, files, models, 8192, L, L.reset());
        check("select a partial push: refused", !s.ok());
        s = ModelChoice.select("models", slot, files, models, 8192, L, L.reset());
        check("select a non-gguf name: refused", !s.ok());
        eq("refusals: still the default resident", new File(models, def).getPath(), slot.loadedPath());

        s = ModelChoice.select(" qwen2.5-3b-instruct-q4_k_m.gguf ", slot, files, models, 8192, L, L.reset());
        check("select 3B: ok", s.ok());
        eq("select 3B: unload, then conversation reset, then load (in that order)",
                List.of("unload", "reset", "load qwen2.5-3b-instruct-q4_k_m.gguf 8192"), L.calls);
        check("select 3B: switched from the default", s.outcome.switched && s.outcome.conversationReset && s.outcome.loaded
                && s.outcome.previous.equals(new File(models, def).getPath()));
        eq("select 3B: persisted after the load", "qwen2.5-3b-instruct-q4_k_m.gguf", ModelChoice.read(files));
        eq("select 3B: setting in the result", "qwen2.5-3b-instruct-q4_k_m.gguf", s.setting);
        L.calls.clear();
        s = ModelChoice.select("qwen2.5-3b-instruct-q4_k_m.gguf", slot, files, models, 8192, L, L.reset());
        check("select the resident model again: ok, nothing reloaded", s.ok() && !s.outcome.loaded && !s.outcome.switched);
        eq("select the resident model again: no native call, conversation kept", List.of(), L.calls);

        // the next reply (Engine.ensureLoaded -> ensureChosen) keeps the chosen model
        o = ModelChoice.ensureChosen(slot, files, models, 8192, L, L.reset());
        check("reply after select: still 3B, no reload", !o.loaded && o.name.equals("qwen2.5-3b-instruct-q4_k_m.gguf"));
        // a process restart (fresh slot) loads the persisted choice, not the default
        ModelChoice.Slot fresh = new ModelChoice.Slot();
        FakeLoader L2 = new FakeLoader();
        o = ModelChoice.ensureChosen(fresh, files, models, 8192, L2, L2.reset());
        eq("restart: the persisted choice is loaded", List.of("load qwen2.5-3b-instruct-q4_k_m.gguf 8192"), L2.calls);

        // a model that fails to load: never persisted, nothing resident, the next reply loads the old choice
        L.calls.clear();
        L.failOn = "Qwen3-1.7B-Q8_0.gguf";
        s = ModelChoice.select("Qwen3-1.7B-Q8_0.gguf", slot, files, models, 8192, L, L.reset());
        check("failed load: error reported", !s.ok() && s.error.contains("could not load"));
        eq("failed load: unload, reset, load attempted", List.of("unload", "reset", "load Qwen3-1.7B-Q8_0.gguf 8192"), L.calls);
        eq("failed load: setting unchanged", "qwen2.5-3b-instruct-q4_k_m.gguf", ModelChoice.read(files));
        eq("failed load: setting in the result", "qwen2.5-3b-instruct-q4_k_m.gguf", s.setting);
        eq("failed load: nothing resident", null, slot.loadedPath());
        L.calls.clear();
        o = ModelChoice.ensureChosen(slot, files, models, 8192, L, L.reset());
        eq("after a failed load: the persisted choice loads, no unload of nothing, no second reset",
                List.of("load qwen2.5-3b-instruct-q4_k_m.gguf 8192"), L.calls);
        L.failOn = null;

        // Qwen3 now loads
        L.calls.clear();
        s = ModelChoice.select("Qwen3-1.7B-Q8_0.gguf", slot, files, models, 8192, L, L.reset());
        check("select Qwen3: ok, switched", s.ok() && s.outcome.switched);
        eq("select Qwen3: order", List.of("unload", "reset", "load Qwen3-1.7B-Q8_0.gguf 8192"), L.calls);

        // the chosen file deleted from models/: the reply path falls back to the default (a switch: reset)
        new File(models, "Qwen3-1.7B-Q8_0.gguf").delete();
        L.calls.clear();
        o = ModelChoice.ensureChosen(slot, files, models, 8192, L, L.reset());
        eq("chosen file gone: falls back to the default", List.of("unload", "reset", "load " + def + " 8192"), L.calls);
        touch(new File(models, "Qwen3-1.7B-Q8_0.gguf"));
        ModelChoice.select("Qwen3-1.7B-Q8_0.gguf", slot, files, models, 8192, L, L.reset());

        // back to the default with "default"
        L.calls.clear();
        s = ModelChoice.select("default", slot, files, models, 8192, L, L.reset());
        check("select default: ok, reset flag", s.ok() && s.reset && s.setting == null);
        eq("select default: setting file removed", null, ModelChoice.read(files));
        check("select default: setting file gone", !new File(files, ModelChoice.SETTING_FILE).exists());
        eq("select default: unload, reset, load the default", List.of("unload", "reset", "load " + def + " 8192"), L.calls);
        eq("select default: outcome model", def, s.outcome.name);

        // no models at all
        File empty = Files.createTempDirectory("basicly-trial-empty").toFile();
        File emptyModels = new File(empty, "models");
        emptyModels.mkdirs();
        threw = false;
        try { ModelChoice.ensureChosen(new ModelChoice.Slot(), empty, emptyModels, 8192, L, L.reset()); } catch (IOException e) { threw = e.getMessage().startsWith("no .gguf model"); }
        check("no model: the usual error", threw);
        s = ModelChoice.select("default", new ModelChoice.Slot(), empty, emptyModels, 8192, L, L.reset());
        check("select default with no model: error, no throw", !s.ok() && s.error.startsWith("no .gguf model"));

        // last-model.json for jq (tests/run.sh)
        s = ModelChoice.select("qwen2.5-3b-instruct-q4_k_m.gguf", slot, files, models, 8192, L, L.reset());
        s.atMs = 1234;
        Text.writeAtomic(new File(out, "last-model-ok.json"), s.toJson());
        s = ModelChoice.select("a/\"b\".gguf", slot, files, models, 8192, L, L.reset());
        Text.writeAtomic(new File(out, "last-model-refused.json"), s.toJson());

        // ---- ThinkStrip through Model.stream ----
        eq("think: Qwen3-style block dropped", List.of("S hi", "\n"),
                stream("<th", "ink>", "\nI should answer.", "</thi", "nk>\n\n", "S hi", "\n"));
        eq("think: stripped count", "<think>\nI should answer.</think>\n\n".length(), lastStats.thinkStripped);
        eq("think: tokens still counted", 7, lastStats.genTokens);
        eq("think: none -> unchanged, the first piece is not held", List.of("S a", "\nT b"), stream("S a", "\nT b"));
        eq("think: none -> 0 stripped", 0, lastStats.thinkStripped);
        eq("think: '<' that is not <think> passes", List.of("<b>x"), stream("<", "b>x"));
        eq("think: a reply that is only '<th' is passed on at the end", List.of("<th"), stream("<th"));
        eq("think: mid-reply <think> is text", List.of("S a <think>", " b"), stream("S a <think>", " b"));
        eq("think: leading whitespace before the block", List.of("S x"), stream("\n", " <think>", "</think>", "S x"));
        eq("think: unclosed block -> nothing passes", List.of(), stream("<think>", "never closed"));
        eq("think: unclosed block counted", "<think>never closed".length(), lastStats.thinkStripped);
        eq("think: text right after </think> in the same piece", List.of("S y"), stream("<think>x</think>S y"));
        eq("think: an empty Qwen3 block (non-thinking reply) dropped", List.of("S z"), stream("<think>\n\n</think>\n\n", "S z"));
        Model.Stats st = streamStats(new String[]{"<think>", "</think>", "S a", "\n", "X {}"}, 2);
        check("think: the sink's stop still works after the block", st.stopped && st.stop.equals("sink"));

        // the report fields
        RunReport r = new RunReport();
        r.modelChoice = "Qwen3-1.7B-Q8_0.gguf";
        r.result = new Basicly.Result();
        Model.Stats a = new Model.Stats(); a.thinkingOff = true; a.thinkStripped = 0;
        Model.Stats b = new Model.Stats(); b.thinkingOff = true; b.thinkStripped = 5;
        r.result.roundStats.add(a); r.result.roundStats.add(b);
        String j = r.toJson();
        check("report: model_choice", j.contains("\"model_choice\": \"Qwen3-1.7B-Q8_0.gguf\","));
        check("report: thinking_off", j.contains("\"thinking_off\": true,"));
        check("report: think_stripped summed", j.contains("\"think_stripped\": 5,"));
        Text.writeAtomic(new File(out, "report-trial.json"), j);
        RunReport d = new RunReport();
        String jd = d.toJson();
        check("report default: model_choice null, thinking_off false", jd.contains("\"model_choice\": null,") && jd.contains("\"thinking_off\": false,"));

        System.out.println("ModelTrialTest: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }

    static Model.Stats lastStats;

    static List<String> stream(String... pieces) throws Exception {
        List<String> got = new ArrayList<>();
        lastStats = run(pieces, got, Integer.MAX_VALUE);
        return got;
    }

    static Model.Stats streamStats(String[] pieces, int stopAfter) throws Exception {
        return run(pieces, new ArrayList<>(), stopAfter);
    }

    static Model.Stats run(String[] pieces, List<String> got, int stopAfter) throws Exception {
        Model.Stats st = new Model.Stats();
        int[] i = {0};
        Model.stream(new Model.Tokens() {
            @Override public String next() { return i[0] < pieces.length ? pieces[i[0]++] : null; }
            @Override public int stopReason() { return 1; }
        }, text -> { got.add(text); return got.size() < stopAfter; }, st);
        return st;
    }
}
