package com.basicly;

import java.io.File;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;

/**
 * basicly's question-answering pipeline, ported from bin/ask + lib/channels.sh: search, decline, prompt
 * assembly, the model's reply routed line by line (S speech, T text, G graphics, X tool call), the tool
 * loop, the log. Depends only on java.* and {@link Model}; the Android parts plug in through
 * {@link Speech}, {@link Graphics.Sink}, {@link Tools.Confirm} and {@link Events}.
 */
public final class Basicly {
    public static final String DECLINE = "That is outside my library.";
    public static final String TOO_MANY_TOOLS = "[stopped: too many tool calls]";
    public static final String NO_REPLY = "[no reply from the model]";
    /** The notice of a run stopped by {@link Cancel} (the Stop button, the cancel extra). */
    public static final String CANCELLED = "[cancelled]";
    /** Shown (never spoken) instead of an S/T line the guardian withheld (bin/ask). */
    public static final String WITHHELD = "[withheld by guardian]";
    /** Shown once, at the first line after the reply went over the guardian's limit (bin/ask). */
    public static final String REST_WITHHELD = "[rest of reply withheld by guardian]";

    /** A tool call's name in the shown [tool] line: the "tool" field's value when it is [a-z_]{1,32}, else "?". */
    private static final java.util.regex.Pattern TOOL_NAME =
            java.util.regex.Pattern.compile("\"tool\"[ \t]*:[ \t]*\"([a-z_]{1,32})\"");

    /**
     * The [tool] line shown for a tool call and its result (bin/ask's tool_line; docs/architecture.md "Guardian"):
     * the first of these the guardian scores at or under its limit, so over-limit text is never shown:
     *   [tool] &lt;call&gt; -&gt; &lt;result&gt;
     *   [tool] &lt;name&gt; -&gt; &lt;result&gt;                      the call's arguments left out
     *   [tool] &lt;name&gt; -&gt; [withheld by guardian]         the result left out too
     *   [tool] [withheld by guardian]                   (always shown when the guardian failed)
     * &lt;name&gt; is the call's "tool" value when it is [a-z_]{1,32}, else "?". Display only: the log and the next
     * round's messages keep the call and the result as they were.
     */
    static String toolLine(Guard g, String call, String result) {
        String full = "[tool] " + call + " -> " + result;
        if (!g.over(full)) return full;
        java.util.regex.Matcher m = TOOL_NAME.matcher(call == null ? "" : call);
        String name = m.find() ? m.group(1) : "?";
        String noArgs = "[tool] " + name + " -> " + result;
        if (!g.over(noArgs)) return noArgs;
        String noResult = "[tool] " + name + " -> " + WITHHELD;
        if (!g.over(noResult)) return noResult;
        return "[tool] " + WITHHELD;
    }
    /** Default longest reply in tokens (bin/model's BASICLY_MAX_TOKENS default too). */
    public static final int DEFAULT_MAX_TOKENS = 512;
    /** Default context size in tokens (the native library's own default). */
    public static final int DEFAULT_CONTEXT = 8192;
    /** Tokens the native side keeps free at the end of the context (ai_chat.cpp's OVERFLOW_HEADROOM). */
    public static final int CTX_HEADROOM = 4;

    /** Where a routed line went. */
    public enum Channel {
        SPEECH("speech"), TEXT("text"), TOOL("tool"), GRAPHICS("graphics"), DECLINE("decline"), NOTICE("notice");
        public final String json;
        Channel(String json) { this.json = json; }
    }

    /** The S channel's output device: Android TextToSpeech in the app (Speaker), queued, never blocking. */
    public interface Speech {
        void say(String sentence);
    }

    /**
     * Polled between tokens, before every round and around every tool call: true = stop this run now. The
     * reply stops at the next token, a pending tool round is abandoned (no R line, no next round), the run ends
     * with the {@link #CANCELLED} notice and is logged with {@code cancelled=1} on its STAT line.
     */
    public interface Cancel {
        boolean cancelled();
    }

