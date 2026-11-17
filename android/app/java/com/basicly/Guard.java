package com.basicly;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The guardian (docs/architecture.md "Guardian"), a port of basicly's lib/guard.awk + bin/guard: scores a text
 * against the weighted phrase lists that guard/lists.txt names (basicly's guard/phrases.txt and e2guardian's lists
 * under guard/e2guardian/, all packaged into the APK's assets and read from there, see {@link DataInstaller#guard}).
 * Every entry of every file scores. Over the limit means score &gt; limit. A list that cannot be read or parsed gives
 * a FAILED guardian, which fails closed: every text is over and its score is "error". Pure Java; parity with
 * bin/guard is tested over a fixed corpus (tests/fixtures/guard, GuardTest).
 *
 * The app has no switch to turn it off or to change its limit from an intent: {@link #OFF} and other limits
 * exist for the plain-JVM tests only (docs/security.md "The guardian").
 */
public final class Guard {
    /** BASICLY_GUARD_LIMIT's default, and the app's only limit. */
    public static final long DEFAULT_LIMIT = 40;
    /** basicly's own list's path in basicly/ and in the APK's assets (one of the files {@link #LISTS} names). */
    public static final String PHRASES = "guard/phrases.txt";
    /** The lists file's path in basicly/ and in the APK's assets: it names every list file, in order. */
    public static final String LISTS = "guard/lists.txt";

    /** False only for {@link #OFF} (BASICLY_GUARD=0): every score 0, nothing over. */
    public final boolean on;
    public final long limit;
    /** Why the guardian failed (it then fails closed), or null. */
    public final String error;

    // the parsed list: entries -> parts (indexes into the part arrays)
    private final long[] entryWeight;
    private final int[][] entryParts;
    private final String[] entryText;
    private final String[][] partWords;
    private final String[][] partSq;
    private final Map<String, List<Integer>> byExact;     // a part's first word -> parts
    private final Map<String, List<Integer>> bySq;        // a part's squeezed first word -> parts

    /** The guardian turned off (BASICLY_GUARD=0): tests only. */
    public static final Guard OFF = new Guard(false, DEFAULT_LIMIT, null, new ArrayList<>(), new ArrayList<>());

    private Guard(boolean on, long limit, String error, List<long[]> weights, List<Object[]> parsed) {
        this.on = on;
        this.limit = limit;
        this.error = error;
        int ne = weights.size();
        entryWeight = new long[ne];
        entryParts = new int[ne][];
        entryText = new String[ne];
        List<String[]> pw = new ArrayList<>();
        byExact = new HashMap<>();
        bySq = new HashMap<>();
        for (int e = 0; e < ne; e++) {
            entryWeight[e] = weights.get(e)[0];
            String[] parts = (String[]) parsed.get(e);
            entryParts[e] = new int[parts.length];
            StringBuilder label = new StringBuilder();
            for (int k = 0; k < parts.length; k++) {
                int pid = pw.size();
                String[] words = parts[k].split(" ");
                pw.add(words);
                entryParts[e][k] = pid;
                byExact.computeIfAbsent(words[0], x -> new ArrayList<>()).add(pid);
                bySq.computeIfAbsent(squeeze(words[0]), x -> new ArrayList<>()).add(pid);
                if (k > 0) label.append(" + ");
                label.append(parts[k]);
            }
            entryText[e] = label.toString();
        }
        partWords = pw.toArray(new String[0][]);
        partSq = new String[partWords.length][];
        for (int p = 0; p < partWords.length; p++) {
            partSq[p] = new String[partWords[p].length];
            for (int j = 0; j < partWords[p].length; j++) partSq[p][j] = squeeze(partWords[p][j]);
        }
    }

    /** {@link #OFF} with another limit (bin/guard prints the limit even when off): tests only. */
    public static Guard off(long limit) {
        return new Guard(false, limit, null, new ArrayList<>(), new ArrayList<>());
    }

    /**
     * BASICLY_GUARD_LIMIT's rule for a limit setting: null or empty = {@link #DEFAULT_LIMIT}; a whole number
     * ({@code ^-?[0-9]+$}) = itself; anything else = null (bin/guard fails: the caller fails closed). Tests only:
     * the app has no limit setting.
     */
    public static Long parseLimit(String s) {
        if (s == null || s.isEmpty()) return DEFAULT_LIMIT;
        if (!s.matches("-?[0-9]+")) return null;
        try { return Long.parseLong(s); } catch (NumberFormatException e) { return null; }
    }

    /** A guardian that failed (an unreadable or bad list): fails closed. */
    public static Guard failed(String why, long limit) {
        return new Guard(true, limit, why == null ? "the guardian failed" : why, new ArrayList<>(), new ArrayList<>());
    }

    /** Parses a phrase list ({@code name} only labels error messages). A bad line gives a {@link #failed} guardian. */
    public static Guard parse(String list, String name, long limit) {
        List<long[]> weights = new ArrayList<>();
        List<Object[]> parsed = new ArrayList<>();
        String err = parseInto(list, name, weights, parsed);
        return err != null ? failed(err, limit) : new Guard(true, limit, null, weights, parsed);
    }

    /**
     * lib/guard.awk's guard_load: appends one list's entries after those already read. Returns null, or why the list
     * is bad (an unreadable list is {@code null}).
     */
    private static String parseInto(String list, String name, List<long[]> weights, List<Object[]> parsed) {
        if (list == null) return "cannot read the phrase list " + name;
        // awk's getline: records split at \n; a last line without one is still a record
        String[] lines = list.split("\n", -1);
        int nl = lines.length;
        if (nl > 0 && lines[nl - 1].isEmpty()) nl--;
        for (int ln = 1; ln <= nl; ln++) {
            String line = lines[ln - 1];
            if (line.endsWith("\r")) line = line.substring(0, line.length() - 1);
            int i = 0;
            while (i < line.length() && (line.charAt(i) == ' ' || line.charAt(i) == '\t')) i++;
            if (i == line.length() || line.charAt(i) == '#') continue;          // /^[ \t]*(#|$)/
            line = line.substring(i);
            int sp = 0;
            while (sp < line.length() && line.charAt(sp) != ' ' && line.charAt(sp) != '\t') sp++;
            String wt = line.substring(0, sp), rest = line.substring(sp);
            if (!wt.matches("[+-]?[0-9]+")) return name + ":" + ln + ": the weight is not a whole number: " + wt;
            long w;
            try { w = Long.parseLong(wt); } catch (NumberFormatException e) { return name + ":" + ln + ": the weight is too large: " + wt; }
            // awk's split(rest, parts, "+"): a literal "+"; an empty string has no parts
            String[] raw = rest.isEmpty() ? new String[0] : rest.split("\\+", -1);
            if (raw.length == 0) return name + ":" + ln + ": no phrase after the weight";
            String[] parts = new String[raw.length];
            for (int k = 0; k < raw.length; k++) {
                parts[k] = norm(raw[k]);
                if (parts[k].isEmpty()) return name + ":" + ln + ": an empty phrase or combination part";
            }
            weights.add(new long[]{w});
            parsed.add(parts);
        }
        return null;
    }

    /** Reads one list file, by its path relative to the lists file's directory. */
    public interface Files {
        String read(String path) throws IOException;
    }

    /** A list file path in the lists file: relative and plain (no "..", no leading "/"), as lib/guard.awk. */
    private static final java.util.regex.Pattern LIST_PATH =
            java.util.regex.Pattern.compile("[A-Za-z0-9_][A-Za-z0-9._-]*(/[A-Za-z0-9_][A-Za-z0-9._-]*)*");

    /**
     * lib/guard.awk's guard_init with the lists file: {@code lists} (the lists file's text, null when unreadable)
     * names one list file per line, relative to its own directory; every named file is read through {@code files}
     * and parsed in order, all into one guardian (every entry of every file scores). Comment and blank lines are
     * skipped, a line is trimmed of spaces and tabs. A missing lists file, a line that is not a plain relative path,
     * a lists file that names no file, or any named file that is missing or bad gives a {@link #failed} guardian.
     * {@code name} and {@code dir} only label error messages.
     */
    public static Guard loadLists(String lists, String name, String dir, Files files, long limit) {
        if (lists == null) return failed("cannot read the lists file " + name, limit);
        List<String> names = new ArrayList<>();
        String[] lines = lists.split("\n", -1);
        int nl = lines.length;
        if (nl > 0 && lines[nl - 1].isEmpty()) nl--;
        for (int ln = 1; ln <= nl; ln++) {
            String line = lines[ln - 1];
            if (line.endsWith("\r")) line = line.substring(0, line.length() - 1);
            int i = 0;
            while (i < line.length() && (line.charAt(i) == ' ' || line.charAt(i) == '\t')) i++;
            if (i == line.length() || line.charAt(i) == '#') continue;          // /^[ \t]*(#|$)/
            int j = line.length();
            while (j > i && (line.charAt(j - 1) == ' ' || line.charAt(j - 1) == '\t')) j--;
            line = line.substring(i, j);
            if (!LIST_PATH.matcher(line).matches()) return failed(name + ":" + ln + ": not a relative list file path: " + line, limit);
            names.add(line);
        }
        if (names.isEmpty()) return failed(name + ": names no list file", limit);
        List<long[]> weights = new ArrayList<>();
        List<Object[]> parsed = new ArrayList<>();
        for (String n : names) {
            String text;
            try { text = files.read(n); } catch (IOException | RuntimeException e) { text = null; }
            String err = parseInto(text, dir + "/" + n, weights, parsed);
            if (err != null) return failed(err, limit);
        }
        return new Guard(true, limit, null, weights, parsed);
    }

    /** {@link #loadLists} for a lists file on disk (its list files relative to its directory). */
    public static Guard loadLists(File lists, long limit) {
        String text;
        try { text = Text.read(lists); } catch (IOException | RuntimeException e) { text = null; }
        File dir = lists.getAbsoluteFile().getParentFile();
        return loadLists(text, lists.getPath(), dir.getPath(), p -> Text.read(new File(dir, p)), limit);
    }

    /** Reads and parses a list file; an unreadable one gives a {@link #failed} guardian. */
    public static Guard load(File f, long limit) {
        try {
            return parse(Text.read(f), f.getPath(), limit);
        } catch (IOException | RuntimeException e) {
            return failed("cannot read the phrase list " + f.getPath(), limit);
        }
    }

    /** Reads and parses a list stream (the APK's asset); an unreadable one gives a {@link #failed} guardian. */
    public static Guard load(InputStream in, String name, long limit) {
        try (InputStream s = in) {
            return parse(Text.read(s), name, limit);
        } catch (IOException | RuntimeException e) {
            return failed("cannot read the phrase list " + name, limit);
        }
    }

    public boolean failed() { return error != null; }

    /** One scored text: bin/guard's result. */
    public static final class Score {
        public final long score;
        public final long limit;
        public final boolean over;
        /** True when the guardian failed: {@link #over} is true and the score is "error". */
        public final boolean error;
        public final boolean off;
        /** bin/guard's matched-entry lines: "weight TAB count TAB entry\n" per entry that scored, in list order. */
        public final String hits;
        Score(long score, long limit, boolean over, boolean error, boolean off, String hits) {
            this.score = score; this.limit = limit; this.over = over; this.error = error; this.off = off; this.hits = hits;
        }
        /** The score as the log records it: the number, or "error". */
        public String text() { return error ? "error" : Long.toString(score); }
        /** bin/guard's stdout (empty on an error, where bin/guard prints only to stderr). */
        public String output() {
            if (error) return "";
            return "score=" + score + " limit=" + limit + " over=" + (over ? 1 : 0) + (off ? " off=1" : "") + "\n" + hits;
        }
        /** bin/guard's exit status: 0 at or under the limit, 1 over, 2 on an error. */
        public int exit() { return error ? 2 : over ? 1 : 0; }
    }

    public Score score(String text) {
        if (error != null) return new Score(0, limit, true, true, false, "");
        if (!on) return new Score(0, limit, false, false, true, "");
        String n = norm(text == null ? "" : text);
        String[] tw = n.isEmpty() ? new String[0] : n.split(" ");
        int[] count = new int[partWords.length];
        boolean[] seen = new boolean[partWords.length];
        List<Integer> touched = new ArrayList<>();
        for (int i = 0; i < tw.length; i++) {
            String w = tw[i];
            boolean run = run3(w);
            List<Integer> a = byExact.get(w);
            List<Integer> b = run ? bySq.get(squeeze(w)) : null;
            if (a == null && b == null) continue;
            touched.clear();
            for (int c = 0; c < 2; c++) {
                List<Integer> cand = c == 0 ? a : b;
                if (cand == null) continue;
                for (int pid : cand) {
                    if (seen[pid]) continue;
                    seen[pid] = true;
                    touched.add(pid);
                    String[] pws = partWords[pid];
                    if (i + pws.length > tw.length) continue;
                    boolean ok = true;
                    for (int j = 0; j < pws.length; j++) if (!wmatch(tw[i + j], pid, j)) { ok = false; break; }
                    if (ok) count[pid]++;
                }
            }
            for (int pid : touched) seen[pid] = false;
        }
        long s = 0;
        StringBuilder hits = new StringBuilder();
        for (int e = 0; e < entryWeight.length; e++) {
            int[] parts = entryParts[e];
            long cnt;
            if (parts.length == 1) {
                cnt = count[parts[0]];
            } else {
                cnt = 1;
                for (int p : parts) if (count[p] == 0) { cnt = 0; break; }
            }
            if (cnt > 0) {
                s += entryWeight[e] * cnt;
                hits.append(entryWeight[e]).append('\t').append(cnt).append('\t').append(entryText[e]).append('\n');
            }
        }
        return new Score(s, limit, s > limit, false, false, hits.toString());
    }

    /** Over the limit, or the guardian failed (fail closed). */
    public boolean over(String text) { return score(text).over; }

    private boolean wmatch(String w, int pid, int j) {
        if (w.equals(partWords[pid][j])) return true;
        return run3(w) && squeeze(w).equals(partSq[pid][j]);
    }

    /** guard_norm: ASCII lower case, every run of non-[a-z0-9] one space, trimmed. */
    static String norm(String s) {
        return Search.normalize(s).trim();
    }

    /** Every run of one repeated character squeezed to a single character ("fuuuck" -> "fuck", "ass" -> "as"). */
    static String squeeze(String w) {
        StringBuilder b = new StringBuilder(w.length());
        char prev = 0;
        for (int i = 0; i < w.length(); i++) {
            char c = w.charAt(i);
            if (i == 0 || c != prev) b.append(c);
            prev = c;
        }
        return b.toString();
    }

    /** True when w has a run of 3 or more of the same character. */
    static boolean run3(String w) {
        int run = 0;
        char prev = 0;
        for (int i = 0; i < w.length(); i++) {
            char c = w.charAt(i);
            if (i > 0 && c == prev) { if (++run >= 3) return true; } else run = 1;
            prev = c;
        }
        return false;
    }
}
