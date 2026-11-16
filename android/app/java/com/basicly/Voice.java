package com.basicly;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;

/**
 * Voice input: android.speech.SpeechRecognizer, on-device when the phone has it
 * (createOnDeviceSpeechRecognizer, API 31), else the default recognizer with EXTRA_PREFER_OFFLINE. Created and
 * used on the UI thread only (SpeechRecognizer requires it). Every outcome goes through the same handlers
 * ({@link #onPartial}, {@link #onFinal}, {@link #onError(int, boolean, boolean)}, {@link #fail}), which the headless test hook
 * (--es voice_test, {@link VoiceText#parseHook}) also calls.
 */
final class Voice {
    interface Callback {
        void partial(String text);
        /** Final text to ask (marked source voice). */
        void heard(String question);
        /** A message to show; {@code what} = denied, unavailable, or an error name. */
        void failed(String what, String message);
        /** listening / idle */
        void state(String state);
        /** One event for logcat + last-voice.json. */
        void event(String kind, String detail);
    }

    private final Activity act;
    private final Callback cb;
    private SpeechRecognizer rec;
    private boolean onDeviceTried;

    Voice(Activity act, Callback cb) { this.act = act; this.cb = cb; }

    boolean permitted() { return act.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED; }
    boolean available() { return SpeechRecognizer.isRecognitionAvailable(act); }
    boolean onDeviceAvailable() {
        try { return SpeechRecognizer.isOnDeviceRecognitionAvailable(act); } catch (RuntimeException e) { return false; }
    }

    /** A line for logs: permission, recognizer availability. */
    String describe() {
        return "permission " + (permitted() ? "granted" : "not granted") + ", recognizer " + (available() ? "available" : "none")
                + ", on-device " + (onDeviceAvailable() ? "available" : "not available");
    }

    /** Start listening. The caller has already asked for RECORD_AUDIO if it can (the UI); headless cannot. */
    void start() {
        cb.event("start", describe());
        if (!permitted()) { fail("denied", VoiceText.PERMISSION_DENIED); return; }
        if (!available() && !onDeviceAvailable()) { fail("unavailable", VoiceText.NO_RECOGNIZER); return; }
        destroy();
        onDeviceTried = onDeviceAvailable();
        listen(onDeviceTried);
    }

    private void listen(boolean onDevice) {
        try {
            rec = onDevice ? SpeechRecognizer.createOnDeviceSpeechRecognizer(act) : SpeechRecognizer.createSpeechRecognizer(act);
        } catch (RuntimeException e) {
            Log.w(Engine.TAG, "voice: cannot create recognizer", e);
            if (onDevice) { listen(false); return; }
            fail("unavailable", VoiceText.NO_RECOGNIZER);
            return;
        }
        rec.setRecognitionListener(new Listener(onDevice));
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        i.putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true);
        i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US");
        cb.event("listen", onDevice ? "on-device recognizer" : "default recognizer (prefer offline)");
        cb.state("listening");
        rec.startListening(i);
    }

    void stop() {
        if (rec != null) { try { rec.cancel(); } catch (RuntimeException ignored) {} }
        destroy();
        cb.state("idle");
    }

    void destroy() {
        if (rec != null) { try { rec.destroy(); } catch (RuntimeException ignored) {} rec = null; }
    }

    /** The test hook: one simulated recognizer event through the real handlers. */
    void test(VoiceText.Hook h) {
        cb.event("test_hook", h.kind + (h.kind.equals("error") ? ":" + h.code : h.text.isEmpty() ? "" : ":" + h.text));
        switch (h.kind) {
            case "partial": onPartial(h.text); break;
            case "result": { List<String> l = new ArrayList<>(); if (!h.text.isEmpty()) l.add(h.text); onFinal(l); break; }
            case "error": onError(h.code, false, false); break;
            case "unavailable": fail("unavailable", VoiceText.NO_RECOGNIZER); break;
            case "denied": fail("denied", VoiceText.PERMISSION_DENIED); break;
            default: break;
        }
    }

    // ---- the handlers (real listener and test hook) ----

    void onPartial(String text) {
        cb.event("partial", text);
        cb.partial(text);
    }

    void onFinal(List<String> results) {
        String q = VoiceText.question(results);
        destroy();
        cb.state("idle");
        if (q == null) { fail("no_match", VoiceText.NO_MATCH); return; }
        cb.event("heard", q);
        cb.heard(q);
    }

    /**
     * {@code early}: the recognizer failed before it was ready for speech. An on-device recognizer that fails early
     * (no language pack, busy, too many requests, client error) or without its language is replaced by the
     * default recognizer once.
     */
    void onError(int code, boolean onDevice, boolean early) {
        if (onDevice && (early || code == 12 || code == 13 || code == 14 || code == 15)) {
            cb.event("fallback", "on-device recognizer error " + code + " (" + VoiceText.errorName(code) + "), trying the default recognizer");
            destroy();
            listen(false);
            return;
        }
        destroy();
        cb.state("idle");
        fail(VoiceText.errorName(code), VoiceText.error(code));
    }

    void fail(String what, String message) {
        cb.event("failed", what + ": " + message);
        cb.state("idle");
        cb.failed(what, message);
    }

    private final class Listener implements RecognitionListener {
        private final boolean onDevice;
        private boolean ready;
        Listener(boolean onDevice) { this.onDevice = onDevice; }
        @Override public void onReadyForSpeech(Bundle b) { ready = true; cb.event("ready", ""); }
        @Override public void onBeginningOfSpeech() { cb.event("speech_begin", ""); }
        @Override public void onRmsChanged(float v) {}
        @Override public void onBufferReceived(byte[] b) {}
        @Override public void onEndOfSpeech() { cb.event("speech_end", ""); }
        @Override public void onError(int code) {
            cb.event("recognizer_error", code + " " + VoiceText.errorName(code) + (onDevice ? " (on-device" : " (default") + (ready ? ", after ready)" : ", before ready)"));
            Voice.this.onError(code, onDevice, !ready);
        }
        @Override public void onResults(Bundle b) {
            ArrayList<String> l = b == null ? null : b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
            onFinal(l);
        }
        @Override public void onPartialResults(Bundle b) {
            ArrayList<String> l = b == null ? null : b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
            if (l != null && !l.isEmpty() && l.get(0) != null && !l.get(0).isEmpty()) onPartial(l.get(0));
        }
        @Override public void onEvent(int t, Bundle b) {}
    }
}