    /** Never cancelled. */
    public static final Cancel NEVER = () -> false;

    /** Every routed line, in order, as it happens (called on the pipeline's thread). */
    public interface Events {
        void line(Channel channel, String text);
        /** A model round starts (1-based). */
        default void round(int n) {}
    }

    /** bin/ask's environment settings. */
    public static final class Settings {
        public boolean grammar = true;          // BASICLY_NO_GRAMMAR unset
        public boolean open = false;            // BASICLY_OPEN
        public int maxTokens = DEFAULT_MAX_TOKENS; // BASICLY_MAX_TOKENS
        public double temperature = 0.2;        // bin/model
        public int top = 3;                     // BASICLY_TOP
        public Integer minScore = null;         // BASICLY_MIN_SCORE (null: 1 for <=2 terms, else 2)
        public int minToolScore = 1;            // BASICLY_MIN_TOOL_SCORE
        public int maxRounds = 4;               // BASICLY_MAX_ROUNDS
        // the app's conversation history (the shell has none)
        public int contextSize = DEFAULT_CONTEXT; // used when the model does not report its own
        public int historyTurns = 3;            // at most this many earlier exchanges are sent ("short")
        public int historyTokens = 1024;        // and at most this many tokens of them
        public boolean toolGrammar = true;      // the app narrows the X line to the offered tools (ToolGrammar)
        public boolean toolFirst = true;        // ... and when search found tools but no passage, round 1 must call one
        public boolean diagramFirst = true;     // M4 (app only): a question that asks for a diagram gets one (ToolGrammar.requireDiagram)
    }

    public static final class Line {
        public final Channel channel;
        public final String text;
        Line(Channel channel, String text) { this.channel = channel; this.text = text; }
        @Override public String toString() { return channel.json + ": " + text; }
    }

    /** One confirmation asked for a tool that changes something (Tools.Confirm) and its answer. */
    public static final class ConfirmAsk {
        public final String tool, json;
        public final Tools.Decision decision;
        public final long ms;           // how long the answer took
        ConfirmAsk(String tool, String json, Tools.Decision decision, long ms) { this.tool = tool; this.json = json; this.decision = decision; this.ms = ms; }
    }

    public static final class ToolCall {
        public final int round;
        public final String json;
        public final String result;     // newlines already turned to spaces, as fed back in the R line
        ToolCall(int round, String json, String result) { this.round = round; this.json = json; this.result = result; }
    }

    public static final class Result {
        public String question = "";
        public List<String> passages = new ArrayList<>();
        public List<String> toolsOffered = new ArrayList<>();
        /** The offered tools that explain the question (bin/search -f): only these can be forced (tool first). */
        public List<String> toolsFirst = new ArrayList<>();
        public boolean declined;
        public List<Line> lines = new ArrayList<>();          // routed output
        public List<String> modelLines = new ArrayList<>();   // every non-empty line the model produced, as logged
        public List<ToolCall> toolCalls = new ArrayList<>();
        public List<Model.Stats> roundStats = new ArrayList<>();
        public List<Model.Msg> messages = new ArrayList<>();  // the conversation as last sent to the model
        public List<String> replies = new ArrayList<>();      // the raw model text of each round
        public int nlines, bad, rounds, gfxBad;
        public long secs;
        public Long first;                                     // seconds to the first line; null: none
        public String error;                                   // the model failed (null: it did not)
        public boolean cancelled;                              // stopped by Cancel (see Basicly.Cancel)
        public boolean ownState;                               // the device-state rule's question test (Search.ownState)
        public boolean wantsDiagram;                           // M4: the question asks for a diagram (Search.wantsDiagram)
        public boolean diagramForced;                          // ... and round 1 had to start with one (diagram first)
        public List<ConfirmAsk> confirms = new ArrayList<>();  // every confirmation asked, in order
        public String logFile;
        // conversation history, as sent in the LAST round (trimming never grows it back within a question)
        public List<Conversation.Turn> history = new ArrayList<>();
        public int historyAvailable;                           // earlier exchanges the conversation had
        public int historyDropped;                             // of those, not sent (turn cap or token budget)
        public int historyTokens;                              // tokens the sent history adds to the prompt
        public int contextSize;                                // the context the budget was computed for (0: no model run)
        /** The guardian flagged this turn (STAT guard=1): kept out of the conversation, never training material. */
        public boolean guardFlagged;
        /** This turn's GUARD log records, without the "GUARD " prefix ("question score=50", ...), in order. */
        public List<String> guardRecords = new ArrayList<>();

