package com.basicly;

import java.util.List;

/**
 * What basicly's pipeline needs from a model: chat messages in, streamed text out. Implemented by the
 * in-process llama.cpp ({@code Engine}) on the phone and by mocks in the plain-JVM tests.
 */
public interface Model {
    final class Msg {
        public final String role;      // "system", "user" or "assistant"
        public final String content;
        public Msg(String role, String content) { this.role = role; this.content = content; }
        @Override public String toString() { return role + ": " + content; }
    }

    /** Per-reply settings (bin/model's request body: grammar, max_tokens, temperature). */
    final class Options {
        public boolean grammar = true;
        public int maxTokens = Basicly.DEFAULT_MAX_TOKENS;
        public double temperature = 0.2;
        /** The app: narrow the grammar's X line to {@link #tools} (see ToolGrammar); false = the static file. */
        public boolean toolGrammar = true;
        /** The tools search offered for this question (ToolGrammar's input); empty = none. */
        public java.util.List<Tools.Tool> tools = new java.util.ArrayList<>();
        /** This reply must be an S line then an X line (ToolGrammar): set for round 1 when search found tools
         *  but no passage (Settings.toolFirst). */
        public boolean requireTool;
        /** The tools a {@link #requireTool} reply may call (the offered tools that explain the question,
         *  Search.first); empty = any of {@link #tools}. */
        public java.util.List<Tools.Tool> firstTools = new java.util.ArrayList<>();
        /** This reply follows a tool result: no X line (ToolGrammar), answer from the R line. Set for rounds
         *  after the first when narrowing is on. */
        public boolean afterTool;
        /** M4: this reply must start with ToolGrammar.DIAGRAM_FIRST_LINE and a DOT block of G lines (ToolGrammar
         *  .requireDiagram): round 1 when the question asks for a diagram (Search.wantsDiagram) and nothing is forced. */
        public boolean requireDiagram;

        /** A copy (the pipeline hands each round its own, so per-round flags are what that round saw). */
        public Options copy() {
            Options c = new Options();
            c.grammar = grammar; c.maxTokens = maxTokens; c.temperature = temperature; c.toolGrammar = toolGrammar;
            c.tools = new java.util.ArrayList<>(tools); c.requireTool = requireTool; c.afterTool = afterTool;
            c.firstTools = new java.util.ArrayList<>(firstTools);
            c.requireDiagram = requireDiagram;
            return c;
        }
    }

    /** Receives the reply as it is generated. Return false to stop generating (an X line, or cancel). */
    interface Sink {
        boolean piece(String text);
        /** Polled before every token (cancel): true = stop now, the reply ends with stop "cancelled". */
        default boolean cancelled() { return false; }
    }

    /** What one reply cost. A mock may leave everything at 0. */
    final class Stats {
        public int promptTokens;        // decoded for this reply
        public int cachedTokens;        // reused from the KV cache (prompt prefix shared with the last reply)
        public long promptMs;
        public int genTokens;
        public long genMs;
        public long loadMs;             // model load time spent inside this call (0 when already resident)
        public boolean stopped;         // the sink asked to stop before the model finished
        /** Characters of a leading {@code <think>...</think>} block dropped before the sink ({@link ThinkStrip}). */
        public int thinkStripped;
        /** The native prompt ended with the empty think block (non-thinking mode for a hybrid thinking model). */
        public boolean thinkingOff;
        /** Why the reply ended: "sink" (stopped by the caller, e.g. at an X line), "cancelled" (Sink.cancelled),
         *  "eog", "max_tokens", or ""
         *  when the model does not say (mocks). ("eog_line_end" was the removed line-end-EOG patch's stop; the
         *  name is kept for reading old reports, the native side no longer produces it.) */
        public String stop = "";

        /** The native InferenceEngineImpl.lastStopReason() code as a {@link #stop} name. */
        public static String stopName(int reason) {
            switch (reason) {
                case 1: return "eog";
                case 2: return "eog_line_end";
                case 3: return "max_tokens";
                default: return "unknown";
            }
        }
    }

    /** A native token stream (Engine's JNI): {@link #next} returns the next piece, or null at the end of the
     *  reply; {@link #stopReason} is InferenceEngineImpl.lastStopReason() (see {@link Stats#stopName}). */
    interface Tokens {
        String next() throws Exception;
        int stopReason();
    }

    /** The removed line-end-EOG patch's lastStopReason() code: the final piece of such a reply was a "\n" the
     *  patch added itself, not a token the model sampled. Kept so an old native library still counts right. */
    int STOP_LINE_END_EOG = 2;

