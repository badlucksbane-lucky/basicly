package com.basicly;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * One question's outcome: what the pipeline did (from {@link Basicly.Result}) and what the model cost.
 * Pure Java (no android.*), so it is unit-tested on a plain JVM (tests/run.sh). Serialised to
 * last-run.json and to logcat by {@link Engine}.
 */
public final class RunReport {
    public String source = "";        // "headless" (am start --es prompt), "ui", or "voice" (the mic / voice_test hook)
    public String heard;               // voice: what the recognizer heard (= question); null otherwise
    public String question = "";
    public boolean grammar = true, open, allowConfirm;
    public int maxTokens;
    public double temperature;
    public int contextRequested;       // the n_ctx setting (Headless.nCtx)
    public int contextSize;            // the context the model actually has (0: not loaded in this run)
    public int trainedContext;         // the model's trained context (the upper bound of contextSize)
    public boolean historyAdded;
    public boolean toolGrammar;        // the X line was narrowed to the offered tools
    public boolean diagramFirst;       // M4: Settings.diagramFirst
    public boolean toolFirst;          // round 1 had to call a tool when search found tools but no passage       // this run's exchange was added to the conversation
    public Basicly.Result result;      // null when the run failed before the pipeline started
    public String error;               // null when the run succeeded
    public String modelPath = "";
    public String modelChoice;         // the persisted model choice (ModelChoice; null: none, the default model)
    public long modelBytes;
    public boolean modelLoadedThisRun; // false: the model was already resident from an earlier run
    public long loadMs;                // time spent loading the model in THIS run (0 when already resident)
    public long startedAtMs;
    public long finishedAtMs;
    public String systemInfo = "";
    // speech (S lines through TextToSpeech)
    public boolean muted;              // the mute toggle / --ez mute true
    public volatile String tts = "";   // TTS engine state when the run ended: ok, initialising, unavailable: <why>, muted
    public final List<Utterance> utterances = new ArrayList<>();   // guarded by itself
    public long cancelRequestedAtMs;   // when Stop / the cancel extra arrived (0: never)
    // M4: every diagram this run rendered (or tried to), in order
    public final List<Graphviz.Render> graphics = new ArrayList<>();

    /** One S line handed to TextToSpeech: queued -> speaking -> done | stopped | error (or dropped / muted). */
    public static final class Utterance {
        public final String id, text;
        public final long queuedMs;
        public volatile long startMs, doneMs;
        public volatile String state;
        public Utterance(String id, String text, long queuedMs, String state) {
            this.id = id; this.text = text; this.queuedMs = queuedMs; this.state = state;
        }
    }

    public Utterance utterance(String id) {
        synchronized (utterances) { for (Utterance u : utterances) if (u.id.equals(id)) return u; }
        return null;
    }

    /** True when no utterance is still queued or speaking. */
    public boolean speechSettled() {
        synchronized (utterances) {
            for (Utterance u : utterances) if (u.state.equals("queued") || u.state.equals("speaking")) return false;
        }
        return true;
    }

    /** tokens per second; 0 when no time elapsed or no tokens (never NaN/Infinity). */
    public static double tokPerSec(long tokens, long ms) {
        if (tokens <= 0 || ms <= 0) return 0.0;
        return tokens * 1000.0 / ms;
    }

    private List<Model.Stats> rounds() { return result == null ? new ArrayList<>() : result.roundStats; }
    public int promptTokens() { int n = 0; for (Model.Stats s : rounds()) n += s.promptTokens; return n; }
    public int cachedTokens() { int n = 0; for (Model.Stats s : rounds()) n += s.cachedTokens; return n; }
    public long promptMs() { long n = 0; for (Model.Stats s : rounds()) n += s.promptMs; return n; }
    public int genTokens() { int n = 0; for (Model.Stats s : rounds()) n += s.genTokens; return n; }
    public long genMs() { long n = 0; for (Model.Stats s : rounds()) n += s.genMs; return n; }
    public double promptTokPerSec() { return tokPerSec(promptTokens(), promptMs()); }
    public double genTokPerSec() { return tokPerSec(genTokens(), genMs()); }
    public boolean ok() { return error == null && (result == null || result.error == null); }
    public String errorText() { return error != null ? error : result == null ? null : result.error; }

    /** One human-readable line for logcat and the status bar. */
    public String summary() {
        if (!ok()) return "error: " + errorText();
        if (result != null && result.cancelled) return "cancelled after " + result.rounds + " round(s)";
        if (result != null && result.declined) return "declined (model not run)";
        return String.format(Locale.ROOT,
                "load %d ms | %d round(s) | prompt %d tok (+%d cached) in %d ms (%.2f tok/s) | gen %d tok in %d ms (%.2f tok/s)",
                loadMs, result == null ? 0 : result.rounds, promptTokens(), cachedTokens(), promptMs(), promptTokPerSec(),
                genTokens(), genMs(), genTokPerSec());
    }