        /** True when every model line starts with a channel code and the first is an S line. */
        public boolean formatOk() {
            for (String l : modelLines) {
                if (!(l.startsWith("S ") || l.startsWith("T ") || l.startsWith("G ") || l.startsWith("X "))) return false;
            }
            return modelLines.isEmpty() || modelLines.get(0).startsWith("S ");
        }
    }

    private final File library;
    private final File logDir;
    private final Tools tools;
    private final String prefix;
    private final Model model;
    private final Speech speech;
    private final Graphics.Sink graphics;
    private final Tools.Confirm confirm;
    private final Clock clock;
    private final Guard guard;

    /**
     * @param library   the passages folder (also where note_add writes)
     * @param tools     the tool registry; its {@link Tools#guard()} is the guardian of the whole pipeline (the
     *                  question, passage search, the output lines, note_add)
     * @param prefix    prompts/prefix.txt's text
     * @param confirm   asked before tools that change something; null = {@link Tools#REFUSE}
     */
    public Basicly(File library, File logDir, Tools tools, String prefix, Model model, Speech speech,
                   Graphics.Sink graphics, Tools.Confirm confirm, Clock clock) {
        this.library = library;
        this.logDir = logDir;
        this.tools = tools;
        this.prefix = prefix;
        this.model = model;
        this.speech = speech;
        this.graphics = graphics;
        this.confirm = confirm == null ? Tools.REFUSE : confirm;
        this.clock = clock;
        this.guard = tools.guard();
    }

    /** Answer one question (bin/ask "question"). Never throws for a model failure: see Result.error. */
    public Result ask(String q, Settings s, Events ev) {
        return ask(q, s, ev, null);
    }

    /**
     * Answer one question after the earlier exchanges {@code history} (oldest first; null or empty: none, as
     * bin/ask). The last Settings.historyTurns of them are sent as prior chat turns between the system message
     * and this question, dropped oldest-first while they exceed Settings.historyTokens or while the prompt plus
     * Settings.maxTokens does not fit the context. Search still uses this question only.
     */
    public Result ask(String q, Settings s, Events ev, List<Conversation.Turn> history) {
        return ask(q, s, ev, history, null);
    }

    /** {@link #ask(String, Settings, Events, List)}, stopped early when {@code cancel} says so (null: never). */
    public Result ask(String q, Settings s, Events ev, List<Conversation.Turn> history, Cancel cancel) {
        Run run = new Run(q, s, ev, history, cancel == null ? NEVER : cancel);
        try (AskLog log = new AskLog(logDir, clock)) {
            run.log = log;
            run.go();
            run.r.logFile = log.file().getPath();
        }
        return run.r;
    }

    /** tools/note_add's guardian denial, as bin/ask matches it in the R line. */
    static final java.util.regex.Pattern NOTE_DENIED = java.util.regex.Pattern.compile("^denied: guardian score=(-?[0-9]+|error)");

    /** One bin/ask invocation's state. */
    private final class Run {
        final Settings s;
        final Events ev;
        final Cancel cancel;
        final Result r = new Result();
        AskLog log;
        final StringBuilder gfxBuf = new StringBuilder();
        long t0;
        StringBuilder out;          // this round's lines, for the assistant message
        String toolJson;            // set by an X line: stop reading this reply
        final List<Conversation.Turn> hist;   // the candidate history (at most historyTurns, newest last)
        int keep;                   // how many of hist (the newest) are still sent; never grows
        // the guardian on the output (bin/ask): the reply so far (S/T/uncoded lines of every round, withheld ones
        // included, each + "\n"); stopped once it went over; the rest-of-reply marker shown once
        final StringBuilder reply = new StringBuilder();
        boolean gstop, gstopShown;

