package com.basicly;

/**
 * Voice input's pure logic (unit-tested on a plain JVM): the messages shown for each outcome of
 * android.speech.SpeechRecognizer and the headless test hook. The Android side (Voice.java) calls these
 * from its RecognitionListener, so the test hook drives exactly the same handlers.
 */
public final class VoiceText {
    private VoiceText() {}

    public static final String PERMISSION_DENIED = "microphone permission denied: allow it in Settings > Apps > basicly > Permissions";
    public static final String NO_RECOGNIZER = "no speech recognizer on this phone: type the question instead";
    public static final String NO_MATCH = "did not catch that: try again";
    public static final String SPEECH_TIMEOUT = "heard nothing (timeout): tap the mic and speak";
    public static final String NETWORK_TIMEOUT = "speech recognition timed out (network)";
    public static final String NETWORK = "speech recognition needs the network and it failed";
    public static final String BUSY = "the speech recognizer is busy: try again";
    public static final String AUDIO = "could not record audio";
    public static final String LANGUAGE = "speech recognition is not available for this language";

    /**
     * The message for SpeechRecognizer.onError's code. The codes are android.speech.SpeechRecognizer's ERROR_*
     * constants (stable API values): 1 NETWORK_TIMEOUT, 2 NETWORK, 3 AUDIO, 4 SERVER, 5 CLIENT, 6 SPEECH_TIMEOUT,
     * 7 NO_MATCH, 8 RECOGNIZER_BUSY, 9 INSUFFICIENT_PERMISSIONS, 10 TOO_MANY_REQUESTS, 11 SERVER_DISCONNECTED,
     * 12 LANGUAGE_NOT_SUPPORTED, 13 LANGUAGE_UNAVAILABLE, 14 CANNOT_CHECK_SUPPORT, 15 CANNOT_LISTEN_TO_DOWNLOAD_EVENTS.
     */
    public static String error(int code) {
        switch (code) {
            case 1: return NETWORK_TIMEOUT;
            case 2: case 4: case 10: case 11: return NETWORK;
            case 3: return AUDIO;
            case 6: return SPEECH_TIMEOUT;
            case 7: return NO_MATCH;
            case 8: return BUSY;
            case 9: return PERMISSION_DENIED;
            case 12: case 13: case 14: case 15: return LANGUAGE;
            default: return "speech recognition failed (error " + code + ")";   // 5 CLIENT and unknown codes
        }
    }

    /** The short name of an error code, for last-voice.json and logcat. */
    public static String errorName(int code) {
        switch (code) {
            case 1: return "network_timeout";
            case 2: return "network";
            case 3: return "audio";
            case 4: return "server";
            case 5: return "client";
            case 6: return "speech_timeout";
            case 7: return "no_match";
            case 8: return "busy";
            case 9: return "insufficient_permissions";
            case 10: return "too_many_requests";
            case 11: return "server_disconnected";
            case 12: return "language_not_supported";
            case 13: return "language_unavailable";
            case 14: return "cannot_check_support";
            case 15: return "cannot_listen_to_download_events";
            default: return "error_" + code;
        }
    }

    /** The question to ask from the recognizer's final results (best first); null when there is none. */
    public static String question(java.util.List<String> results) {
        if (results == null) return null;
        for (String r : results) {
            String q = Headless.promptFrom(r);
            if (q != null) return q;
        }
        return null;
    }

    /**
     * The headless test hook ({@code --es voice_test <event>}), one simulated recognizer event:
     * {@code partial:<text>}, {@code result:<text>} (final; empty text = no match), {@code error:<code>},
     * {@code unavailable} (no recognizer) or {@code denied} (no permission). Null when the hook is malformed.
     */
    public static final class Hook {
        public final String kind;      // partial result error unavailable denied
        public final String text;      // partial/result text
        public final int code;         // error code
        Hook(String kind, String text, int code) { this.kind = kind; this.text = text; this.code = code; }
    }

    public static Hook parseHook(String s) {
        if (s == null) return null;
        String t = s.trim();
        if (t.equals("unavailable") || t.equals("denied")) return new Hook(t, "", 0);
        int c = t.indexOf(':');
        if (c < 0) return null;
        String k = t.substring(0, c), v = t.substring(c + 1);
        switch (k) {
            case "partial": case "result": return new Hook(k, v, 0);
            case "error":
                try { return new Hook(k, "", Integer.parseInt(v.trim())); } catch (NumberFormatException e) { return null; }
            default: return null;
        }
    }
}
