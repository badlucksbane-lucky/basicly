package com.basicly;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Keyword search, a line-for-line port of basicly's {@code bin/search} (awk): passages in the library
 * folder ({@code *.txt}, header up to the first blank line, {@code source: model} skipped) or tools
 * (their {@code # desc:} and {@code # words:} lines). Score = how many distinct query terms appear as
 * whole words; sorted score desc, then id asc; top N. Passages the guardian scores over its limit are
 * skipped ({@link Guard}). Pure Java; parity with the shell is tested in
 * tests/run.sh over the same files.
 */
public final class Search {
    /** bin/search's stop words, verbatim. */
    public static final String STOP_WORDS =
            "the and for are was were with that this from have has had not but you your what which who how why when where does did can could should would will its into about than then them they there their our out any all one use used get";
    private static final Set<String> STOP = new HashSet<>(Arrays.asList(STOP_WORDS.split(" ")));

    public static final class Hit {
        public final int score;
        public final String id;
        /** Tools only: this tool explains the question well enough to be forced (tool first, bin/search -f). */
        public final boolean first;
        public Hit(int score, String id) { this(score, id, false); }
        public Hit(int score, String id, boolean first) { this.score = score; this.id = id; this.first = first; }
        /** bin/search's output line: score TAB id. */
        @Override public String toString() { return score + "\t" + id; }
    }

    private Search() {}

    /** awk's tolower then gsub(/[^a-z0-9]+/, " "). Lower-casing is ASCII-only. */
    static String normalize(String s) {
        StringBuilder b = new StringBuilder(s.length());
        boolean inRun = false;                      // each run of non-alphanumerics becomes ONE space
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 'A' && c <= 'Z') c = (char) (c + 32);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) {
                b.append(c);
                inRun = false;
            } else if (!inRun) {
                b.append(' ');
                inRun = true;
            }
        }
        return b.toString();
    }

    private static String lower(String s) {
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            b.append(c >= 'A' && c <= 'Z' ? (char) (c + 32) : c);
        }
        return b.toString();
    }

    /** The query's terms: longer than 2 chars, not a stop word, de-duplicated, in order. */
    public static List<String> terms(String query) {
        LinkedHashSet<String> t = new LinkedHashSet<>();
        for (String w : normalize(query == null ? "" : query).split(" ")) {
            if (w.length() > 2 && !STOP.contains(w)) t.add(w);
        }
        return new ArrayList<>(t);
    }

    /** bin/search's default minimum score: 1 for one or two terms, else 2. */
    public static int defaultMin(int nterms) { return nterms <= 2 ? 1 : 2; }

    static int score(List<String> terms, String body) {
        String b = " " + body + " ";
        int n = 0;
        for (String t : terms) if (b.contains(" " + t + " ")) n++;
        return n;
    }

    /**
     * Search {@code dir}/*.txt. {@code min} null = the default for the query; {@code top} = BASICLY_TOP.
     * Unreadable files are skipped. A passage whose body the guardian scores over its limit is skipped too
     * (bin/search: in every mode, so the passage comparison of {@link #first} never sees it); if the guardian
     * failed, no passage is returned. Each passage skipped this way that matched the question (score &gt;= the
     * minimum) is added to {@code skipped} (when not null) as {@code passage-skipped id=<id> score=<n|error>},
     * in file-name order: bin/search's BASICLY_GUARD_REPORT lines, logged by {@link Basicly} as GUARD records.
     * {@code guard} must not be null: there is no unguarded passage search.
     */
    public static List<Hit> library(File dir, String query, Integer min, int top, Guard guard, List<String> skipped) {
        if (guard == null) throw new IllegalArgumentException("no guardian");
        List<String> terms = terms(query);
        List<Hit> hits = new ArrayList<>();
        if (terms.isEmpty() || dir == null) return hits;
        int m = min != null ? min : defaultMin(terms.size());
        File[] files = dir.listFiles();
        if (files == null) return hits;
        Arrays.sort(files, (a, b) -> a.getName().compareTo(b.getName()));
        for (File f : files) {
            String name = f.getName();
            // the shell's glob: *.txt, no dot-files, and awk skips directories
            if (!name.endsWith(".txt") || name.startsWith(".") || !f.isFile()) continue;
            String text;
            try { text = Text.read(f); } catch (IOException e) { continue; }
            String id = name.substring(0, name.length() - 4);
            StringBuilder body = new StringBuilder();
            Integer s = passageScore(terms, text, body);
            if (s == null || s < m) continue;
            Guard.Score g = guard.score(body.toString());
            if (g.over) {
                if (skipped != null) skipped.add("passage-skipped id=" + id + " score=" + g.text());
                continue;
            }
            hits.add(new Hit(s, id));
        }
        return sortTop(hits, top);
    }

    /** The passage's score, or null when it is not searched (source: model, or an empty file). */
    static Integer passageScore(List<String> terms, String text) {
        return passageScore(terms, text, new StringBuilder());
    }

    /** ... and its normalised body (the text below the header) appended to {@code body}. */
    static Integer passageScore(List<String> terms, String text, StringBuilder body) {
        List<String> lines = Text.awkLines(text);
        if (lines.isEmpty()) return null;            // awk never sees a record: nothing is printed
        boolean inhead = true;
        String src = "";
        for (String line : lines) {
            if (inhead && isBlank(line)) { inhead = false; continue; }
            if (inhead) {
                String l = lower(line);
                if (l.startsWith("source:")) src = stripSource(l);
                continue;
            }
            body.append(' ').append(normalize(lower(line)));
        }
        if (src.equals("model")) return null;
        return score(terms, body.toString());
    }

    private static boolean isBlank(String line) {
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c != ' ' && c != '\t') return false;
        }
        return true;
    }

    /** sub(/^source:[ \t]* /, "") then sub(/[ \t]+$/, ""). */
    private static String stripSource(String l) {
        int i = "source:".length();
        while (i < l.length() && (l.charAt(i) == ' ' || l.charAt(i) == '\t')) i++;
        int e = l.length();
        while (e > i && (l.charAt(e - 1) == ' ' || l.charAt(e - 1) == '\t')) e--;
        return l.substring(i, e);
    }

    /**
     * Search tools by their desc and words lines (bin/search -t). {@code min} = BASICLY_MIN_TOOL_SCORE (1).
     * Each hit's {@link Hit#first} is the tool-gating rule: {@link #explains}, or the device-state rule
     * ({@link #ownState} and the read tool with the most {@link #evidence}); never for an {@link #instruction}.
     */
    public static List<Hit> tools(List<Tools.Tool> tools, String query, int min, int top) {
        List<String> terms = terms(query);
        List<Hit> hits = new ArrayList<>();
        if (terms.isEmpty()) return hits;
        boolean own = ownState(query);
        boolean instruction = instruction(query);     // "how do i ...": never forced (by either rule)
        List<Tools.Tool> matched = new ArrayList<>();
        List<Integer> scores = new ArrayList<>(), evid = new ArrayList<>();
        int maxEv = 0;
        for (Tools.Tool t : tools) {
            // the shell normalises the whole header line, "# desc:" / "# words:" included
            String body = " " + normalize(lower("# desc: " + t.desc)) + " " + normalize(lower("# words: " + t.words));
            int s = score(terms, body);
            if (s < min) continue;
            int ev = own && "read".equals(t.mode) ? evidence(terms, body) : 0;
            matched.add(t); scores.add(s); evid.add(ev);
            maxEv = Math.max(maxEv, ev);
        }
        for (int i = 0; i < matched.size(); i++) {
            Tools.Tool t = matched.get(i);
            int s = scores.get(i), ev = evid.get(i);
            hits.add(new Hit(s, t.name, !instruction && (explains(t, terms, s) || (ev >= 1 && ev == maxEv))));
        }
        return sortTop(hits, top);
    }

    /** Words that name the phone or a moment, not a kind of state: they never count as {@link #evidence}. */
    public static final String GENERIC_WORDS = "phone device now right currently";
    private static final Set<String> GENERIC = new HashSet<>(Arrays.asList(GENERIC_WORDS.split(" ")));
    private static final Set<String> OWN_NOUNS = new HashSet<>(Arrays.asList("phone", "device", "battery", "storage", "disk"));
    private static final Set<String> THE_NOUNS = new HashSet<>(Arrays.asList("phone", "device"));
    private static final String[] INSTRUCTION = {" how do i ", " how can i ", " how should i ", " how to ", " should i "};

    /**
     * The device-state rule's question test (bin/search -f): the question is about the phone's own state. Its
     * words (normalised as search does, short words kept) contain a device reference, {@code my}/{@code this} +
     * {@code phone|device|battery|storage|disk} or {@code the} + {@code phone|device}, and it is not an
     * instruction ({@code how do i}, {@code how can i}, {@code how should i}, {@code how to}, {@code should i}).
     */
    /** M4 (app only): the question asks for a diagram: one of its normalised words is in {@link #DIAGRAM_WORDS}. */
    public static boolean wantsDiagram(String query) {
        String n = normalize(lower(query == null ? "" : query)).trim();
        if (n.isEmpty()) return false;
        for (String w : n.split(" ")) if (DIAGRAM_WORDS.contains(w)) return true;
        return false;
    }

    /** "draw", "diagram", "flowchart", "sketch", "chart" and their plurals / -ing forms. Not "graph" or "dot":
     *  the eval set's "what does a G line hold" family talks about Graphviz without asking for a picture. */
    static final java.util.Set<String> DIAGRAM_WORDS = new java.util.HashSet<>(java.util.Arrays.asList(
            "draw", "draws", "drawing", "drawn", "diagram", "diagrams", "flowchart", "flowcharts", "sketch", "chart", "charts"));

    public static boolean ownState(String query) {
        String n = normalize(lower(query == null ? "" : query)).trim();
        if (n.isEmpty()) return false;
        String[] w = n.split(" ");
        if (instruction(query)) return false;
        for (int i = 0; i + 1 < w.length; i++) {
            if ((w[i].equals("my") || w[i].equals("this")) && OWN_NOUNS.contains(w[i + 1])) return true;
            if (w[i].equals("the") && THE_NOUNS.contains(w[i + 1])) return true;
        }
        return false;
    }

    /**
     * The question asks how to do something ({@code how do i}, {@code how can i}, {@code how should i},
     * {@code how to}, {@code should i} in its normalised words): no tool is forced for it, by either rule.
     */
    public static boolean instruction(String query) {
        String padded = " " + normalize(lower(query == null ? "" : query)).trim() + " ";
        for (String i : INSTRUCTION) if (padded.contains(i)) return true;
        return false;
    }

    /** The question terms a tool's header body matches, not counting {@link #GENERIC_WORDS}. */
    static int evidence(List<String> terms, String body) {
        String b = " " + body + " ";
        int n = 0;
        for (String t : terms) if (!GENERIC.contains(t) && b.contains(" " + t + " ")) n++;
        return n;
    }

    /**
     * The tool-gating rule (bin/search -f): tool first may force this tool when it explains at least two thirds
     * of the query terms, {@code 3 * covered >= 2 * terms}, where covered = its score (the terms found in its
     * desc/words). A tool whose call takes free text (its desc shows {@code "..."}, i.e. note_add) explains
     * every term when the first query term is one of its words ("remember that ...": the rest is the text).
     */
    static boolean explains(Tools.Tool t, List<String> terms, int score) {
        if (terms.isEmpty()) return false;
        int covered = score;
        if (t.desc.contains("\"...\"") && (" " + normalize(lower(t.words)) + " ").contains(" " + terms.get(0) + " ")) covered = terms.size();
        return 3 * covered >= 2 * terms.size();
    }

    /**
     * The tools tool first forces (bin/search -f): the {@link Hit#first} ones (they explain the question)
     * whose score is higher than the best passage's ({@code passageHits} = Search.library's result, best
     * first; none = 0). Same order as {@code toolHits}.
     */
    public static List<Hit> first(List<Hit> toolHits, List<Hit> passageHits) {
        int best = passageHits == null || passageHits.isEmpty() ? 0 : passageHits.get(0).score;
        List<Hit> out = new ArrayList<>();
        for (Hit h : toolHits) if (h.first && h.score > best) out.add(h);
        return out;
    }

    private static List<Hit> sortTop(List<Hit> hits, int top) {
        hits.sort((a, b) -> a.score != b.score ? Integer.compare(b.score, a.score) : a.id.compareTo(b.id));
        return new ArrayList<>(hits.subList(0, Math.max(0, Math.min(top, hits.size()))));
    }

    public static List<String> ids(List<Hit> hits) {
        List<String> out = new ArrayList<>();
        for (Hit h : hits) out.add(h.id);
        return out;
    }
}