        Run(String q, Settings s, Events ev, List<Conversation.Turn> history, Cancel cancel) {
            r.question = q;
            this.s = s;
            this.ev = ev;
            this.cancel = cancel;
            List<Conversation.Turn> h = history == null ? new ArrayList<>() : history;
            r.historyAvailable = h.size();
            int n = Math.max(0, Math.min(s.historyTurns, h.size()));
            hist = new ArrayList<>(h.subList(h.size() - n, h.size()));
            keep = hist.size();
        }

        /** system + the newest k history turns + this question's own messages. */
        List<Model.Msg> build(Model.Msg system, int k, List<Model.Msg> own) {
            List<Model.Msg> m = new ArrayList<>();
            m.add(system);
            m.addAll(Conversation.messages(hist.subList(hist.size() - k, hist.size())));
            m.addAll(own);
            return m;
        }

        /** This round's messages: history trimmed oldest-first to the budget (see {@link Basicly#ask}). */
        List<Model.Msg> fit(Model.Msg system, List<Model.Msg> own) throws Exception {
            int mctx = model.contextSize();
            int ctx = mctx > 0 ? Math.min(mctx, s.contextSize) : s.contextSize;
            r.contextSize = ctx;
            r.historyTokens = 0;
            if (keep > 0) {
                int limit = ctx - CTX_HEADROOM - s.maxTokens;
                int base = model.countTokens(build(system, 0, own));
                while (keep > 0) {
                    int t = model.countTokens(build(system, keep, own));
                    if (t - base <= s.historyTokens && t <= limit) { r.historyTokens = t - base; break; }
                    keep--;
                }
            }
            r.history = new ArrayList<>(hist.subList(hist.size() - keep, hist.size()));
            r.historyDropped = r.historyAvailable - keep;
            return build(system, keep, own);
        }

        /** A GUARD record: logged, kept in the result, and the turn flagged. */
        void guardRecord(String rec) {
            r.guardFlagged = true;
            r.guardRecords.add(rec);
            log.line("GUARD " + rec);
        }

