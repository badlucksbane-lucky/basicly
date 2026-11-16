package com.basicly;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A small JSON reader (RFC 8259), enough for tool calls. Values: {@code Map<String,Object>} (later
 * duplicate keys win, as in jq), {@code List<Object>}, {@code String}, {@link Num} (the number's source
 * text), {@code Boolean}, and Java {@code null} for JSON null. Pure Java, unit-tested.
 */
public final class Json {
    /** A JSON number, kept as its source text. */
    public static final class Num {
        public final String text;
        Num(String text) { this.text = text; }
        @Override public String toString() { return text; }
        @Override public boolean equals(Object o) { return o instanceof Num && ((Num) o).text.equals(text); }
        @Override public int hashCode() { return text.hashCode(); }
    }

    public static final class Error extends Exception {
        Error(String m, int at) { super(m + " at " + at); }
    }

    private final String s;
    private int i;

    private Json(String s) { this.s = s; }

    /** Exactly one value, optionally surrounded by whitespace. */
    public static Object parse(String text) throws Error {
        Json p = new Json(text);
        p.ws();
        Object v = p.value();
        p.ws();
        if (p.i != p.s.length()) throw new Error("trailing text", p.i);
        return v;
    }

    /**
     * A whitespace-separated sequence of values, the way jq reads its input. Values are returned up to
     * the first one that does not parse; {@code complete[0]} says whether the whole text parsed.
     */
    public static List<Object> parseSequence(String text, boolean[] complete) {
        Json p = new Json(text);
        List<Object> out = new ArrayList<>();
        boolean ok = true;
        try {
            p.ws();
            while (p.i < p.s.length()) {
                out.add(p.value());
                p.ws();
            }
        } catch (Error e) {
            ok = false;
        }
        if (complete != null && complete.length > 0) complete[0] = ok;
        return out;
    }

    /**
     * What {@code jq -r '<expr> // ""'} prints for a field value (before the shell's $(...) strips the
     * trailing newline): strings raw, null/false/missing -> "", true -> "true", numbers as written,
     * arrays/objects as compact JSON.
     */
    public static String raw(Object v) {
        if (v == null || Boolean.FALSE.equals(v)) return "";
        if (v instanceof String) return (String) v;
        return compact(v);
    }

    /** Compact JSON text of a value. */
    public static String compact(Object v) {
        StringBuilder b = new StringBuilder();
        write(b, v);
        return b.toString();
    }

    @SuppressWarnings("unchecked")
    private static void write(StringBuilder b, Object v) {
        if (v == null) b.append("null");
        else if (v instanceof String) b.append(RunReport.quote((String) v));
        else if (v instanceof Map) {
            b.append('{');
            boolean first = true;
            for (Map.Entry<String, Object> e : ((Map<String, Object>) v).entrySet()) {
                if (!first) b.append(',');
                first = false;
                b.append(RunReport.quote(e.getKey())).append(':');
                write(b, e.getValue());
            }
            b.append('}');
        } else if (v instanceof List) {
            b.append('[');
            boolean first = true;
            for (Object o : (List<Object>) v) {
                if (!first) b.append(',');
                first = false;
                write(b, o);
            }
            b.append(']');
        } else b.append(v.toString());
    }

    // ---- parser ----

    private void ws() {
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r') i++;
            else break;
        }
    }

    private Object value() throws Error {
        if (i >= s.length()) throw new Error("unexpected end", i);
        char c = s.charAt(i);
        switch (c) {
            case '{': return object();
            case '[': return array();
            case '"': return string();
            case 't': lit("true"); return Boolean.TRUE;
            case 'f': lit("false"); return Boolean.FALSE;
            case 'n': lit("null"); return null;
            default:
                if (c == '-' || (c >= '0' && c <= '9')) return number();
                throw new Error("unexpected '" + c + "'", i);
        }
    }

    private void lit(String w) throws Error {
        if (!s.startsWith(w, i)) throw new Error("bad literal", i);
        i += w.length();
    }

    private Map<String, Object> object() throws Error {
        Map<String, Object> m = new LinkedHashMap<>();
        i++; ws();
        if (i < s.length() && s.charAt(i) == '}') { i++; return m; }
        while (true) {
            ws();
            if (i >= s.length() || s.charAt(i) != '"') throw new Error("expected key", i);
            String k = string();
            ws();
            if (i >= s.length() || s.charAt(i) != ':') throw new Error("expected ':'", i);
            i++; ws();
            Object v = value();
            m.remove(k);           // a later duplicate wins, and takes the later position
            m.put(k, v);
            ws();
            if (i >= s.length()) throw new Error("unterminated object", i);
            char c = s.charAt(i++);
            if (c == '}') return m;
            if (c != ',') throw new Error("expected ',' or '}'", i - 1);
        }
    }

    private List<Object> array() throws Error {
        List<Object> l = new ArrayList<>();
        i++; ws();
        if (i < s.length() && s.charAt(i) == ']') { i++; return l; }
        while (true) {
            ws();
            l.add(value());
            ws();
            if (i >= s.length()) throw new Error("unterminated array", i);
            char c = s.charAt(i++);
            if (c == ']') return l;
            if (c != ',') throw new Error("expected ',' or ']'", i - 1);
        }
    }

    private String string() throws Error {
        StringBuilder b = new StringBuilder();
        i++;
        while (true) {
            if (i >= s.length()) throw new Error("unterminated string", i);
            char c = s.charAt(i++);
            if (c == '"') return b.toString();
            if (c < 0x20) throw new Error("control char in string", i - 1);
            if (c != '\\') { b.append(c); continue; }
            if (i >= s.length()) throw new Error("bad escape", i);
            char e = s.charAt(i++);
            switch (e) {
                case '"': b.append('"'); break;
                case '\\': b.append('\\'); break;
                case '/': b.append('/'); break;
                case 'b': b.append('\b'); break;
                case 'f': b.append('\f'); break;
                case 'n': b.append('\n'); break;
                case 'r': b.append('\r'); break;
                case 't': b.append('\t'); break;
                case 'u':
                    if (i + 4 > s.length()) throw new Error("bad \\u escape", i);
                    try { b.append((char) Integer.parseInt(s.substring(i, i + 4), 16)); }
                    catch (NumberFormatException x) { throw new Error("bad \\u escape", i); }
                    i += 4;
                    break;
                default: throw new Error("bad escape", i - 1);
            }
        }
    }

    private Num number() throws Error {
        int st = i;
        if (s.charAt(i) == '-') i++;
        if (i >= s.length()) throw new Error("bad number", st);
        if (s.charAt(i) == '0') i++;
        else if (s.charAt(i) >= '1' && s.charAt(i) <= '9') { while (i < s.length() && Character.isDigit(s.charAt(i)) && s.charAt(i) < 128) i++; }
        else throw new Error("bad number", st);
        if (i < s.length() && s.charAt(i) == '.') {
            i++;
            int d = i;
            while (i < s.length() && s.charAt(i) >= '0' && s.charAt(i) <= '9') i++;
            if (i == d) throw new Error("bad number", st);
        }
        if (i < s.length() && (s.charAt(i) == 'e' || s.charAt(i) == 'E')) {
            i++;
            if (i < s.length() && (s.charAt(i) == '+' || s.charAt(i) == '-')) i++;
            int d = i;
            while (i < s.length() && s.charAt(i) >= '0' && s.charAt(i) <= '9') i++;
            if (i == d) throw new Error("bad number", st);
        }
        return new Num(s.substring(st, i));
    }
}