    public String toJson() {
        Basicly.Result r = result == null ? new Basicly.Result() : result;
        StringBuilder b = new StringBuilder(1024);
        b.append("{\n");
        field(b, "source", source);
        field(b, "question", question);
        b.append("  \"heard\": ").append(heard == null ? "null" : quote(heard)).append(",\n");
        b.append("  \"settings\": {\"grammar\": ").append(grammar).append(", \"open\": ").append(open)
         .append(", \"allow_confirm\": ").append(allowConfirm).append(", \"max_tokens\": ").append(maxTokens)
         .append(", \"temperature\": ").append(String.format(Locale.ROOT, "%.2f", temperature))
         .append(", \"n_ctx\": ").append(contextRequested).append(", \"tool_grammar\": ").append(toolGrammar)
         .append(", \"tool_first\": ").append(toolFirst).append(", \"diagram_first\": ").append(diagramFirst).append("},\n");
        num(b, "n_ctx", contextSize);
        num(b, "n_ctx_train", trainedContext);
        b.append("  \"history\": [");
        for (int i = 0; i < r.history.size(); i++) {
            Conversation.Turn t = r.history.get(i);
            b.append(i == 0 ? "\n" : ",\n").append("    {\"question\": ").append(quote(t.question))
             .append(", \"answer\": ").append(quote(t.answer)).append('}');
        }
        b.append(r.history.isEmpty() ? "],\n" : "\n  ],\n");
        num(b, "history_available", r.historyAvailable);
        num(b, "history_dropped", r.historyDropped);
        num(b, "history_tokens", r.historyTokens);
        b.append("  \"history_added\": ").append(historyAdded).append(",\n");
        b.append("  \"declined\": ").append(r.declined).append(",\n");
        b.append("  \"guard\": ").append(r.guardFlagged).append(",\n");             // STAT guard=1: the guardian flagged this turn
        b.append("  \"guard_records\": ").append(strings(r.guardRecords)).append(",\n");   // its GUARD log records
        b.append("  \"cancelled\": ").append(r.cancelled).append(",\n");
        num(b, "cancel_requested_at_ms", cancelRequestedAtMs);
        b.append("  \"own_state\": ").append(r.ownState).append(",\n");
        b.append("  \"wants_diagram\": ").append(r.wantsDiagram).append(",\n");
        b.append("  \"diagram_forced\": ").append(r.diagramForced).append(",\n");
        b.append("  \"passages\": ").append(strings(r.passages)).append(",\n");
        b.append("  \"tools_offered\": ").append(strings(r.toolsOffered)).append(",\n");
        b.append("  \"tools_first\": ").append(strings(r.toolsFirst)).append(",\n");
        b.append("  \"lines\": [");
        for (int i = 0; i < r.lines.size(); i++) {
            Basicly.Line l = r.lines.get(i);
            b.append(i == 0 ? "\n" : ",\n").append("    {\"channel\": ").append(quote(l.channel.json))
             .append(", \"text\": ").append(quote(l.text)).append('}');
        }
        b.append(r.lines.isEmpty() ? "],\n" : "\n  ],\n");
        b.append("  \"model_lines\": ").append(strings(r.modelLines)).append(",\n");
        b.append("  \"format_ok\": ").append(r.formatOk()).append(",\n");
        b.append("  \"tool_calls\": [");
        for (int i = 0; i < r.toolCalls.size(); i++) {
            Basicly.ToolCall t = r.toolCalls.get(i);
            b.append(i == 0 ? "" : ", ").append("{\"round\": ").append(t.round).append(", \"call\": ").append(quote(t.json))
             .append(", \"result\": ").append(quote(t.result)).append('}');
        }
        b.append("],\n");
        b.append("  \"confirms\": [");
        for (int i = 0; i < r.confirms.size(); i++) {
            Basicly.ConfirmAsk c = r.confirms.get(i);
            b.append(i == 0 ? "" : ", ").append("{\"tool\": ").append(quote(c.tool)).append(", \"call\": ").append(quote(c.json))
             .append(", \"decision\": ").append(quote(c.decision.name())).append(", \"ms\": ").append(c.ms).append('}');
        }
        b.append("],\n");
        b.append("  \"speech\": {\"muted\": ").append(muted).append(", \"tts\": ").append(quote(tts))
         .append(", \"settled\": ").append(speechSettled()).append(", \"utterances\": [");
        synchronized (utterances) {
            for (int i = 0; i < utterances.size(); i++) {
                Utterance u = utterances.get(i);
                b.append(i == 0 ? "\n" : ",\n").append("    {\"id\": ").append(quote(u.id)).append(", \"text\": ").append(quote(u.text))
                 .append(", \"state\": ").append(quote(u.state)).append(", \"queued_ms\": ").append(u.queuedMs)
                 .append(", \"start_ms\": ").append(u.startMs).append(", \"done_ms\": ").append(u.doneMs).append('}');
            }
            b.append(utterances.isEmpty() ? "]},\n" : "\n  ]},\n");
        }
        b.append("  \"graphics\": [");
        for (int i = 0; i < graphics.size(); i++) b.append(i == 0 ? "\n    " : ",\n    ").append(graphics.get(i).toJson("    "));
        b.append(graphics.isEmpty() ? "],\n" : "\n  ],\n");
        num(b, "rounds", r.rounds);
        num(b, "lines_count", r.nlines);
        num(b, "bad", r.bad);
        num(b, "gfx_bad", r.gfxBad);
        num(b, "secs", r.secs);
        b.append("  \"first_line_secs\": ").append(r.first == null ? "null" : r.first.toString()).append(",\n");
        b.append("  \"replies\": ").append(strings(r.replies)).append(",\n");
        String err = errorText();
        b.append("  \"error\": ").append(err == null ? "null" : quote(err)).append(",\n");
        field(b, "model_path", modelPath);
        num(b, "model_bytes", modelBytes);
        b.append("  \"model_choice\": ").append(modelChoice == null ? "null" : quote(modelChoice)).append(",\n");
        boolean thinkingOff = false;
        int thinkStripped = 0;
        for (Model.Stats s : r.roundStats) { thinkingOff |= s.thinkingOff; thinkStripped += s.thinkStripped; }
        b.append("  \"thinking_off\": ").append(thinkingOff).append(",\n");
        num(b, "think_stripped", thinkStripped);
        b.append("  \"model_loaded_this_run\": ").append(modelLoadedThisRun).append(",\n");
        num(b, "load_ms", loadMs);
        num(b, "prompt_tokens", promptTokens());
        num(b, "cached_tokens", cachedTokens());
        num(b, "prompt_ms", promptMs());
        dec(b, "prompt_tok_s", promptTokPerSec());
        num(b, "gen_tokens", genTokens());
        num(b, "gen_ms", genMs());
        dec(b, "gen_tok_s", genTokPerSec());
        b.append("  \"per_round\": [");
        for (int i = 0; i < r.roundStats.size(); i++) {
            Model.Stats s = r.roundStats.get(i);
            b.append(i == 0 ? "" : ", ").append(String.format(Locale.ROOT,
                    "{\"prompt_tokens\": %d, \"cached_tokens\": %d, \"prompt_ms\": %d, \"gen_tokens\": %d, \"gen_ms\": %d, \"gen_tok_s\": %.2f, \"stopped_at_x\": %b, \"stop\": %s}",
                    s.promptTokens, s.cachedTokens, s.promptMs, s.genTokens, s.genMs, tokPerSec(s.genTokens, s.genMs), s.stopped,
                    quote(s.stop == null ? "" : s.stop)));
        }
        b.append("],\n");
        field(b, "log_file", r.logFile == null ? "" : r.logFile);
        num(b, "started_at_ms", startedAtMs);
        num(b, "finished_at_ms", finishedAtMs);
        b.append("  \"system_info\": ").append(quote(systemInfo)).append("\n}\n");
        return b.toString();
    }

