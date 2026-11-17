package com.basicly;

import java.util.ArrayList;
import java.util.List;

/**
 * The app's short running conversation: the last few exchanges, each the question and the S/T lines of
 * its answer (no passages, no X/R tool chatter, no G lines). {@link Basicly} sends them as prior chat
 * turns before the current question, trimmed oldest-first to a token budget (Settings.historyTurns /
 * historyTokens and the context size). Questions the pipeline declined, runs that failed or were cancelled,
 * turns the guardian flagged (Result.guardFlagged: STAT guard=1, whatever flagged them: the question, a skipped
 * passage, a withheld line, a denied note), and answers with no S/T line are not kept. Pure Java; thread-safe (the UI thread may reset it while the engine
 * thread reads it). The shell's bin/ask is one-shot and has no conversation.
 */
public final class Conversation {
    /** At most this many exchanges are stored; Basicly sends at most Settings.historyTurns of them. */
    public static final int MAX_STORED = 8;

    public static final class Turn {
        public final String question;
        public final String answer;     // the answer's S and T lines, codes included, each ending in "\n"
        public Turn(String question, String answer) { this.question = question; this.answer = answer; }
        @Override public String toString() { return "Q " + question + " / A " + answer.replace('\n', '|'); }
    }

    private final List<Turn> turns = new ArrayList<>();

    /** The exchange a finished run adds, or null when it adds none (declined, failed, cancelled, flagged by the guardian, no S/T line). */
    public static Turn turnOf(Basicly.Result r) {
        if (r == null || r.declined || r.error != null || r.cancelled || r.guardFlagged) return null;
        StringBuilder a = new StringBuilder();
        for (String l : r.modelLines) if (l.startsWith("S ") || l.startsWith("T ")) a.append(l).append('\n');
        return a.length() == 0 ? null : new Turn(r.question, a.toString());
    }

    /** Adds the run's exchange (see {@link #turnOf}); returns whether one was added. */
    public synchronized boolean add(Basicly.Result r) {
        Turn t = turnOf(r);
        if (t == null) return false;
        turns.add(t);
        while (turns.size() > MAX_STORED) turns.remove(0);
        return true;
    }

    /**
     * One question in this conversation, exactly as the app runs it: {@code b.ask} with the stored exchanges as
     * history, then the run's exchange added (see {@link #add}). {@code added[0]}, when given, says whether it was.
     */
    public Basicly.Result ask(Basicly b, String q, Basicly.Settings s, Basicly.Events ev, boolean[] added) {
        return ask(b, q, s, ev, added, null);
    }

    /** {@link #ask(Basicly, String, Basicly.Settings, Basicly.Events, boolean[])} with a {@link Basicly.Cancel}. */
    public Basicly.Result ask(Basicly b, String q, Basicly.Settings s, Basicly.Events ev, boolean[] added, Basicly.Cancel cancel) {
        Basicly.Result r = b.ask(q, s, ev, turns(), cancel);
        boolean a = add(r);
        if (added != null && added.length > 0) added[0] = a;
        return r;
    }

    public synchronized void reset() { turns.clear(); }

    /** A snapshot, oldest first. */
    public synchronized List<Turn> turns() { return new ArrayList<>(turns); }

    public synchronized int size() { return turns.size(); }

    /** The chat messages for some turns: per turn a user "Question: q" and an assistant message (its answer). */
    public static List<Model.Msg> messages(List<Turn> turns) {
        List<Model.Msg> m = new ArrayList<>();
        for (Turn t : turns) {
            m.add(new Model.Msg("user", "Question: " + t.question));
            m.add(new Model.Msg("assistant", t.answer));
        }
        return m;
    }
}