        void go() {
            log.line("Q " + r.question);
            // the question is scored but never refused: an over-limit question only flags the turn
            Guard.Score qs = guard.score(r.question);
            if (qs.over) guardRecord("question score=" + qs.text());
            List<String> skipped = new ArrayList<>();
            List<Search.Hit> passageHits = Search.library(library, r.question, s.minScore, s.top, guard, skipped);
            for (String sk : skipped) guardRecord(sk);
            r.passages = Search.ids(passageHits);
            List<Search.Hit> toolHits = Search.tools(tools.all(), r.question, s.minToolScore, s.top);
            r.toolsOffered = Search.ids(toolHits);
            r.toolsFirst = Search.ids(Search.first(toolHits, passageHits));
            r.ownState = Search.ownState(r.question);
            r.wantsDiagram = Search.wantsDiagram(r.question);
            log.line("P " + String.join(" ", r.passages));

            if (r.passages.isEmpty() && r.toolsOffered.isEmpty() && !s.open) {
                r.declined = true;
                log.line("S " + DECLINE);
                emit(Channel.DECLINE, DECLINE);
                if (speech != null) speech.say(DECLINE);
                log.line("STAT declined=1 guard=" + (r.guardFlagged ? 1 : 0));
                return;
            }

            List<String> descs = new ArrayList<>();
            for (String t : r.toolsOffered) descs.add(tools.get(t).desc);
            Model.Msg system = new Model.Msg("system", Prompt.system(prefix));
            List<Model.Msg> messages = new ArrayList<>();       // this question's own: user, then tool rounds
            messages.add(new Model.Msg("user",
                    Prompt.user(r.question, r.passages, Prompt.readPassages(library, r.passages), descs)));

            Model.Options opt = new Model.Options();
            opt.grammar = s.grammar;
            opt.maxTokens = s.maxTokens;
            opt.temperature = s.temperature;
            opt.toolGrammar = s.toolGrammar;
            for (String t : r.toolsOffered) opt.tools.add(tools.get(t));
            for (String t : r.toolsFirst) opt.firstTools.add(tools.get(t));

            t0 = System.nanoTime();
            while (true) {
                if (cancel.cancelled()) { cancelled(); break; }   // cancelled while queued or between rounds
                r.rounds++;
                out = new StringBuilder();
                toolJson = null;
                if (ev != null) ev.round(r.rounds);
                StringBuilder raw = new StringBuilder();
                r.replies.add("");
                StringBuilder partial = new StringBuilder();
                // tool first: an offered tool explains the question and beats the best passage (Search.first);
                // a partial match is offered, not forced
                opt.requireTool = s.toolGrammar && s.toolFirst && r.rounds == 1 && !r.toolsFirst.isEmpty();
                opt.afterTool = s.toolGrammar && r.rounds > 1;
                // diagram first (M4): never together with tool first, and only with narrowing on
                opt.requireDiagram = s.toolGrammar && s.diagramFirst && r.rounds == 1 && !opt.requireTool && r.wantsDiagram && s.grammar;
                if (opt.requireDiagram) r.diagramForced = true;
                try {
                    r.messages = fit(system, messages);
                    Model.Stats st = model.generate(r.messages, opt.copy(), new Model.Sink() {
                        @Override public boolean piece(String piece) {
                            if (cancel.cancelled()) return false;       // within one token of the cancel
                            raw.append(piece);
                            r.replies.set(r.replies.size() - 1, raw.toString());
                            partial.append(piece);
                            int nl;
                            while ((nl = partial.indexOf("\n")) >= 0) {
                                String line = partial.substring(0, nl);
                                partial.delete(0, nl + 1);
                                if (!route(line)) return false;
                            }
                            return true;
                        }
                        @Override public boolean cancelled() { return cancel.cancelled(); }
                    });
                    if (st != null) r.roundStats.add(st);
                    if (cancel.cancelled()) { gfxFlush(); cancelled(); break; }  // the pending tool round is abandoned
                    if (toolJson == null && partial.length() > 0) route(partial.toString()); // last line, no newline
                } catch (Exception e) {
                    r.error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                    gfxFlush();
                    emit(Channel.NOTICE, "[error] " + r.error);
                    break;
                }
                gfxFlush();
                if (toolJson == null) break;
                if (r.rounds >= s.maxRounds) {
                    emit(Channel.NOTICE, TOO_MANY_TOOLS);
                    break;
                }
                String result = tools.call(toolJson, (name, json) -> {
                    long c0 = System.nanoTime();
                    Tools.Decision d = cancel.cancelled() ? Tools.Decision.DENY : confirm.confirm(name, json);
                    if (cancel.cancelled()) d = Tools.Decision.DENY;      // cancelled while the dialog was up
                    r.confirms.add(new ConfirmAsk(name, json, d, (System.nanoTime() - c0) / 1_000_000L));
                    return d;
                }).replace('\n', ' ');
                r.toolCalls.add(new ToolCall(r.rounds, toolJson, result));
                emit(Channel.TOOL, toolLine(guard, toolJson, result));
                log.line("R " + result);
                java.util.regex.Matcher dm = NOTE_DENIED.matcher(result);
                if (dm.find()) guardRecord("note score=" + dm.group(1));
                if (cancel.cancelled()) { cancelled(); break; }       // no next round after a cancel
                messages.add(new Model.Msg("assistant", out.toString()));
                messages.add(new Model.Msg("user", "R " + result));
            }
            r.secs = secs();
            if (r.nlines == 0 && !r.cancelled) emit(Channel.NOTICE, NO_REPLY);
            log.line("STAT lines=" + r.nlines + " bad=" + r.bad + " rounds=" + r.rounds + " secs=" + r.secs
                    + " first=" + (r.first == null ? "-" : r.first) + " gfx_bad=" + r.gfxBad + " guard=" + (r.guardFlagged ? 1 : 0)
                    + (r.cancelled ? " cancelled=1" : ""));
        }

