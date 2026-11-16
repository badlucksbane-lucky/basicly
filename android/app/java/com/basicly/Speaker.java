package com.basicly;

import android.content.Context;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The S channel's voice: android.speech.tts.TextToSpeech, one process-wide instance. Every S line is queued
 * (QUEUE_ADD) the moment the pipeline routes it, so speech starts while the reply is still streaming and the
 * pipeline never waits for it. Each utterance's queue/start/done is logged under tag basicly ("tts ...") and
 * recorded in its run's RunReport (last-run.json "speech"). Until the engine is initialised lines wait in
 * order; if init fails (or there is no TTS engine) basicly degrades to text only, with a status note.
 */
final class Speaker {
    interface Listener {
        /** An utterance of {@code r} changed state (any thread). */
        void changed(RunReport r);
        /** The engine's state changed: ok, or "unavailable: ..." (any thread). */
        void status(String state);
    }

    private static final String TAG = Engine.TAG;

    private final Context ctx;
    private final Listener listener;
    private final AtomicInteger seq = new AtomicInteger();
    private final Map<String, RunReport> owner = new ConcurrentHashMap<>();
    private final List<String[]> pending = new ArrayList<>();       // {id, text} queued before init finished
    private TextToSpeech tts;
    private volatile String state = "initialising";

    Speaker(Context ctx, Listener listener) {
        this.ctx = ctx.getApplicationContext();
        this.listener = listener;
        Log.i(TAG, "tts init ...");
        try {
            tts = new TextToSpeech(this.ctx, this::onInit);
        } catch (RuntimeException e) {
            Log.e(TAG, "tts: cannot create TextToSpeech", e);
            onInit(TextToSpeech.ERROR);
        }
    }

    String state() { return state; }

    /** Test hook (--es tts_test init_error): the engine failed to initialise, through the real init handler. */
    void simulateInitError() {
        Log.i(TAG, "tts test hook: simulating an init failure");
        if (tts != null) { try { tts.shutdown(); } catch (RuntimeException ignored) {} tts = null; }
        state = "initialising";
        onInit(TextToSpeech.ERROR);
    }

    /** Re-create the engine (after simulateInitError, or to retry a failed init). */
    synchronized void retry() {
        if (state.equals("ok")) return;
        state = "initialising";
        try { tts = new TextToSpeech(ctx, this::onInit); } catch (RuntimeException e) { onInit(TextToSpeech.ERROR); }
    }

    private void onInit(int status) {
        String why = null;
        synchronized (this) {
            if (status == TextToSpeech.SUCCESS && tts != null) {
                int lang = tts.setLanguage(Locale.US);
                if (lang == TextToSpeech.LANG_MISSING_DATA || lang == TextToSpeech.LANG_NOT_SUPPORTED) {
                    why = "unavailable: no English voice (setLanguage " + lang + ")";
                } else {
                    tts.setOnUtteranceProgressListener(new Progress());
                    state = "ok";
                }
            } else {
                why = "unavailable: text-to-speech engine failed to start (status " + status + ")";
            }
            if (why != null) state = why;
        }
        Log.i(TAG, "tts init: " + state + (tts != null && state.equals("ok") ? " (engine " + tts.getDefaultEngine() + ")" : ""));
        List<String[]> flush;
        synchronized (this) { flush = new ArrayList<>(pending); pending.clear(); }
        for (String[] p : flush) {
            if (state.equals("ok")) speakNow(p[0], p[1]);
            else mark(p[0], "text_only", 0);
        }
        listener.status(state);
    }

    /** Queue one S line for {@code r} (never blocks). Muted: recorded as "muted" and not spoken. */
    void say(RunReport r, String text, boolean muted) {
        String id = "u" + seq.incrementAndGet();
        long now = System.currentTimeMillis();
        String st = muted ? "muted" : state.equals("ok") || state.equals("initialising") ? "queued" : "text_only";
        RunReport.Utterance u = new RunReport.Utterance(id, text, now, st);
        synchronized (r.utterances) { r.utterances.add(u); }
        owner.put(id, r);
        Log.i(TAG, "tts " + st + " " + id + ": " + text);
        if (!st.equals("queued")) { listener.changed(r); return; }
        synchronized (this) {
            if (state.equals("initialising")) { pending.add(new String[]{id, text}); return; }
        }
        speakNow(id, text);
    }

    private void speakNow(String id, String text) {
        TextToSpeech t = tts;
        int rc = t == null ? TextToSpeech.ERROR : t.speak(text, TextToSpeech.QUEUE_ADD, null, id);
        if (rc != TextToSpeech.SUCCESS) { Log.w(TAG, "tts speak failed (" + rc + ") " + id); mark(id, "error", System.currentTimeMillis()); }
    }

    /** Stop speaking now and drop everything queued (cancel, New conversation, mute). */
    void stop(String why) {
        List<String[]> dropped;
        synchronized (this) { dropped = new ArrayList<>(pending); pending.clear(); }
        TextToSpeech t = tts;
        if (t != null && state.equals("ok")) t.stop();
        for (String[] p : dropped) mark(p[0], "stopped", System.currentTimeMillis());
        // anything still queued/speaking that the engine will not report as stopped
        for (Map.Entry<String, RunReport> e : owner.entrySet()) {
            RunReport.Utterance u = e.getValue().utterance(e.getKey());
            if (u != null && (u.state.equals("queued") || u.state.equals("speaking"))) mark(e.getKey(), "stopped", System.currentTimeMillis());
        }
        Log.i(TAG, "tts stop (" + why + ")");
    }

    private void mark(String id, String st, long doneMs) {
        RunReport r = owner.get(id);
        if (r == null) return;
        RunReport.Utterance u = r.utterance(id);
        if (u == null) return;
        boolean terminal = !(st.equals("speaking"));
        synchronized (r.utterances) {
            if (u.state.equals("done") || u.state.equals("stopped") || u.state.equals("error") || u.state.equals("text_only")) return;
            u.state = st;
            if (st.equals("speaking")) u.startMs = System.currentTimeMillis();
            if (terminal) u.doneMs = doneMs;
        }
        if (terminal) owner.remove(id);
        listener.changed(r);
    }

    private final class Progress extends UtteranceProgressListener {
        @Override public void onStart(String id) { Log.i(TAG, "tts start " + id); mark(id, "speaking", 0); }
        @Override public void onDone(String id) { Log.i(TAG, "tts done " + id); mark(id, "done", System.currentTimeMillis()); }
        @Override public void onError(String id) { Log.w(TAG, "tts error " + id); mark(id, "error", System.currentTimeMillis()); }
        @Override public void onError(String id, int code) { Log.w(TAG, "tts error " + id + " code " + code); mark(id, "error", System.currentTimeMillis()); }
        @Override public void onStop(String id, boolean interrupted) { Log.i(TAG, "tts stopped " + id + (interrupted ? " (interrupted)" : "")); mark(id, "stopped", System.currentTimeMillis()); }
    }
}
