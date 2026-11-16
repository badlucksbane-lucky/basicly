package com.basicly;

import java.util.ArrayList;
import java.util.List;

/**
 * Stand-in model for the plain-JVM tests: by default the same canned replies as basicly's
 * tests/mock-model (chosen from the LAST message's content), or a fixed list of replies, one per call.
 * Streams each reply in uneven pieces (so line splitting across pieces is exercised), stops as soon as
 * the sink says so, and records every call.
 */
public class MockModel implements Model {
    public final List<List<Msg>> calls = new ArrayList<>();
    public final List<Options> options = new ArrayList<>();
    public final List<Boolean> stoppedBySink = new ArrayList<>();
    private final List<String> script;
    private int next;

    /** tests/mock-model's behaviour. */
    public MockModel() { this.script = null; }

    /** Reply {@code replies[i]} to the i-th call (the last one repeats). */
    public MockModel(String... replies) { this.script = List.of(replies); }

    /** tests/mock-model, verbatim: case "$last" in "R "*) ... *storage*) ... *badformat*) ... *baddiagram*) ... *) */
    public static String shellMockReply(String last) {
        if (last.startsWith("R ")) return "S Your storage check is done.\nT sources: disk_usage\nG digraph {\nG   phone -> media\nG   phone -> apps\nG }\n";
        if (last.contains("storage")) return "S Checking your storage.\nX {\"tool\":\"disk_usage\",\"path\":\"/\"}\nS this line must never be shown\n";
        if (last.contains("badformat")) return "Hello there\nS ok\n";
        if (last.contains("baddiagram")) return "S Here is a drawing.\nG rm -rf something\n";
        return "S The S code marks a spoken sentence.\nT sources: line-format\n";
    }

    @Override public Stats generate(List<Msg> messages, Options o, Sink sink) {
        calls.add(new ArrayList<>(messages));
        options.add(o);
        String reply = script == null ? shellMockReply(messages.get(messages.size() - 1).content)
                : script.get(Math.min(next++, script.size() - 1));
        Stats st = new Stats();
        int i = 0, k = 0;
        while (i < reply.length()) {
            int len = 1 + (k++ % 5);                 // pieces of 1..5 chars, like tokens
            String piece = reply.substring(i, Math.min(reply.length(), i + len));
            i += piece.length();
            st.genTokens++;
            if (!sink.piece(piece)) { st.stopped = true; break; }
        }
        stoppedBySink.add(st.stopped);
        return st;
    }

    /** A model that must never be run (the decline path). */
    public static final class Never implements Model {
        public int calls;
        @Override public Stats generate(List<Msg> messages, Options o, Sink sink) {
            calls++;
            throw new AssertionError("the model was run but the question should have been declined");
        }
    }
}
