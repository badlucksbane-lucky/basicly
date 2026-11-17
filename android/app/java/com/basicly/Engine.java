package com.basicly;

import android.content.Context;
import android.content.res.AssetManager;
import android.util.Log;

import com.arm.aichat.internal.InferenceEngineImpl;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Process-wide owner of the in-process llama.cpp (upstream's JNI layer, libai-chat.so) and of basicly's
 * pipeline ({@link Basicly}) on the phone. ONE single-thread executor runs every question and every
 * native call (the native side keeps global state), so questions are serialised. Survives Activity
 * re-creation and relaunch (static instance), so a second `am start` reuses the already-loaded model.
 *
 * Data lives in the app's external files dir (/sdcard/Android/data/com.basicly/files/): library/,
 * prompts/prefix.txt, grammar/lines.gbnf (installed from the APK's assets by {@link DataInstaller}),
 * log/, out/, models/, last-run.json, last-voice.json.
 *
 * M3: S lines go to {@link Speaker} (TextToSpeech), battery/disk_usage read {@link DeviceInfo}, changing tools
 * asked from the UI open the confirm dialog ({@link Confirmation} + the Activity's {@link Confirmation.Asker}),
 * and {@link #cancel} stops the running question within one token.
 *
 * M4: G lines go to {@link Graphviz.Sink}: Graphviz runs in the isolated :gv process ({@link GvClient} ->
 * {@link GvService}), the PNG is painted here by {@link CanvasRaster}. The engine thread waits for a layout at
 * most its timeout + {@link GvClient#GRACE_MS}; the UI thread never does.
 */
final class Engine {
    static final String TAG = "basicly";

    interface Listener {
        void onStatus();                 // status / busy / system info changed
        void onText();                   // the transcript grew
        void onDone(RunReport report);
    }

    /** One transcript entry: a question, a routed line, or an error. */
    static final class Entry {
        final String kind;               // "question", "error", or a Basicly.Channel's json name
        final String text;
        Entry(String kind, String text) { this.kind = kind; this.text = text; }
    }

    private static Engine instance;

    static synchronized Engine get(Context ctx) {
        if (instance == null) instance = new Engine(ctx.getApplicationContext());
        return instance;
    }

    private final String nativeLibDir;
    private final File filesDir;
    private final AssetManager assets;
    private final ExecutorService exec = Executors.newSingleThreadExecutor(r -> new Thread(r, "basicly-llama"));
    private final InferenceEngineImpl jni = new InferenceEngineImpl();
    private final AtomicInteger pending = new AtomicInteger();
    private final List<Entry> transcript = new ArrayList<>();
    private final Clock clock = Clock.systemDefaultZone();
    private final Conversation conversation = new Conversation();   // the app's short running conversation

    // touched only on the executor thread
    private boolean nativeReady;
    private final ModelChoice.Slot slot = new ModelChoice.Slot();   // what is resident (ModelChoice: the model extra)
    private int contextSize;             // ... and what the native side actually created
    private int trainedContext;
    private boolean installed;
    private Graphviz.Sink graphics;      // M4: Graphviz in the isolated :gv process (GvClient) + CanvasRaster
    private RunReport current;           // the report being filled by the running question
    private Guard guard;                 // the guardian: the APK's phrase list (DataInstaller.guard), set by ensureInstalled

    private volatile boolean modelReady;
    private volatile Listener listener;
    private volatile String status = "idle";
    private volatile String systemInfo = "";

    // M3
    private final Speaker speaker;
    private final DeviceInfo device;
    private final GvClient gv;                                // M4: the isolated Graphviz process
    private final AtomicLong askSeq = new AtomicLong();       // the last ask queued
    private volatile long cancelUpTo;                         // asks with seq <= this are cancelled
    private volatile boolean muted;                           // the UI's mute toggle
    private volatile Confirmation.Asker asker;                // the Activity's dialog (null: none on screen)
    private volatile RunReport running;                       // the report of the question being run
    private volatile RunReport lastReport;                    // the report last-run.json holds
    private final Object reportLock = new Object();

    /** How long the confirm dialog waits before it counts as Deny. */
    static final long CONFIRM_TIMEOUT_MS = Confirmation.DEFAULT_TIMEOUT_MS;

    private Engine(Context app) {
        this.nativeLibDir = app.getApplicationInfo().nativeLibraryDir;
        this.filesDir = app.getExternalFilesDir(null);
        this.assets = app.getAssets();
        this.device = new DeviceInfo(app);
        this.gv = new GvClient(app);
        this.gv.bind();                                       // start :gv now, so the first diagram need not wait
        this.speaker = new Speaker(app, new Speaker.Listener() {
            @Override public void changed(RunReport r) { speechChanged(r); }
            @Override public void status(String state) {
                if (!state.equals("ok")) {
                    String n = "[speech off: " + state + "; answers are text only]";
                    Log.i(TAG, "notice: " + n);
                    add("notice", n);
                }
                notifyStatus();
            }
        });
    }

    String speechState() { return muted ? "muted" : speaker.state(); }
    boolean muted() { return muted; }

    /** The mute toggle: muting stops what is being spoken now. */
    void setMuted(boolean m) {
        muted = m;
        if (m) speaker.stop("muted");
        Log.i(TAG, "mute " + (m ? "on" : "off"));
        notifyStatus();
    }

    void setAsker(Confirmation.Asker a) { asker = a; }
    void clearAsker(Confirmation.Asker a) { if (asker == a) asker = null; }

    /** Test hooks for TextToSpeech (--es tts_test init_error|retry). */
    void ttsTest(String what) {
        if ("init_error".equals(what)) speaker.simulateInitError();
        else if ("retry".equals(what)) speaker.retry();
    }

    /**
     * Stop: the running question stops within one token (its pending tool round is abandoned, an open confirm
     * dialog closes as Deny), every question queued so far is cancelled too, and speech stops. The engine stays
     * loaded; the next question runs normally. Not queued: takes effect immediately.
     */
    void cancel(String source) {
        cancelUpTo = askSeq.get();
        RunReport r = running;
        if (r != null && r.cancelRequestedAtMs == 0) r.cancelRequestedAtMs = System.currentTimeMillis();
        speaker.stop("cancel");
        Log.i(TAG, "cancel (" + source + "): asks up to #" + cancelUpTo + (r != null ? ", running: " + r.question : ", nothing running"));
        notifyStatus();
    }

    /** A voice event: logcat + files/last-voice.json (the last few events of the latest voice attempt). */
    private final List<String> voiceEvents = new ArrayList<>();
    void voiceEvent(String kind, String detail) {
        Log.i(TAG, "voice " + kind + (detail == null || detail.isEmpty() ? "" : ": " + detail));
        String json;
        synchronized (voiceEvents) {
            if (kind.equals("start") || kind.equals("test_hook") || voiceEvents.size() > 40) voiceEvents.clear();   // one attempt per file
            voiceEvents.add("{\"at_ms\": " + System.currentTimeMillis() + ", \"event\": " + RunReport.quote(kind)
                    + ", \"detail\": " + RunReport.quote(detail) + "}");
            json = "{\n  \"events\": [\n    " + String.join(",\n    ", voiceEvents) + "\n  ]\n}\n";
        }
        try { Text.writeAtomic(new File(filesDir, "last-voice.json"), json); } catch (IOException e) { Log.e(TAG, "cannot write last-voice.json", e); }
    }

    /** A voice-input message for the transcript (permission denied, no recognizer, no match, timeout ...). */
    void noticeVoice(String message) {
        add("notice", "[voice] " + message);
        setStatus("voice: " + message);
    }

    /** Speech of {@code r} changed: when it settles, last-run.json is rewritten with the final speech states. */
    private void speechChanged(RunReport r) {
        if (r.finishedAtMs == 0 || !r.speechSettled()) return;
        synchronized (reportLock) {
            if (r != lastReport) return;          // a newer run owns last-run.json now
            try { Text.writeAtomic(lastRunFile(), r.toJson()); } catch (IOException e) { Log.e(TAG, "cannot rewrite " + lastRunFile(), e); }
        }
        Log.i(TAG, "speech settled for: " + r.question);
    }

    void setListener(Listener l) { listener = l; }
    void clearListener(Listener l) { if (listener == l) listener = null; }
    String status() { return status; }
    String systemInfo() { return systemInfo; }
    boolean busy() { return pending.get() > 0; }
    boolean modelReady() { return modelReady; }
    synchronized List<Entry> transcript() { return new ArrayList<>(transcript); }
    File modelsDir() { return new File(filesDir, "models"); }
    File libraryDir() { return new File(filesDir, "library"); }
    File lastRunFile() { return new File(filesDir, "last-run.json"); }
    File lastModelFile() { return new File(filesDir, "last-model.json"); }

    /**
     * --es model NAME: queue a switch to models/NAME (ordered with the questions): the resident model is unloaded
     * (KV cache with it), the conversation is forgotten, NAME is loaded and then persisted as the choice
     * ({@link ModelChoice#select}). {@code default} goes back to the default model. A name that is not a plain
     * *.gguf name in models/, or a model that fails to load, is reported and never persisted.
     * Outcome in files/last-model.json.
     */
    void selectModel(String extra, String source) {
        pending.incrementAndGet();
        notifyStatus();
        exec.execute(() -> {
            ModelChoice.Selection sel;
            try {
                ensureNative();
                File dir = modelsDir();
                if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("cannot create " + dir);
                int ctx = slot.loadedCtx() > 0 ? slot.loadedCtx() : Headless.DEFAULT_N_CTX;
                sel = ModelChoice.select(extra, slot, filesDir, dir, ctx, loader, this::resetForModelSwitch);
            } catch (Throwable t) {
                Log.e(TAG, "model selection failed", t);
                sel = new ModelChoice.Selection();
                sel.requested = extra;
                sel.error = describe(t);
            }
            sel.atMs = System.currentTimeMillis();
            String msg = sel.ok() ? "model " + sel.outcome.name + (sel.outcome.loaded ? " loaded in " + sel.outcome.loadMs + " ms" : " (already loaded)")
                    + (sel.outcome.switched ? ", switched from " + new File(sel.outcome.previous).getName() + ", conversation reset" : "")
                    : "model not changed: " + sel.error;
            Log.i(TAG, "model selection (" + source + "): " + msg);
            add(sel.ok() ? "notice" : "error", "[" + msg + "]");
            writeQuietly(lastModelFile(), sel.toJson());
            pending.decrementAndGet();
            setStatus(sel.ok() ? "ready | " + msg : msg);
        });
    }

    /** A model switch forgets the conversation (its answers came from the other model). Executor thread. */
    private void resetForModelSwitch() {
        int n = conversation.size();
        conversation.reset();
        Log.i(TAG, "model switch: conversation reset, dropped " + n + " earlier exchange(s)");
    }

    /** The JNI side of ModelChoice: unload, load + context. Executor thread only. */
    private final ModelChoice.Loader loader = new ModelChoice.Loader() {
        @Override public void unload() {
            jni.unload();
            modelReady = false;
        }
        @Override public long load(File f, int ctxRequested) throws IOException {
            String name = f.getName();
            String before = status;
            setStatus("loading model " + name + " ...");
            long t = System.nanoTime();
            if (jni.load(f.getPath()) != 0) throw new IOException("llama could not load " + name);
            trainedContext = jni.trainedContextSize();
            int ctx = Headless.clampToTrained(ctxRequested, trainedContext);
            if (jni.setContextSize(ctx) != 0) throw new IOException("bad context size " + ctx);
            if (jni.prepare() != 0) throw new IOException("llama could not create a context of " + ctx + " for " + name);
            contextSize = jni.contextSize();
            long ms = ms(t);
            modelReady = true;
            setStatus(before);
            Log.i(TAG, "model loaded in " + ms + " ms: " + f.getPath() + ", context " + contextSize
                    + " (requested " + ctxRequested + ", trained " + trainedContext + ")");
            return ms;
        }
    };

    /** Install the data and load the model in the background if nothing is queued and it is not loaded yet. */
    void preloadIfIdle() {
        if (busy() || modelReady) return;
        pending.incrementAndGet();
        exec.execute(() -> {
            String done;
            try {
                ensureInstalled();
                ensureLoaded(new RunReport(), Headless.DEFAULT_N_CTX);
                done = "ready";
            } catch (Throwable t) {
                Log.e(TAG, "preload failed", t);
                done = "error: " + describe(t);
            }
            pending.decrementAndGet();
            setStatus(done);
        });
    }

    /** Queue "forget the conversation history" (ordered with the questions: runs after any queued before it).
     *  Speech stops at once. */
    void newConversation(String source) {
        speaker.stop("new conversation");
        pending.incrementAndGet();
        exec.execute(() -> {
            int n = conversation.size();
            conversation.reset();
            Log.i(TAG, "new conversation (" + source + "), dropped " + n + " earlier exchange(s)");
            add("notice", "[new conversation]");
            pending.decrementAndGet();
            setStatus("ready | new conversation");
        });
    }

    int conversationSize() { return conversation.size(); }

    /** Queue one question through basicly's pipeline (headless rules for changing tools: yes or refused). */
    void ask(String question, Basicly.Settings settings, boolean allowConfirm, String source) {
        ask(question, settings, allowConfirm, source, false, false, null);
    }

    /**
     * Queue one question. {@code dialog}: changing tools open the confirm dialog (questions typed or spoken in
     * the UI); else {@code allowConfirm} (the yes extra) allows them and without it they are refused (CANNOT_ASK).
     * {@code muteRun}: this run is not spoken (the mute extra); the UI toggle mutes every run. {@code heard}: the
     * recognizer's text for a voice question.
     */
    void ask(String question, Basicly.Settings settings, boolean allowConfirm, String source, boolean dialog, boolean muteRun, String heard) {
        long seq = askSeq.incrementAndGet();
        pending.incrementAndGet();
        notifyStatus();
        exec.execute(() -> {
            RunReport r = new RunReport();
            current = r;
            running = r;
            r.source = source;
            r.heard = heard;
            r.question = question;
            r.muted = muteRun || muted;
            Basicly.Cancel cancel = () -> seq <= cancelUpTo;
            r.grammar = settings.grammar;
            r.open = settings.open;
            r.allowConfirm = allowConfirm;
            r.maxTokens = settings.maxTokens;
            r.temperature = settings.temperature;
            r.contextRequested = settings.contextSize;
            r.toolGrammar = settings.toolGrammar;
            r.toolFirst = settings.toolFirst;
            r.diagramFirst = settings.diagramFirst;
            r.startedAtMs = System.currentTimeMillis();
            add("question", question);
            try {
                ensureInstalled();
                r.systemInfo = systemInfo;
                String prefix = Text.read(new File(filesDir, DataInstaller.PREFIX));
                Tools tools = Tools.standard(libraryDir(), clock, device, guard);   // the APK's guardian, every path
                Confirmation dlg = dialog ? new Confirmation(new Confirmation.Asker() {
                    @Override public boolean show(String name, String json, Confirmation.Answer a) {
                        Confirmation.Asker x = asker;
                        if (x == null) return false;
                        setStatus("waiting for your answer: allow " + name + "?");
                        Log.i(TAG, "confirm dialog: " + json);
                        return x.show(name, json, a);
                    }
                    @Override public void dismiss() { Confirmation.Asker x = asker; if (x != null) x.dismiss(); }
                }, CONFIRM_TIMEOUT_MS, cancel) : null;
                Tools.Confirm confirm = dlg != null ? (name, json) -> {
                    Tools.Decision d = dlg.confirm(name, json);
                    Log.i(TAG, "confirm " + name + ": " + d + " (" + dlg.outcome() + ")");
                    return d;
                } : Headless.confirmFor(allowConfirm);
                Basicly b = new Basicly(libraryDir(), new File(filesDir, "log"), tools, prefix, new LlamaModel(settings.contextSize),
                        s -> { Log.i(TAG, "say: " + s); if (!cancel.cancelled()) speaker.say(r, s, r.muted); },
                        graphics,                                  // M4: Graphviz renderer
                        confirm,
                        clock);
                setStatus("searching ...");
                graphics.drain();
                boolean[] added = new boolean[1];
                r.result = conversation.ask(b, question, settings, new Basicly.Events() {
                    @Override public void line(Basicly.Channel ch, String text) { add(ch.json, text); }
                    @Override public void round(int n) { setStatus("generating (round " + n + ") ..."); }
                }, added, cancel);
                r.systemInfo = systemInfo;
                r.historyAdded = added[0];
                r.graphics.addAll(graphics.drain());
            } catch (Throwable t) {
                Log.e(TAG, "ask failed", t);
                r.error = describe(t);
            }
            if (!r.ok()) add("error", r.errorText());
            r.finishedAtMs = System.currentTimeMillis();
            r.tts = r.muted ? "muted" : speaker.state();
            current = null;
            running = null;
            if (r.result != null && r.result.cancelled) {
                speaker.stop("cancelled run");
                Log.i(TAG, "cancelled: " + r.question + " (" + r.result.rounds + " round(s), cancel to stop "
                        + (r.cancelRequestedAtMs > 0 ? (r.finishedAtMs - r.cancelRequestedAtMs) + " ms" : "?") + ")");
            }
            report(r);
            pending.decrementAndGet();
            setStatus(r.ok() ? "ready | " + r.summary() : r.summary());
            Listener l = listener;
            if (l != null) l.onDone(r);
        });
    }

    // ---- M4: diagrams without the model (headless test extras) ----------------------------------------

    File lastDotFile() { return new File(filesDir, "last-dot.json"); }

    /**
     * --es dot "<DOT>": one diagram through the same G-channel path a model's G lines take (Graphics.check,
     * then the Graphviz sink), without the model. Shown in the transcript; report in files/last-dot.json.
     */
    void renderDot(String dot, String source) {
        pending.incrementAndGet();
        notifyStatus();
        exec.execute(() -> {
            String json;
            try {
                ensureInstalled();
                add("question", "[diagram: " + dot.length() + " characters of DOT]");
                setStatus("drawing the diagram ...");
                long t0 = System.nanoTime();
                String refused = Graphics.check(dot);
                Graphviz.Render r;
                if (refused != null) {
                    r = new Graphviz.Render();
                    r.notice = refused;
                    r.bad = true;
                    r.bytes = dot.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
                } else {
                    r = graphics.renderFull(dot);
                }
                long ms = (System.nanoTime() - t0) / 1_000_000L;
                add("graphics", r.notice);
                if (r.detail != null) add("graphics", r.detail);
                Log.i(TAG, "graphics: " + r.notice + (r.detail != null ? " " + r.detail : "") + " (" + ms + " ms)");
                json = "{\n  \"source\": " + RunReport.quote(source) + ",\n  \"dot\": " + RunReport.quote(dot)
                        + ",\n  \"ms\": " + ms + ",\n  \"gv_process\": " + RunReport.quote(gv.describe())
                        + ",\n  \"gv_connects\": " + gv.connects()
                        + ",\n  \"render\": " + r.toJson("  ") + "\n}\n";
                setStatus("ready | " + r.notice);
            } catch (Throwable t) {
                Log.e(TAG, "renderDot failed", t);
                json = "{\n  \"source\": " + RunReport.quote(source) + ",\n  \"error\": " + RunReport.quote(describe(t)) + "\n}\n";
                add("error", describe(t));
                setStatus("error: " + describe(t));
            }
            writeQuietly(lastDotFile(), json);
            pending.decrementAndGet();
            notifyStatus();
        });
    }

    /** --es dot_file NAME (see Headless.dotFileName): the DOT from files/NAME. */
    void renderDotFile(String name) {
        File f = new File(filesDir, name);
        String dot;
        try {
            dot = Text.read(f);
        } catch (IOException e) {
            add("error", "cannot read " + f + ": " + e.getMessage());
            writeQuietly(lastDotFile(), "{\n  \"source\": \"dot_file\",\n  \"error\": " + RunReport.quote("cannot read " + f) + "\n}\n");
            return;
        }
        renderDot(dot, "dot_file:" + name);
    }

    /**
     * --es gv_raw "<DOT>": the DOT straight to the :gv process, NO Java checks in front (to show what the native
     * library itself does with hostile input: file loading off, no HTML parser ...). files/last-gvraw.json.
     */
    void gvRaw(String dot) {
        pending.incrementAndGet();
        exec.execute(() -> {
            Graphviz.Limits l = new Graphviz.Limits();
            Graphviz.Outcome o = gv.layout(dot.getBytes(java.nio.charset.StandardCharsets.UTF_8), l);
            String x = o.xdot == null ? null : new String(o.xdot, java.nio.charset.StandardCharsets.UTF_8);
            Log.i(TAG, "gv_raw: " + o.kind + " in " + o.ms + " ms: " + o.messages.replace('\n', ' '));
            writeQuietly(new File(filesDir, "last-gvraw.json"), "{\n  \"dot\": " + RunReport.quote(dot) + ",\n  \"kind\": " + RunReport.quote(o.kind)
                    + ",\n  \"messages\": " + RunReport.quote(o.messages) + ",\n  \"ms\": " + o.ms
                    + ",\n  \"gv_process\": " + RunReport.quote(gv.describe())
                    + ",\n  \"xdot\": " + (x == null ? "null" : RunReport.quote(x)) + "\n}\n");
            pending.decrementAndGet();
            notifyStatus();
        });
    }

    /**
     * --ei gv_fuzz N [--el gv_seed S]: N malformed / randomised DOT inputs ({@link Graphviz.Fuzz}) straight to the
     * :gv process, one after the other; every one must come back with an outcome within its deadline.
     * files/last-gvfuzz.json (counts per kind, slowest, every non-ok case) + out/fuzz-<seed>.txt (the inputs).
     */
    void gvFuzz(int n, long seed) {
        pending.incrementAndGet();
        exec.execute(() -> {
            Graphviz.Limits l = new Graphviz.Limits();
            Graphviz.Fuzz fz = new Graphviz.Fuzz(seed);
            java.util.Map<String, Integer> kinds = new java.util.TreeMap<>();
            StringBuilder cases = new StringBuilder(), inputs = new StringBuilder();
            long slowest = 0, total = 0;
            int late = 0, crashed = 0;
            String before = gv.describe();
            int connects0 = gv.connects();
            for (int i = 0; i < n; i++) {
                String dot = fz.next();
                setStatus("graphviz fuzz " + (i + 1) + "/" + n + " ...");
                Graphviz.Outcome o = gv.layout(dot.getBytes(java.nio.charset.StandardCharsets.UTF_8), l);
                kinds.merge(o.kind, 1, Integer::sum);
                total += o.ms;
                slowest = Math.max(slowest, o.ms);
                if (o.ms > l.timeoutMs + GvClient.GRACE_MS) late++;
                if (o.kind.equals("crashed") || o.kind.equals("unavailable")) {
                    crashed++;
                    writeQuietly(new File(new File(filesDir, "out"), "fuzz-" + seed + "-" + i + "-" + o.kind + ".dot"), dot);
                    Log.w(TAG, "gv_fuzz " + i + ": " + o.kind + ", input saved as out/fuzz-" + seed + "-" + i + "-" + o.kind + ".dot");
                }
                inputs.append(RunReport.quote(dot)).append('\n');
                if (!o.kind.equals("ok")) {
                    cases.append(cases.length() == 0 ? "\n    " : ",\n    ").append("{\"i\": ").append(i).append(", \"kind\": ").append(RunReport.quote(o.kind))
                         .append(", \"ms\": ").append(o.ms).append(", \"message\": ").append(RunReport.quote(o.firstMessage()))
                         .append(", \"input\": ").append(RunReport.quote(dot.length() > 160 ? dot.substring(0, 160) + "..." : dot)).append('}');
                }
            }
            StringBuilder k = new StringBuilder("{");
            for (java.util.Map.Entry<String, Integer> e : kinds.entrySet()) k.append(k.length() == 1 ? "" : ", ").append(RunReport.quote(e.getKey())).append(": ").append(e.getValue());
            k.append('}');
            String json = "{\n  \"n\": " + n + ",\n  \"seed\": " + seed + ",\n  \"kinds\": " + k
                    + ",\n  \"crashed_or_unavailable\": " + crashed + ",\n  \"late\": " + late
                    + ",\n  \"slowest_ms\": " + slowest + ",\n  \"total_ms\": " + total
                    + ",\n  \"limits\": {\"bytes\": " + l.bytes + ", \"nodes\": " + l.nodes + ", \"edges\": " + l.edges + ", \"label\": " + l.label
                    + ", \"timeout_ms\": " + l.timeoutMs + ", \"memory_mb\": " + l.memoryMb + "}"
                    + ",\n  \"gv_process_before\": " + RunReport.quote(before) + ",\n  \"gv_process_after\": " + RunReport.quote(gv.describe())
                    + ",\n  \"gv_restarts\": " + (gv.connects() - connects0)
                    + ",\n  \"not_ok\": [" + cases + (cases.length() == 0 ? "]" : "\n  ]") + "\n}\n";
            Log.i(TAG, "gv_fuzz: " + n + " inputs, kinds " + k + ", crashed " + crashed + ", late " + late + ", slowest " + slowest + " ms");
            writeQuietly(new File(new File(filesDir, "out"), "fuzz-" + seed + ".txt"), inputs.toString());
            writeQuietly(new File(filesDir, "last-gvfuzz.json"), json);
            pending.decrementAndGet();
            setStatus("ready | graphviz fuzz: " + n + " inputs, " + k);
        });
    }

    private void writeQuietly(File f, String text) {
        try {
            File d = f.getParentFile();
            if (d != null && !d.isDirectory()) d.mkdirs();
            Text.writeAtomic(f, text);
        } catch (IOException e) {
            Log.e(TAG, "cannot write " + f, e);
        }
    }

    /** The JNI-backed {@link Model}; called on the executor thread only (from inside {@link #ask}). */
    private final class LlamaModel implements Model {
        private final int ctx;           // the requested context size (Headless.nCtx)
        LlamaModel(int ctx) { this.ctx = ctx; }

        /** Loads the model if needed (and accounts the load in the running report). */
        private RunReport load() throws IOException {
            RunReport r = current;
            RunReport loadReport = new RunReport();
            ensureLoaded(loadReport, ctx);
            if (r != null) {
                r.modelPath = loadReport.modelPath;
                r.modelBytes = loadReport.modelBytes;
                r.modelChoice = loadReport.modelChoice;
                r.contextSize = contextSize;
                r.trainedContext = trainedContext;
                if (loadReport.modelLoadedThisRun) { r.modelLoadedThisRun = true; r.loadMs += loadReport.loadMs; }
            }
            return loadReport;
        }

        @Override public int contextSize() throws Exception {
            load();
            return contextSize;
        }

        @Override public int countTokens(List<Msg> messages) throws Exception {
            load();
            String[] roles = new String[messages.size()], contents = new String[messages.size()];
            for (int i = 0; i < roles.length; i++) { roles[i] = messages.get(i).role; contents[i] = messages.get(i).content; }
            int n = jni.chatTokenCount(roles, contents);
            if (n < 0) throw new IOException("chatTokenCount failed");
            return n;
        }

        @Override public Stats generate(List<Msg> messages, Options o, Sink sink) throws Exception {
            Stats st = new Stats();
            st.loadMs = load().loadMs;
            String gbnf = o.grammar ? ToolGrammar.forOptions(Text.read(new File(filesDir, DataInstaller.GRAMMAR)), o) : null;
            if (jni.setSampler(gbnf, (float) o.temperature) != 0) throw new IOException("llama.cpp rejected grammar/lines.gbnf");
            String[] roles = new String[messages.size()], contents = new String[messages.size()];
            for (int i = 0; i < roles.length; i++) { roles[i] = messages.get(i).role; contents[i] = messages.get(i).content; }
            long t1 = System.nanoTime();
            int rc = jni.processChat(roles, contents, o.maxTokens);
            if (rc != 0) throw new IOException("processChat failed: " + rc + (rc == 3 ? " (prompt too long for the context)" : ""));
            st.promptMs = ms(t1);
            st.promptTokens = jni.lastPromptTokenCount();
            st.cachedTokens = jni.lastPromptCachedTokens();
            st.thinkingOff = jni.thinkingOff() == 1;
            long t2 = System.nanoTime();
            Model.stream(new Model.Tokens() {
                @Override public String next() { return jni.generateNextToken(); }
                @Override public int stopReason() { return jni.lastStopReason(); }
            }, sink, st);
            st.genMs = ms(t2);
            return st;
        }
    }

    // ---- executor thread only ----

    private void ensureInstalled() throws IOException {
        if (installed) return;
        if (filesDir == null) throw new IOException("no external files dir");
        List<String> wrote = DataInstaller.install(new DataInstaller.Assets() {
            @Override public String[] list(String dir) throws IOException { return assets.list(dir); }
            @Override public InputStream open(String path) throws IOException { return assets.open(path); }
        }, filesDir);
        Log.i(TAG, "data in " + filesDir + ", installed: " + wrote);
        graphics = new Graphviz.Sink(new File(filesDir, "out"), clock, gv, new CanvasRaster(), new Graphviz.Limits());
        guard = DataInstaller.guard(new DataInstaller.Assets() {
            @Override public String[] list(String dir) throws IOException { return assets.list(dir); }
            @Override public InputStream open(String path) throws IOException { return assets.open(path); }
        });
        Log.i(TAG, guard.failed() ? "guardian FAILED (fails closed): " + guard.error : "guardian: the APK's " + Guard.PHRASES + ", limit " + guard.limit);
        installed = true;
    }

    /** Native library + the model, prepared with context {@code ctxRequested} (clamped to the model's trained
     *  context). A different model file or a different requested context reloads it. */
    private void ensureLoaded(RunReport r, int ctxRequested) throws IOException {
        ensureNative();
        File dir = modelsDir();
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("cannot create " + dir);
        r.modelChoice = ModelChoice.read(filesDir);
        ModelChoice.Outcome o = ModelChoice.ensureChosen(slot, filesDir, dir, ctxRequested, loader, this::resetForModelSwitch);
        r.modelPath = o.path;
        r.modelBytes = o.bytes;
        if (o.loaded) {
            r.loadMs = o.loadMs;
            r.modelLoadedThisRun = true;
        }
    }

    private void ensureNative() {
        if (!nativeReady) {
            setStatus("loading native library ...");
            System.loadLibrary(InferenceEngineImpl.LIBRARY);
            jni.init(nativeLibDir);
            systemInfo = jni.systemInfo();
            nativeReady = true;
            Log.i(TAG, "system info: " + systemInfo);
        }
    }

    private void report(RunReport r) {
        String json = r.toJson();
        if (r.result != null) {
            for (Basicly.Line l : r.result.lines) for (String c : RunReport.chunk(l.channel.json + ": " + l.text, 3000)) Log.i(TAG, c);
        }
        Log.i(TAG, "timing: " + r.summary());
        for (String c : RunReport.chunk("last-run.json: " + json, 3000)) Log.i(TAG, c);
        synchronized (reportLock) {
            lastReport = r;
            try {
                Text.writeAtomic(lastRunFile(), r.toJson());       // again under the lock: speech may have moved on
                Log.i(TAG, "wrote " + lastRunFile());
            } catch (IOException e) {
                Log.e(TAG, "cannot write " + lastRunFile(), e);
            }
        }
    }

    // ---- any thread ----

    private void add(String kind, String text) {
        synchronized (this) { transcript.add(new Entry(kind, text)); }
        Listener l = listener;
        if (l != null) l.onText();
    }

    private void setStatus(String s) {
        status = s;
        notifyStatus();
    }

    private void notifyStatus() {
        Listener l = listener;
        if (l != null) l.onStatus();
    }

    private static long ms(long t0) { return (System.nanoTime() - t0) / 1_000_000L; }

    private static String describe(Throwable t) {
        String m = t.getMessage();
        return m == null ? t.getClass().getSimpleName() : m;
    }
}