    /**
     * Streams {@code tokens} into {@code sink} until the end of the reply or until the sink returns false,
     * filling {@code st.genTokens}, {@code st.stopped} and {@code st.stop}. {@code genTokens} counts the
     * tokens the model sampled: the final "\n" added on an {@code eog_line_end} stop is not counted.
     */
    static void stream(Tokens tokens, Sink sink, Stats st) throws Exception {
        String piece;
        boolean cancel = false, ended = false;
        ThinkStrip think = new ThinkStrip();
        while (true) {
            if (sink.cancelled()) { st.stopped = true; cancel = true; break; }   // before sampling another token
            if ((piece = tokens.next()) == null) { ended = true; break; }
            st.genTokens++;
            piece = think.feed(piece);
            if (!piece.isEmpty() && !sink.piece(piece)) { st.stopped = true; cancel = sink.cancelled(); break; }
        }
        if (ended) {                     // a reply that was only the start of "<think>" (e.g. "<th"): pass it on
            String rest = think.flush();
            if (!rest.isEmpty() && !sink.piece(rest)) { st.stopped = true; cancel = sink.cancelled(); }
        }
        st.thinkStripped = think.stripped();
        int reason = tokens.stopReason();
        if (reason == STOP_LINE_END_EOG && st.genTokens > 0) st.genTokens--;
        st.stop = cancel ? "cancelled" : st.stopped ? "sink" : Stats.stopName(reason);
    }

    /**
     * Drops a leading {@code <think>...</think>} block, and the whitespace after it, from a reply's pieces, so a
     * hybrid thinking model's reasoning never reaches the line router. Leading whitespace before {@code <think>} is
     * dropped with it. Anything else passes unchanged; text is held back only while the reply so far could still
     * be the start of {@code <think>}. The app puts such models in non-thinking mode in the prompt itself
     * (patches/ai_chat-unthinking-prompt.patch) and the grammar requires an S line first, so this is the
     * last line of defence (e.g. with no_grammar).
     */
    final class ThinkStrip {
        static final String OPEN = "<think>", CLOSE = "</think>";
        private final StringBuilder buf = new StringBuilder();
        private int state;               // 0 reply start, 1 inside the block, 2 skipping whitespace after it, 3 pass
        private int stripped;

        /** The part of {@code piece} to pass on now ("" = nothing yet). */
        public String feed(String piece) {
            if (state == 3) return piece;
            buf.append(piece);
            if (state == 0) {
                int i = 0;
                while (i < buf.length() && Character.isWhitespace(buf.charAt(i))) i++;
                String t = buf.substring(i);
                if (t.startsWith(OPEN)) { stripped += i + OPEN.length(); buf.delete(0, i + OPEN.length()); state = 1; }
                else if (OPEN.startsWith(t)) return "";
                else { state = 3; String out = buf.toString(); buf.setLength(0); return out; }
            }
            if (state == 1) {
                int c = buf.indexOf(CLOSE);
                if (c < 0) return "";
                stripped += c + CLOSE.length();
                buf.delete(0, c + CLOSE.length());
                state = 2;
            }
            int i = 0;                   // state 2
            while (i < buf.length() && Character.isWhitespace(buf.charAt(i))) i++;
            stripped += i;
            buf.delete(0, i);
            if (buf.length() == 0) return "";
            state = 3;
            String out = buf.toString();
            buf.setLength(0);
            return out;
        }

        /** At the end of the reply: text still held back at the reply start (never part of a think block). */
        public String flush() {
            if (state != 0) { if (state == 1) stripped += buf.length(); buf.setLength(0); return ""; }
            String out = buf.toString();
            buf.setLength(0);
            return out;
        }

        public int stripped() { return stripped; }
    }

    /** Generate one assistant reply to {@code messages}, streaming it to {@code sink}. */
    Stats generate(List<Msg> messages, Options options, Sink sink) throws Exception;

    /**
     * How many context tokens {@code messages} take as a prompt (chat template included). Used to trim the
     * conversation history so the prompt plus max tokens fit the context. The in-process model counts with
     * its own tokenizer; this default is a conservative estimate (about 3 characters per token, plus 8 per
     * message for the template's wrapping), used by models that cannot count.
     */
    default int countTokens(List<Msg> messages) throws Exception { return estimateTokens(messages); }

    /** The model's context size in tokens, or 0 when it does not say (then Settings.contextSize is used). */
    default int contextSize() throws Exception { return 0; }

    /** {@link #countTokens}'s default: ceil(chars / 3) + 8 per message. */
    static int estimateTokens(List<Msg> messages) {
        long n = 0;
        for (Msg m : messages) n += (m.content.length() + 2) / 3 + 8;
        return (int) Math.min(Integer.MAX_VALUE, n);
    }
}