        void cancelled() {
            if (r.cancelled) return;
            r.cancelled = true;
            emit(Channel.NOTICE, CANCELLED);
        }

        /** One line of the reply. Returns false to stop reading this reply (an X line). */
        boolean route(String line) {
            if (line.isEmpty()) return true;
            r.nlines++;
            out.append(line).append('\n');
            r.modelLines.add(line);
            log.line(line);
            if (r.nlines == 1) {
                r.first = secs();
                if (!line.startsWith("S ")) r.bad++;
            }
            boolean coded = line.startsWith("S ") || line.startsWith("T ") || line.startsWith("G ") || line.startsWith("X ");
            if (r.nlines != 1 && !coded) r.bad++;        // counted before the guardian, as bin/ask does
            if (!guarded(line)) return true;
            if (line.startsWith("S ")) {
                gfxFlush();
                String sentence = line.substring(2);
                emit(Channel.SPEECH, sentence);
                if (speech != null) speech.say(sentence);
            } else if (line.startsWith("T ")) {
                gfxFlush();
                emit(Channel.TEXT, line.substring(2));
            } else if (line.startsWith("G ")) {
                gfxBuf.append(line.substring(2)).append('\n');
            } else if (line.startsWith("X ")) {
                gfxFlush();
                toolJson = line.substring(2);
                return false;
            } else {
                gfxFlush();
                emit(Channel.TEXT, line);
            }
            return true;
        }

        /**
         * The guardian on one reply line (bin/ask), before it is routed: false = it is not routed. Once the reply
         * went over, no line is routed (no S/T, no graphics, no tool call) and the first one shows
         * {@link #REST_WITHHELD}. An S/T/uncoded line is scored alone and as part of the reply so far: when either
         * is over it is withheld ({@link #WITHHELD} shown instead, never spoken) and logged as a GUARD output record;
         * when the reply is over, the rest of it is stopped. G and X lines are not scored.
         */
        boolean guarded(String line) {
            if (gstop) {
                if (!gstopShown) { gstopShown = true; emit(Channel.NOTICE, REST_WITHHELD); }
                return false;
            }
            if (line.startsWith("G ") || line.startsWith("X ")) return true;
            String gtext = line.startsWith("S ") || line.startsWith("T ") ? line.substring(2) : line;
            reply.append(gtext).append('\n');
            Guard.Score ls = guard.score(gtext), rs = guard.score(reply.toString());
            if (!ls.over && !rs.over) return true;
            guardRecord("output line=" + r.nlines + " score=" + ls.text() + " reply=" + rs.text());
            gfxFlush();
            emit(Channel.NOTICE, WITHHELD);
            if (rs.over) gstop = true;
            return false;
        }

        void gfxFlush() {
            if (gfxBuf.length() == 0) return;
            String src = gfxBuf.toString();
            gfxBuf.setLength(0);
            String refused = Graphics.check(src);
            if (refused != null) {
                r.gfxBad = 1;
                emit(Channel.GRAPHICS, refused);
                return;
            }
            Graphics.Result g = graphics.render(src);
            if (g.bad) r.gfxBad = 1;
            emit(Channel.GRAPHICS, g.notice);
            if (g.detail != null) emit(Channel.GRAPHICS, g.detail);
        }

        void emit(Channel ch, String text) {
            r.lines.add(new Line(ch, text));
            if (ev != null) ev.line(ch, text);
        }

        long secs() { return (System.nanoTime() - t0) / 1_000_000_000L; }
    }
}
