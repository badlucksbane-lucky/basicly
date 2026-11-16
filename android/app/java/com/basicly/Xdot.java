package com.basicly;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Graphviz's xdot output (what libbasicly-gv.so's layoutXdot returns: the laid-out graph written as DOT, with
 * the drawing in {@code _draw_}, {@code _ldraw_}, {@code _hdraw_}, {@code _tdraw_}, {@code _hldraw_} and
 * {@code _tldraw_} attributes and the size in the root graph's {@code bb}) parsed into a list of draw
 * operations, plus the fit into basicly's 320x240 PNG. Pure Java (java.* only); the Android side
 * ({@code CanvasRaster}) only paints what this produces.
 *
 * The xdot subset (xdot 1.7, https://graphviz.org/docs/outputs/canon/#xdot):
 *   E/e x y w h        filled / unfilled ellipse (centre, radii)
 *   P/p n x1 y1 ...    filled / unfilled polygon       L n x1 y1 ...  polyline
 *   B/b n x1 y1 ...    unfilled / filled B-spline (cubic Bezier pieces: p0, then c1 c2 p per piece)
 *   T x y j w n -text  text at baseline (x, y), j = -1 left, 0 centre, 1 right, w = its width
 *   C/c n -colour      fill / pen colour: #rrggbb, #rrggbbaa, or a gradient [linear] / (radial)
 *   F s n -font        font size and name     S n -style    style (solid, dashed, dotted, bold, setlinewidth(n))
 *   t f                font flags (bold 1, italic 2, underline 4, superscript 8, subscript 16, strike 32)
 *   I x y w h n -name  an image: parsed and SKIPPED (never loaded; file loading is off in Graphviz too)
 * Strings are "n -bytes": exactly n bytes (UTF-8) after the '-'. Coordinates are points, y up.
 *
 * The input comes from another process, so it is parsed as untrusted: every count and length is
 * bounds-checked and capped, and anything malformed throws {@link ParseException} (the diagram then counts
 * as failed to render).
 */
public final class Xdot {
    private Xdot() {}

    public static final int MAX_OPS = 20000;          // a 100-node, 200-edge graph is ~2,000 ops
    public static final int MAX_POINTS = 100000;      // per op
    public static final int MAX_TOTAL_POINTS = 400000;

    public static final class ParseException extends Exception {
        public ParseException(String m) { super(m); }
    }

    /** A colour stop or a solid colour: ARGB. */
    public static final class Gradient {
        public final boolean radial;
        public final double x0, y0, r0, x1, y1, r1;      // graph coordinates (r only for radial)
        public final float[] stops;
        public final int[] colors;
        Gradient(boolean radial, double x0, double y0, double r0, double x1, double y1, double r1, float[] stops, int[] colors) {
            this.radial = radial; this.x0 = x0; this.y0 = y0; this.r0 = r0; this.x1 = x1; this.y1 = y1; this.r1 = r1;
            this.stops = stops; this.colors = colors;
        }
    }

    public enum Kind { ELLIPSE, POLYGON, POLYLINE, BEZIER, TEXT, FILL_COLOR, PEN_COLOR, FONT, STYLE, FONT_FLAGS, IMAGE }

    /** One draw operation. Only the fields of its kind are set. */
    public static final class Op {
        public final Kind kind;
        public boolean filled;                 // E/P/b (filled) vs e/p/B
        public double[] pts;                   // x0,y0,x1,y1,... (ELLIPSE: cx, cy, rx, ry; IMAGE: x, y, w, h)
        public double x, y, width, size;       // TEXT (x, y, width); FONT (size)
        public int align;                      // TEXT: -1 left, 0 centre, 1 right
        public String text;                    // TEXT text, FONT name, STYLE, IMAGE name, colour source text
        public int color;                      // FILL_COLOR / PEN_COLOR (ARGB; a gradient's first stop)
        public Gradient gradient;              // FILL_COLOR / PEN_COLOR gradient, else null
        public int flags;                      // FONT_FLAGS
        Op(Kind k) { kind = k; }
    }

    /** The whole drawing: the root graph's bounding box and every op, in drawing order. */
    public static final class Drawing {
        public double llx, lly, urx, ury;
        public final List<Op> ops = new ArrayList<>();
        public int images;                     // I ops seen (skipped)
        public boolean hasBb;
        public double width() { return urx - llx; }
        public double height() { return ury - lly; }
        /** Every text op's text, in order (the node and edge labels as drawn). */
        public List<String> texts() {
            List<String> t = new ArrayList<>();
            for (Op o : ops) if (o.kind == Kind.TEXT) t.add(o.text);
            return t;
        }
    }

    /** basicly's PNG: the shell's {@code dot -Tpng -Gsize=3.2,2.4 -Gdpi=100}: 100 dpi, scaled down (never up)
     *  to fit 320x240 px, aspect kept; plus Graphviz's default 4-point pad on each side. */
    public static final class Fit {
        public static final double DPI = 100, MAX_W = 320, MAX_H = 240, PAD = 4;
        public final double scale;             // px per point
        public final int width, height;        // px
        public final double llx, ury;          // the bb corner the transform starts from
        Fit(double scale, int width, int height, double llx, double ury) {
            this.scale = scale; this.width = width; this.height = height; this.llx = llx; this.ury = ury;
        }
        public double px(double x) { return (x - llx + PAD) * scale; }
        public double py(double y) { return (ury - y + PAD) * scale; }      // y down in the image
        public double len(double d) { return d * scale; }
    }

    public static Fit fit(Drawing d) { return fit(d, Fit.MAX_W, Fit.MAX_H); }

    public static Fit fit(Drawing d, double maxW, double maxH) {
        double w = d.width(), h = d.height();
        if (!(w > 0) || Double.isInfinite(w)) w = 1;
        if (!(h > 0) || Double.isInfinite(h)) h = 1;
        double W = w + 2 * Fit.PAD, H = h + 2 * Fit.PAD;
        double s = Math.min(Fit.DPI / 72.0, Math.min(maxW / W, maxH / H));
        int iw = (int) Math.max(1, Math.min(maxW, Math.ceil(W * s - 1e-9)));
        int ih = (int) Math.max(1, Math.min(maxH, Math.ceil(H * s - 1e-9)));
        return new Fit(s, iw, ih, d.llx, d.hasBb ? d.ury : h);
    }

    // ---- the DOT text around the xdot attributes ---------------------------------------------------

    /** Parses Graphviz's xdot output (bytes, UTF-8). */
    public static Drawing parse(byte[] src) throws ParseException {
        if (src == null) throw new ParseException("no xdot output");
        Drawing d = new Drawing();
        int[] total = new int[1];
        Lexer lx = new Lexer(src);
        byte[] name = null;                   // the token before the last '=' (an attribute name)
        boolean afterEq = false;
        for (;;) {
            Lexer.Tok t = lx.next();
            if (t == null) break;
            if (afterEq && name != null && t.value != null) {
                String n = new String(name, StandardCharsets.UTF_8);
                if (n.equals("bb") && !d.hasBb) bb(d, t.value);
                else if (n.startsWith("_") && n.endsWith("draw_")) ops(d, t.value, total);
            }
            afterEq = t.punct == '=';
            if (!afterEq) name = t.value;
        }
        if (!d.hasBb) throw new ParseException("no bb in the xdot output");
        return d;
    }

    private static void bb(Drawing d, byte[] v) throws ParseException {
        String[] p = new String(v, StandardCharsets.US_ASCII).split(",");
        if (p.length != 4) throw new ParseException("bad bb: " + new String(v, StandardCharsets.UTF_8));
        try {
            d.llx = finite(Double.parseDouble(p[0].trim()));
            d.lly = finite(Double.parseDouble(p[1].trim()));
            d.urx = finite(Double.parseDouble(p[2].trim()));
            d.ury = finite(Double.parseDouble(p[3].trim()));
        } catch (NumberFormatException e) {
            throw new ParseException("bad bb: " + new String(v, StandardCharsets.UTF_8));
        }
        d.hasBb = true;
    }

    private static double finite(double v) throws ParseException {
        if (Double.isNaN(v) || Double.isInfinite(v) || Math.abs(v) > 1e9) throw new ParseException("coordinate out of range: " + v);
        return v;
    }

    /** DOT tokens of Graphviz's own output: IDs, "strings" (with \" and line continuations), <html>, punctuation. */
    static final class Lexer {
        static final class Tok {
            final byte[] value;    // ID / string / html contents; null for punctuation
            final char punct;
            Tok(byte[] v, char p) { value = v; punct = p; }
        }
        private final byte[] s;
        private int i;
        Lexer(byte[] s) { this.s = s; }

        Tok next() throws ParseException {
            for (;;) {
                while (i < s.length && isSpace(s[i])) i++;
                if (i >= s.length) return null;
                if (s[i] == '/' && i + 1 < s.length && s[i + 1] == '*') {           // comment
                    int e = indexOf(s, i + 2, (byte) '*', (byte) '/');
                    if (e < 0) throw new ParseException("unterminated comment");
                    i = e + 2;
                    continue;
                }
                if (s[i] == '/' && i + 1 < s.length && s[i + 1] == '/' || s[i] == '#' && (i == 0 || s[i - 1] == '\n')) {
                    while (i < s.length && s[i] != '\n') i++;
                    continue;
                }
                break;
            }
            byte c = s[i];
            if (c == '"') return new Tok(quoted(), (char) 0);
            if (c == '<') return new Tok(html(), (char) 0);
            if (c == '-' && i + 1 < s.length && (s[i + 1] == '>' || s[i + 1] == '-')) { i += 2; return new Tok(null, '>'); }
            if (isIdStart(c) || isNumStart(c)) {
                int st = i;
                i++;
                while (i < s.length && isIdChar(s[i])) i++;
                byte[] v = new byte[i - st];
                System.arraycopy(s, st, v, 0, v.length);
                return new Tok(v, (char) 0);
            }
            i++;
            return new Tok(null, (char) (c & 0xff));
        }

        private byte[] quoted() throws ParseException {
            i++;                                           // the opening quote
            java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
            while (i < s.length) {
                byte c = s[i];
                if (c == '\\' && i + 1 < s.length) {
                    byte n = s[i + 1];
                    if (n == '"') { b.write('"'); i += 2; continue; }
                    if (n == '\n') { i += 2; continue; }                                   // line continuation
                    if (n == '\r' && i + 2 < s.length && s[i + 2] == '\n') { i += 3; continue; }
                    b.write(c); i++; continue;                                          // other backslashes stay
                }
                if (c == '"') { i++; return b.toByteArray(); }
                b.write(c); i++;
            }
            throw new ParseException("unterminated string");
        }

        private byte[] html() throws ParseException {
            int depth = 0, st = i;
            while (i < s.length) {
                if (s[i] == '<') depth++;
                else if (s[i] == '>' && --depth == 0) {
                    byte[] v = new byte[i - st - 1];
                    System.arraycopy(s, st + 1, v, 0, v.length);
                    i++;
                    return v;
                }
                i++;
            }
            throw new ParseException("unterminated <html> string");
        }

        static boolean isSpace(byte c) { return c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\f' || c == 0x0b; }
        /** a DOT ID: [A-Za-z_\200-\377][A-Za-z_0-9\200-\377]*, or a numeral [-]?(.[0-9]+ | [0-9]+(.[0-9]*)?) */
        static boolean isIdStart(byte c) { return c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c == '_' || (c & 0x80) != 0; }
        boolean isNumStart(byte c) {
            if (c >= '0' && c <= '9' || c == '.') return true;
            return c == '-' && i + 1 < s.length && (s[i + 1] >= '0' && s[i + 1] <= '9' || s[i + 1] == '.');
        }
        static boolean isIdChar(byte c) { return isIdStart(c) || c >= '0' && c <= '9' || c == '.'; }
        static int indexOf(byte[] s, int from, byte a, byte b) {
            for (int k = from; k + 1 < s.length; k++) if (s[k] == a && s[k + 1] == b) return k;
            return -1;
        }
    }

    // ---- the draw operations --------------------------------------------------------------------------

    /** Parses one xdot attribute value (a sequence of ops) and appends its ops to d. */
    static void ops(Drawing d, byte[] v, int[] total) throws ParseException {
        Ops p = new Ops(v);
        for (;;) {
            p.skipSpace();
            if (p.end()) return;
            if (d.ops.size() >= MAX_OPS) throw new ParseException("more than " + MAX_OPS + " draw operations");
            byte c = p.s[p.i++];
            Op o;
            switch (c) {
                case 'E': case 'e':
                    o = new Op(Kind.ELLIPSE); o.filled = c == 'E';
                    o.pts = new double[]{p.num(), p.num(), p.num(), p.num()};
                    break;
                case 'P': case 'p': case 'L': case 'B': case 'b': {
                    o = new Op(c == 'L' ? Kind.POLYLINE : (c == 'B' || c == 'b') ? Kind.BEZIER : Kind.POLYGON);
                    o.filled = c == 'P' || c == 'b';
                    int n = p.count();
                    if (n > MAX_POINTS || (total[0] += n) > MAX_TOTAL_POINTS) throw new ParseException("too many points");
                    if (o.kind == Kind.BEZIER && (n < 1 || (n - 1) % 3 != 0)) throw new ParseException("bad B-spline point count " + n);
                    if (o.kind == Kind.POLYGON && n < 1) throw new ParseException("empty polygon");
                    o.pts = new double[2 * n];
                    for (int k = 0; k < 2 * n; k++) o.pts[k] = p.num();
                    break;
                }
                case 'T':
                    o = new Op(Kind.TEXT);
                    o.x = p.num(); o.y = p.num();
                    o.align = (int) p.num();
                    if (o.align < -1 || o.align > 1) throw new ParseException("bad text alignment " + o.align);
                    o.width = p.num();
                    o.text = p.str();
                    break;
                case 'C': case 'c': {
                    o = new Op(c == 'C' ? Kind.FILL_COLOR : Kind.PEN_COLOR);
                    String col = p.str();
                    o.text = col;
                    color(o, col);
                    break;
                }
                case 'F':
                    o = new Op(Kind.FONT);
                    o.size = p.num();
                    if (o.size < 0 || o.size > 1000) throw new ParseException("bad font size " + o.size);
                    o.text = p.str();
                    break;
                case 'S':
                    o = new Op(Kind.STYLE);
                    o.text = p.str();
                    break;
                case 't':
                    o = new Op(Kind.FONT_FLAGS);
                    o.flags = p.count();
                    break;
                case 'I':
                    o = new Op(Kind.IMAGE);
                    o.pts = new double[]{p.num(), p.num(), p.num(), p.num()};
                    o.text = p.str();
                    d.images++;
                    break;
                default:
                    throw new ParseException("unknown xdot op '" + (char) (c & 0xff) + "'");
            }
            d.ops.add(o);
        }
    }

    /** "#rrggbb", "#rrggbbaa", "[x0 y0 x1 y1 n s c ...]" (linear) or "(x0 y0 r0 x1 y1 r1 n s c ...)" (radial). */
    static void color(Op o, String col) throws ParseException {
        if (col.startsWith("[") || col.startsWith("(")) {
            boolean radial = col.startsWith("(");
            String end = radial ? ")" : "]";
            if (!col.endsWith(end)) throw new ParseException("bad gradient " + col);
            Ops p = new Ops(col.substring(1, col.length() - 1).getBytes(StandardCharsets.UTF_8));
            double x0 = p.num(), y0 = p.num(), r0 = radial ? p.num() : 0, x1 = p.num(), y1 = p.num(), r1 = radial ? p.num() : 0;
            int n = p.count();
            if (n < 1 || n > 64) throw new ParseException("bad gradient stop count " + n);
            float[] stops = new float[n];
            int[] colors = new int[n];
            for (int k = 0; k < n; k++) {
                double st = p.num();
                stops[k] = (float) Math.max(0, Math.min(1, st));
                colors[k] = rgba(p.str());
            }
            for (int k = 1; k < n; k++) if (stops[k] < stops[k - 1]) stops[k] = stops[k - 1];
            o.gradient = new Gradient(radial, x0, y0, r0, x1, y1, r1, stops, colors);
            o.color = colors[0];
        } else {
            o.color = rgba(col);
        }
    }

    /** "#rrggbb" / "#rrggbbaa" -> ARGB; anything else (a name Graphviz did not resolve) -> opaque black,
     *  except "transparent"/"none" -> fully transparent. */
    public static int rgba(String c) {
        String s = c.trim();
        if (s.equalsIgnoreCase("transparent") || s.equalsIgnoreCase("none")) return 0;
        if (s.startsWith("#") && (s.length() == 7 || s.length() == 9)) {
            try {
                long v = Long.parseLong(s.substring(1), 16);
                if (s.length() == 7) return (int) (0xff000000L | v);
                return (int) (((v & 0xff) << 24) | (v >>> 8));
            } catch (NumberFormatException e) {
                return 0xff000000;
            }
        }
        return 0xff000000;
    }

    /** The cursor over one attribute value. */
    static final class Ops {
        final byte[] s;
        int i;
        Ops(byte[] s) { this.s = s; }
        boolean end() { return i >= s.length; }
        void skipSpace() { while (i < s.length && Lexer.isSpace(s[i])) i++; }

        double num() throws ParseException {
            skipSpace();
            int st = i;
            while (i < s.length && !Lexer.isSpace(s[i])) i++;
            if (st == i) throw new ParseException("number expected at the end of an op");
            String t = new String(s, st, i - st, StandardCharsets.US_ASCII);
            try {
                return finite(Double.parseDouble(t));
            } catch (NumberFormatException e) {
                throw new ParseException("number expected, got '" + t + "'");
            }
        }

        int count() throws ParseException {
            double v = num();
            if (v < 0 || v != Math.floor(v) || v > Integer.MAX_VALUE) throw new ParseException("bad count " + v);
            return (int) v;
        }

        /** "n -bytes": exactly n bytes after the '-'. */
        String str() throws ParseException {
            int n = count();
            skipSpace();
            if (i >= s.length || s[i] != '-') throw new ParseException("'-' expected before a string");
            i++;
            if (n > s.length - i) throw new ParseException("string of " + n + " bytes runs past the end");
            String r = new String(s, i, n, StandardCharsets.UTF_8);
            i += n;
            return r;
        }
    }

    /** The style op's parts: "dashed", "setlinewidth(2)" ... */
    public static List<String> styleParts(String style) {
        if (style == null || style.isEmpty()) return Collections.emptyList();
        List<String> out = new ArrayList<>();
        int depth = 0, st = 0;
        for (int k = 0; k < style.length(); k++) {
            char c = style.charAt(k);
            if (c == '(') depth++;
            else if (c == ')') depth = Math.max(0, depth - 1);
            else if (c == ',' && depth == 0) { add(out, style.substring(st, k)); st = k + 1; }
        }
        add(out, style.substring(st));
        return out;
    }

    private static void add(List<String> out, String p) { p = p.trim(); if (!p.isEmpty()) out.add(p); }

    /** "setlinewidth(2.5)" -> 2.5; else NaN. */
    public static double lineWidth(String part) {
        if (!part.startsWith("setlinewidth(") || !part.endsWith(")")) return Double.NaN;
        try {
            double w = Double.parseDouble(part.substring("setlinewidth(".length(), part.length() - 1).trim());
            return w >= 0 && w <= 100 ? w : Double.NaN;
        } catch (NumberFormatException e) {
            return Double.NaN;
        }
    }
}