    private static String strings(List<String> l) {
        StringBuilder b = new StringBuilder("[");
        for (int i = 0; i < l.size(); i++) b.append(i == 0 ? "" : ", ").append(quote(l.get(i)));
        return b.append(']').toString();
    }
    private static void field(StringBuilder b, String k, String v) {
        b.append("  \"").append(k).append("\": ").append(quote(v)).append(",\n");
    }
    private static void num(StringBuilder b, String k, long v) {
        b.append("  \"").append(k).append("\": ").append(v).append(",\n");
    }
    private static void dec(StringBuilder b, String k, double v) {
        b.append("  \"").append(k).append("\": ").append(String.format(Locale.ROOT, "%.2f", v)).append(",\n");
    }

    /** JSON string literal (RFC 8259): quotes, backslash and every control char escaped; null -> "". */
    public static String quote(String s) {
        if (s == null) s = "";
        StringBuilder b = new StringBuilder(s.length() + 2).append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                case '\b': b.append("\\b"); break;
                case '\f': b.append("\\f"); break;
                default:
                    if (c < 0x20 || c == 0x2028 || c == 0x2029) b.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    else b.append(c);
            }
        }
        return b.append('"').toString();
    }

    /**
     * Splits {@code s} into pieces of at most {@code max} chars for logcat (which truncates a line at
     * ~4 KB). Never splits a UTF-16 surrogate pair; an empty or null string gives one empty piece.
     */
    public static List<String> chunk(String s, int max) {
        if (max < 2) throw new IllegalArgumentException("max must be >= 2");
        List<String> out = new ArrayList<>();
        if (s == null || s.isEmpty()) { out.add(""); return out; }
        int i = 0;
        while (i < s.length()) {
            int end = Math.min(s.length(), i + max);
            if (end < s.length() && Character.isHighSurrogate(s.charAt(end - 1))) end--;
            out.add(s.substring(i, end));
            i = end;
        }
        return out;
    }
}
