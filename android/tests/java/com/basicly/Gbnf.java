package com.basicly;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A small GBNF interpreter for the tests: parses grammar/lines.gbnf (rules `name ::= ...`, "literals" with
 * \n \" \\ \xHH escapes, [classes] with ranges/escapes/^, rule references, ( groups ), | alternatives,
 * postfix * + ? {m,n}, # comments, rules continued over lines) and tells whether a whole string matches a rule.
 * Not llama.cpp's parser, but the same language subset, so the grammar's intent can be tested on a plain JVM.
 */
final class Gbnf {
    private interface Node { Set<Integer> match(String s, int pos); }

    private final Map<String, Node> rules = new HashMap<>();
    private final Map<String, Map<Integer, Set<Integer>>> memo = new HashMap<>();
    private String src;
    private int p;

    Gbnf(String grammar) {
        StringBuilder b = new StringBuilder();
        for (String line : grammar.split("\n", -1)) {          // strip comments (no '#' inside literals/classes here)
            int h = commentStart(line);
            b.append(h >= 0 ? line.substring(0, h) : line).append('\n');
        }
        src = b.toString();
        p = 0;
        ws(true);
        while (p < src.length()) {
            String name = ident();
            ws(false);
            expect("::=");
            Node body = alternatives();
            if (rules.containsKey(name)) throw new IllegalArgumentException("rule defined twice: " + name);
            rules.put(name, body);
            ws(true);
        }
    }

    /** Index of a '#' that starts a comment (outside "..." and [...]), or -1. */
    private static int commentStart(String line) {
        boolean q = false, c = false;
        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (ch == '\\') { i++; continue; }
            if (!c && ch == '"') q = !q;
            else if (!q && ch == '[') c = true;
            else if (!q && ch == ']') c = false;
            else if (!q && !c && ch == '#') return i;
        }
        return -1;
    }

    boolean matches(String rule, String s) {
        memo.clear();
        return ref(rule).match(s, 0).contains(s.length());
    }

    Set<String> ruleNames() { return rules.keySet(); }

    // ---- parser ----
    private void ws(boolean newlines) {
        while (p < src.length()) {
            char c = src.charAt(p);
            if (c == ' ' || c == '\t' || (c == '\n' && newlines)) p++;
            else if (c == '\n' && !newlines && continues()) p++;
            else break;
        }
    }
    /** A newline inside a rule continues it unless the next non-blank line starts a new rule (`name ::=`). */
    private boolean continues() {
        int q = p + 1;
        while (q < src.length() && (src.charAt(q) == ' ' || src.charAt(q) == '\t' || src.charAt(q) == '\n')) q++;
        if (q >= src.length()) return false;
        int e = q;
        while (e < src.length() && (Character.isLetterOrDigit(src.charAt(e)) || src.charAt(e) == '-' || src.charAt(e) == '_')) e++;
        int f = e;
        while (f < src.length() && (src.charAt(f) == ' ' || src.charAt(f) == '\t')) f++;
        return !(e > q && src.startsWith("::=", f));
    }
    private void expect(String t) {
        if (!src.startsWith(t, p)) throw new IllegalArgumentException("expected " + t + " at " + p + ": " + near());
        p += t.length();
    }
    private String near() { return src.substring(p, Math.min(src.length(), p + 30)).replace("\n", "\\n"); }
    private String ident() {
        int s = p;
        while (p < src.length() && (Character.isLetterOrDigit(src.charAt(p)) || src.charAt(p) == '-' || src.charAt(p) == '_')) p++;
        if (s == p) throw new IllegalArgumentException("expected a rule name at " + p + ": " + near());
        return src.substring(s, p);
    }
    private Node alternatives() {
        List<Node> alts = new ArrayList<>();
        alts.add(sequence());
        while (p < src.length() && src.charAt(p) == '|') { p++; ws(false); alts.add(sequence()); }
        if (alts.size() == 1) return alts.get(0);
        return (s, pos) -> { Set<Integer> out = new HashSet<>(); for (Node a : alts) out.addAll(a.match(s, pos)); return out; };
    }
    private Node sequence() {
        List<Node> items = new ArrayList<>();
        ws(false);
        while (p < src.length()) {
            char c = src.charAt(p);
            if (c == '|' || c == ')' || c == '\n') break;
            items.add(postfix(atom()));
            ws(false);
        }
        return (s, pos) -> {
            Set<Integer> cur = new HashSet<>(); cur.add(pos);
            for (Node n : items) {
                Set<Integer> next = new HashSet<>();
                for (int q : cur) next.addAll(n.match(s, q));
                cur = next;
                if (cur.isEmpty()) break;
            }
            return cur;
        };
    }
    private Node postfix(Node a) {
        if (p >= src.length()) return a;
        char c = src.charAt(p);
        if (c == '?') { p++; return (s, pos) -> { Set<Integer> o = new HashSet<>(a.match(s, pos)); o.add(pos); return o; }; }
        if (c == '*' || c == '+') {
            p++;
            boolean star = c == '*';
            return (s, pos) -> {
                Set<Integer> all = new HashSet<>(), frontier = new HashSet<>();
                if (star) all.add(pos);
                frontier.add(pos);
                while (!frontier.isEmpty()) {
                    Set<Integer> next = new HashSet<>();
                    for (int q : frontier) for (int r : a.match(s, q)) if (r > q && all.add(r)) next.add(r);
                    frontier = next;
                }
                return all;
            };
        }
        if (c == '{') {                                         // {m}, {m,}, {m,n} (llama.cpp's repetition)
            int e = src.indexOf('}', p);
            String[] mn = src.substring(p + 1, e).split(",", -1);
            p = e + 1;
            int min = Integer.parseInt(mn[0].trim());
            int max = mn.length == 1 ? min : mn[1].trim().isEmpty() ? Integer.MAX_VALUE : Integer.parseInt(mn[1].trim());
            return (s, pos) -> {
                Set<Integer> cur = new HashSet<>(), out = new HashSet<>();
                cur.add(pos);
                if (min == 0) out.add(pos);
                for (int k = 1; k <= max && !cur.isEmpty(); k++) {
                    Set<Integer> next = new HashSet<>();
                    for (int q : cur) next.addAll(a.match(s, q));
                    next.removeAll(cur);
                    cur = next;
                    if (k >= min) out.addAll(cur);
                }
                return out;
            };
        }
        return a;
    }
    private Node atom() {
        char c = src.charAt(p);
        if (c == '"') return literal();
        if (c == '[') return charClass();
        if (c == '(') {
            p++; ws(true);
            Node inner = alternatives();
            ws(true);
            expect(")");
            return inner;
        }
        return ref(ident());
    }
    private Node ref(String name) {
        return (s, pos) -> {
            Node r = rules.get(name);
            if (r == null) throw new IllegalArgumentException("undefined rule " + name);
            Map<Integer, Set<Integer>> m = memo.computeIfAbsent(name, k -> new HashMap<>());
            Set<Integer> got = m.get(pos);
            if (got == null) { m.put(pos, new HashSet<>()); got = r.match(s, pos); m.put(pos, got); }
            return got;
        };
    }
    private int escaped() {           // after a backslash
        char c = src.charAt(p++);
        switch (c) {
            case 'n': return '\n';
            case 't': return '\t';
            case 'r': return '\r';
            case 'x': { int v = Integer.parseInt(src.substring(p, p + 2), 16); p += 2; return v; }
            default: return c;        // \" \\ \] \- ...
        }
    }
    private Node literal() {
        p++;
        StringBuilder b = new StringBuilder();
        while (src.charAt(p) != '"') {
            char c = src.charAt(p++);
            b.append(c == '\\' ? (char) escaped() : c);
        }
        p++;
        String lit = b.toString();
        return (s, pos) -> { Set<Integer> o = new HashSet<>(); if (s.startsWith(lit, pos)) o.add(pos + lit.length()); return o; };
    }
    private Node charClass() {
        p++;
        boolean neg = src.charAt(p) == '^';
        if (neg) p++;
        List<int[]> ranges = new ArrayList<>();
        while (src.charAt(p) != ']') {
            int lo = src.charAt(p) == '\\' ? (++p > 0 ? escaped() : 0) : src.charAt(p++);
            int hi = lo;
            if (src.charAt(p) == '-' && src.charAt(p + 1) != ']') {
                p++;
                hi = src.charAt(p) == '\\' ? (++p > 0 ? escaped() : 0) : src.charAt(p++);
            }
            ranges.add(new int[]{lo, hi});
        }
        p++;
        return (s, pos) -> {
            Set<Integer> o = new HashSet<>();
            if (pos < s.length()) {
                char ch = s.charAt(pos);
                boolean in = false;
                for (int[] r : ranges) if (ch >= r[0] && ch <= r[1]) { in = true; break; }
                if (in != neg) o.add(pos + 1);
            }
            return o;
        };
    }
}
