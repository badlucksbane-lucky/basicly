package com.basicly;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * M4's pure-Java parts on a plain JVM: the xdot parser (real libbasicly-gv.so output from
 * tests/fixtures/xdot/, produced on the Pixel, plus malformed input and a mutation fuzz of the parser
 * itself), the 320x240 fit, the Graphviz sink with a fake layout and raster (every outcome kind -> its
 * notice, the limits, the stricter attribute check, failures of every seam), the whole G path through
 * Basicly.ask (Graphics.check first, the notice and detail lines, gfx_bad, the log), the fuzz generator,
 * the headless extras and the report's "graphics" field.
 *
 *   java com.basicly.M4Test <basicly root> <work dir>
 */
public final class M4Test {
    private static int passed, failed;
    private static File root, work;
    /** The real guardian: basicly's guard/phrases.txt at the default limit (the APK packages the same file). */
    static Guard G;
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-15T12:00:00Z"), ZoneId.of("UTC"));

    private static void check(String name, boolean ok) {
        if (ok) passed++; else { failed++; System.out.println("FAIL " + name); }
    }
    private static void eq(String name, Object want, Object got) {
        boolean ok = want == null ? got == null : want.equals(got);
        if (!ok) System.out.println("  want: " + want + "\n  got:  " + got);
        check(name, ok);
    }

    public static void main(String[] args) throws Exception {
        root = new File(args[0]);
        G = Guard.load(new File(root, Guard.PHRASES), Guard.DEFAULT_LIMIT);
        work = new File(args[1]);
        work.mkdirs();
        fixtures();
        parserEdges();
        parserFuzz();
        fit();
        strict();
        comments();
        sinkKinds();
        throughAsk();
        fuzzGenerator();
        diagramFirst();
        headless();
        launcherTrust();
        report();
        System.out.println("M4Test: " + passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    static byte[] b(String s) { return s.getBytes(StandardCharsets.UTF_8); }

    // ---- real library output ----------------------------------------------------------------------

    static File fixDir() { return new File(root, "android/tests/fixtures/xdot"); }

    private static void fixtures() throws Exception {
        File[] xs = fixDir().listFiles((d, n) -> n.endsWith(".xdot"));
        check("fixtures: at least 4 xdot files produced by the real library", xs != null && xs.length >= 4);
        if (xs == null) return;
        Arrays.sort(xs);
        for (File x : xs) {
            String name = x.getName().replace(".xdot", "");
            byte[] src = Files.readAllBytes(x.toPath());
            Xdot.Drawing d;
            try {
                d = Xdot.parse(src);
            } catch (Xdot.ParseException e) {
                check("fixture " + name + " parses (" + e.getMessage() + ")", false);
                continue;
            }
            check("fixture " + name + ": has a bb", d.hasBb && d.width() > 0 && d.height() > 0);
            check("fixture " + name + ": has draw ops", d.ops.size() > 3);
            File exp = new File(fixDir(), name + ".expect");
            if (exp.isFile()) {
                List<String> want = new ArrayList<>();
                for (String l : Text.read(exp).split("\n", -1)) if (!l.isEmpty()) want.add(l);
                List<String> got = new ArrayList<>(d.texts());
                List<String> ws = new ArrayList<>(want), gs = new ArrayList<>(got);
                java.util.Collections.sort(ws); java.util.Collections.sort(gs);
                eq("fixture " + name + ": the labels drawn are the expected ones", ws, gs);
            }
            // every op kind in the fixture is one the raster knows, and coordinates sit in (or near) the bb
            boolean inside = true;
            for (Xdot.Op o : d.ops) {
                if (o.pts == null || o.kind == Xdot.Kind.IMAGE) continue;
                int step = o.kind == Xdot.Kind.ELLIPSE ? 4 : 2;
                for (int k = 0; k + 1 < o.pts.length; k += step) {
                    if (o.pts[k] < d.llx - 50 || o.pts[k] > d.urx + 50 || o.pts[k + 1] < d.lly - 50 || o.pts[k + 1] > d.ury + 50) inside = false;
                }
            }
            check("fixture " + name + ": points are inside the bb", inside);
            Xdot.Fit f = Xdot.fit(d);
            check("fixture " + name + ": fits 320x240", f.width <= 320 && f.height <= 240 && f.width > 0 && f.height > 0);
        }
        // specific fixtures
        File notes = new File(fixDir(), "notes-flow.xdot");
        if (notes.isFile()) {
            Xdot.Drawing d = Xdot.parse(Files.readAllBytes(notes.toPath()));
            check("notes-flow: ellipses for the nodes", count(d, Xdot.Kind.ELLIPSE) >= 3);
            check("notes-flow: bezier edges", count(d, Xdot.Kind.BEZIER) >= 2);
            check("notes-flow: arrowheads are filled polygons", countFilled(d, Xdot.Kind.POLYGON) >= 2);
            check("notes-flow: centred text", d.ops.stream().anyMatch(o -> o.kind == Xdot.Kind.TEXT && o.align == 0));
            check("notes-flow: a font op", count(d, Xdot.Kind.FONT) >= 1);
        }
        File styled = new File(fixDir(), "styles.xdot");
        if (styled.isFile()) {
            Xdot.Drawing d = Xdot.parse(Files.readAllBytes(styled.toPath()));
            check("styles: a style op (dashed/bold)", d.ops.stream().anyMatch(o -> o.kind == Xdot.Kind.STYLE && o.text.matches(".*(dashed|bold|dotted).*")));
            check("styles: a filled colour that is not black", d.ops.stream().anyMatch(o -> o.kind == Xdot.Kind.FILL_COLOR && (o.color & 0xffffff) != 0));
            check("styles: a box shape (polygon)", count(d, Xdot.Kind.POLYGON) >= 1);
        }
        File utf = new File(fixDir(), "utf8.xdot");
        if (utf.isFile()) {
            Xdot.Drawing d = Xdot.parse(Files.readAllBytes(utf.toPath()));
            check("utf8: non-ASCII label decoded by its byte count", d.texts().stream().anyMatch(t -> t.contains("\u00e9")));
        }
        File url = new File(fixDir(), "url-href.xdot");
        if (url.isFile()) {
            String x = Text.read(url);
            Xdot.Drawing d = Xdot.parse(b(x));
            check("url-href: the URL/href attributes are passed through as plain attributes only", x.contains("URL=") || x.contains("href="));
            check("url-href: and draw nothing extra (no image op, no ops naming the URL)",
                    d.images == 0 && d.ops.stream().noneMatch(o -> o.text != null && o.text.contains("example.com")));
        }
    }

    static long count(Xdot.Drawing d, Xdot.Kind k) { return d.ops.stream().filter(o -> o.kind == k).count(); }
    static long countFilled(Xdot.Drawing d, Xdot.Kind k) { return d.ops.stream().filter(o -> o.kind == k && o.filled).count(); }

    // ---- the parser on hand-written and malformed input -------------------------------------------

    static final String SMALL = "digraph {\n\tgraph [_draw_=\"c 9 -#fffffe00 C 7 -#ffffff P 4 0 0 0 36 54 36 54 0 \",\n"
            + "\t\tbb=\"0,0,54,36\",\n\t\txdotversion=1.7\n\t];\n\tnode [label=\"\\N\"];\n"
            + "\ta\t[_draw_=\"c 7 -#000000 e 27 18 27 18 \",\n\t\t_ldraw_=\"F 14 11 -Times-Roman c 7 -#000000 T 27 13.8 0 7 1 -a \",\n"
            + "\t\theight=0.5,\n\t\tpos=\"27,18\",\n\t\twidth=0.75];\n}\n";

    private static void parserEdges() throws Exception {
        Xdot.Drawing d = Xdot.parse(b(SMALL));
        eq("parse: bb", "0.0,0.0,54.0,36.0", d.llx + "," + d.lly + "," + d.urx + "," + d.ury);
        eq("parse: text", List.of("a"), d.texts());
        eq("parse: op kinds in order", List.of(Xdot.Kind.PEN_COLOR, Xdot.Kind.FILL_COLOR, Xdot.Kind.POLYGON, Xdot.Kind.PEN_COLOR,
                Xdot.Kind.ELLIPSE, Xdot.Kind.FONT, Xdot.Kind.PEN_COLOR, Xdot.Kind.TEXT), kinds(d));
        eq("parse: #rrggbbaa", 0x00fffffe, d.ops.get(0).color);
        eq("parse: #rrggbb", 0xffffffff, d.ops.get(1).color);
        check("parse: unfilled ellipse", !d.ops.get(4).filled && d.ops.get(4).pts[2] == 27);
        eq("parse: font", "Times-Roman", d.ops.get(5).text);

        // a line continuation and an escaped quote inside the attribute, a multi-byte label (byte count)
        String cont = "digraph { graph [bb=\"0,0,10,10\"]; a [_ldraw_=\"T 5 5 -1 4 6 -\u00e9\\\"x\\\n\u00e9 \"]; }";
        Xdot.Drawing c = Xdot.parse(b(cont));
        eq("parse: \\\" and a line continuation inside a value, UTF-8 byte count", List.of("\u00e9\"x\u00e9"), c.texts());
        eq("parse: left-aligned text", -1, c.ops.get(0).align);

        // gradients, styles, flags, images (skipped, never loaded)
        String g = "digraph { graph [bb=\"0,0,100,100\"]; a [_draw_=\"C 41 -[0 0 100 0 2 0 7 -#ff0000 1 9 -#0000ff80] P 3 0 0 10 0 5 5 "
                + "C 46 -(50 50 0 50 50 40 2 0 7 -#ffffff 1 7 -#000000) S 6 -dashed S 15 -setlinewidth(3) t 3 I 1 2 3 4 10 -/etc/x.png "
                + "b 4 0 0 1 1 2 2 3 3 L 2 0 0 9 9 \"]; }";
        Xdot.Drawing gd = Xdot.parse(b(g));
        Xdot.Op lin = gd.ops.get(0);
        check("parse: linear gradient", lin.gradient != null && !lin.gradient.radial && lin.gradient.colors.length == 2
                && lin.gradient.colors[0] == 0xffff0000 && lin.gradient.colors[1] == 0x800000ff && lin.color == 0xffff0000);
        Xdot.Op rad = gd.ops.get(2);
        check("parse: radial gradient", rad.gradient != null && rad.gradient.radial && rad.gradient.r1 == 40);
        eq("parse: style parts", List.of("setlinewidth(3)"), Xdot.styleParts(gd.ops.get(4).text));
        eq("parse: line width", 3.0, Xdot.lineWidth("setlinewidth(3)"));
        check("parse: bad line width is NaN", Double.isNaN(Xdot.lineWidth("setlinewidth(x)")) && Double.isNaN(Xdot.lineWidth("setlinewidth(1e9)")));
        eq("parse: style parts keep parenthesised commas", List.of("filled", "setlinewidth(2)", "dashed"), Xdot.styleParts("filled, setlinewidth(2),dashed"));
        eq("parse: font flags", 3, gd.ops.get(5).flags);
        eq("parse: the image is counted, its name kept, nothing else done", 1, gd.images);
        check("parse: filled bezier", gd.ops.get(7).kind == Xdot.Kind.BEZIER && gd.ops.get(7).filled);
        check("parse: polyline", gd.ops.get(8).kind == Xdot.Kind.POLYLINE && gd.ops.get(8).pts.length == 4);
        eq("rgba: a colour name Graphviz did not resolve -> black", 0xff000000, Xdot.rgba("red"));
        eq("rgba: transparent", 0, Xdot.rgba("transparent"));
        eq("rgba: bad hex -> black", 0xff000000, Xdot.rgba("#zzzzzz"));

        // comments, html strings and edges in the surrounding DOT do not confuse it
        String h = "/* c */ digraph { // x\n# 1 \"f\"\n graph [bb=\"0,0,1,1\"]; a [label=<<b>x</b>>]; a -> b [_draw_=\"L 2 0 0 1 1 \"]; }";
        eq("parse: comments, <html>, edges", 1, Xdot.parse(b(h)).ops.size());
        // only the root graph's bb counts (subgraphs come later)
        String sub = "digraph { graph [bb=\"0,0,100,50\"]; subgraph cluster_a { graph [bb=\"10,10,20,20\"]; } }";
        eq("parse: the first bb is the root graph's", 100.0, Xdot.parse(b(sub)).urx);

        String[] bad = {
            null, "", "digraph { }", "digraph { a [_draw_=\"e 1 2 3 4\"]; }",                                 // no bb
            "digraph { graph [bb=\"0,0,1\"]; }", "digraph { graph [bb=\"0,0,1,x\"]; }", "digraph { graph [bb=\"0,0,1,1e300\"]; }",
            "digraph { graph [bb=\"0,0,1,1\", _draw_=\"Q 1 2\"]; }",                                         // unknown op
            "digraph { graph [bb=\"0,0,1,1\", _draw_=\"P 2 0 0 1\"]; }",                                     // missing a number
            "digraph { graph [bb=\"0,0,1,1\", _draw_=\"P -2 0 0\"]; }", "digraph { graph [bb=\"0,0,1,1\", _draw_=\"P 1.5 0 0\"]; }",
            "digraph { graph [bb=\"0,0,1,1\", _draw_=\"P 99999999 0 0\"]; }",
            "digraph { graph [bb=\"0,0,1,1\", _draw_=\"B 3 0 0 1 1 2 2\"]; }",                               // not 1+3k points
            "digraph { graph [bb=\"0,0,1,1\", _draw_=\"T 0 0 0 1 50 -abc\"]; }",                             // string past the end
            "digraph { graph [bb=\"0,0,1,1\", _draw_=\"T 0 0 7 1 1 -a\"]; }",                                // bad alignment
            "digraph { graph [bb=\"0,0,1,1\", _draw_=\"c 3 #000\"]; }",                                      // no '-'
            "digraph { graph [bb=\"0,0,1,1\", _draw_=\"C 9 -[0 0 1 1]\"]; }",                                // bad gradient
            "digraph { graph [bb=\"0,0,1,1\", _draw_=\"C 12 -[0 0 1 1 0]\"]; }",                             // 0 stops
            "digraph { graph [bb=\"0,0,1,1\", _draw_=\"F -3 1 -x\"]; }",
            "digraph { graph [bb=\"0,0,1,1\", _draw_=\"e NaN 0 1 1\"]; }", "digraph { graph [bb=\"0,0,1,1\", _draw_=\"e Infinity 0 1 1\"]; }",
            "digraph { graph [bb=\"0,0,1,1\", _draw_=\"e 1 2 3 4", "digraph { graph [bb=\"0,0,1,1\"]; a [label=<<b>x</b>]; }",
            "/* never closed digraph { graph [bb=\"0,0,1,1\"]; }",
        };
        int ok = 0;
        for (String s : bad) {
            try {
                Xdot.parse(s == null ? null : b(s));
                System.out.println("  parsed but should not have: " + s);
            } catch (Xdot.ParseException e) {
                ok++;
            } catch (RuntimeException e) {
                System.out.println("  " + e + " on: " + s);
            }
        }
        eq("parse: every malformed input is a ParseException (" + bad.length + " cases)", bad.length, ok);

        StringBuilder many = new StringBuilder("digraph { graph [bb=\"0,0,1,1\", _draw_=\"");
        for (int i = 0; i <= Xdot.MAX_OPS; i++) many.append("t 0 ");
        many.append("\"]; }");
        try { Xdot.parse(b(many.toString())); check("parse: more than MAX_OPS refused", false); }
        catch (Xdot.ParseException e) { check("parse: more than MAX_OPS refused", e.getMessage().contains("draw operations")); }
    }

    static List<Xdot.Kind> kinds(Xdot.Drawing d) { List<Xdot.Kind> k = new ArrayList<>(); for (Xdot.Op o : d.ops) k.add(o.kind); return k; }

    /** The parser on 3000 random mutations of real output: it may refuse, never throw anything else. */
    private static void parserFuzz() throws Exception {
        List<byte[]> seeds = new ArrayList<>();
        seeds.add(b(SMALL));
        File[] xs = fixDir().listFiles((d, n) -> n.endsWith(".xdot"));
        if (xs != null) for (File x : xs) seeds.add(Files.readAllBytes(x.toPath()));
        Random r = new Random(4);
        int other = 0, parsed = 0, refused = 0;
        String junk = "0123456789-. \"\\\nPpEeLBbTCcFStI#[](),=;{}";
        for (int i = 0; i < 3000; i++) {
            byte[] s = seeds.get(r.nextInt(seeds.size())).clone();
            int n = 1 + r.nextInt(6);
            for (int k = 0; k < n && s.length > 0; k++) s[r.nextInt(s.length)] = (byte) junk.charAt(r.nextInt(junk.length()));
            if (r.nextInt(5) == 0) s = Arrays.copyOf(s, r.nextInt(s.length + 1));
            try { Xdot.parse(s); parsed++; Xdot.fit(Xdot.parse(s)); }
            catch (Xdot.ParseException e) { refused++; }
            catch (RuntimeException | StackOverflowError e) { other++; if (other < 4) System.out.println("  " + e); }
        }
        eq("parser fuzz: 3000 mutations, no exception but ParseException (" + parsed + " parsed, " + refused + " refused)", 0, other);
    }

    // ---- the fit -----------------------------------------------------------------------------------

    private static void fit() throws Exception {
        Xdot.Drawing d = new Xdot.Drawing();
        d.hasBb = true; d.urx = 54; d.ury = 36;
        Xdot.Fit f = Xdot.fit(d);
        check("fit: a small graph is drawn at 100 dpi, not enlarged", Math.abs(f.scale - 100 / 72.0) < 1e-9 && f.width == 87 && f.height == 62);
        eq("fit: y is flipped (top of the bb at the pad)", 4 * f.scale, f.py(36), 1e-9);
        d.urx = 2000; d.ury = 100;
        f = Xdot.fit(d);
        check("fit: a wide graph is scaled to 320 px wide", f.width == 320 && f.height < 240);
        d.urx = 100; d.ury = 5000;
        f = Xdot.fit(d);
        check("fit: a tall graph is scaled to 240 px high", f.height == 240 && f.width < 320);
        d.urx = 0; d.ury = 0;
        f = Xdot.fit(d);
        check("fit: an empty bb still gives a 1x1+ image", f.width >= 1 && f.height >= 1);
        d.llx = 10; d.lly = 20; d.urx = 330; d.ury = 260;
        f = Xdot.fit(d);
        check("fit: llx/lly offsets map to the pad", Math.abs(f.px(10) - 4 * f.scale) < 1e-9 && Math.abs(f.py(20) - (240 + 4) * f.scale) < 1e-9);
    }

    static void eq(String name, double want, double got, double eps) { check(name + " (" + got + ")", Math.abs(want - got) < eps); }

    // ---- the stricter check ------------------------------------------------------------------------

    /** Gap 2: DOT comments (Graphviz's scan.l: /* *\/, //, #) can't hide a forbidden attribute from either check. */
    private static void comments() {
        // stripComments itself: each comment is one space, newlines kept, strings untouched
        eq("strip: block comment", "a [image =x]", Graphics.stripComments("a [image/* x */=x]"));
        eq("strip: block comment over lines -> one space", "a [image =x]", Graphics.stripComments("a [image/*\n\n*/=x]"));
        eq("strip: unclosed block comment runs to the end", "a  ", Graphics.stripComments("a /* image=x"));
        eq("strip: // to the end of the line, newline kept", "a \n=x", Graphics.stripComments("a// c\n=x"));
        eq("strip: # anywhere to the end of the line", "a  \nb", Graphics.stripComments("a # c\nb"));
        eq("strip: # at a line start (preprocessor line)", " \ndigraph {}", Graphics.stripComments("#line 1\ndigraph {}"));
        eq("strip: // inside a quoted string is kept", "a [label=\"http://x\"]", Graphics.stripComments("a [label=\"http://x\"]"));
        eq("strip: /* */ inside a quoted string is kept", "[label=\"/* x */\"]", Graphics.stripComments("[label=\"/* x */\"]"));
        eq("strip: an escaped quote does not end the string", "[label=\"\\\"//\" image =1]", Graphics.stripComments("[label=\"\\\"//\" image/**/=1]"));
        eq("strip: an escaped backslash then the quote ends it", "[label=\"x\\\\\" image =1]", Graphics.stripComments("[label=\"x\\\\\" image/**/=1]"));
        eq("strip: // inside an HTML string (nested) is kept", "[label=<<b>a//b</b>>] x =1", Graphics.stripComments("[label=<<b>a//b</b>>] x/**/=1"));
        eq("strip: no comments: unchanged", "digraph { a -> b [label=\"x\"] }", Graphics.stripComments("digraph { a -> b [label=\"x\"] }"));

        // Graphics.check now refuses the comment forms on one line (the shell's grep does not; documented)
        String[] checkRefuses = {
            "digraph { a [image/**/=\"/etc/passwd\"] }",
            "digraph { a [image /* x */ = \"/etc/passwd\"] }",
            "digraph { a [IMAGE/*\n*/=\"/x\"] }",
            "digraph { a [shapefile/**/=\"/x\"] }",
            "digraph { a [fontpath /* */ = \"/x\"] }",
            "digraph { graph [imagepath/***/=\"/x\"] }",
            "digraph { a [fontname/* a */ /* b */=x] }",
            "digraph { a [label=\"http://x\"] b [image/**/=\"/x\"] }",
            "digraph { a [label=\"\\\"//\" image/**/=\"/x\"] }",
            "digraph { a [label=<a//b>] b [image/**/=\"/x\"] }",
            "digraph { a [label=\"//\" image=\"/x\"] }",
        };
        for (String x : checkRefuses) eq("Graphics.check refuses: " + x.replace("\n", "\\n"), Graphics.REFUSED_ATTRIBUTE, Graphics.check(x));
        // the stricter check refuses all of those, plus the forms that put the comment across a line or in a join
        String[] strictRefuses = {
            "digraph { a [image // c\n=\"/x\"] }",
            "digraph { a [image # c\n=\"/x\"] }",
            "digraph { a [\"image\"/**/=\"/x\"] }",
            "digraph { a [\"ima\" /* x */ + \"ge\"=\"/x\"] }",
            "digraph { a [\"ima\" + // c\n \"ge\"=\"/x\"] }",
            "digraph { a [<image>/**/=\"/x\"] }",
            "digraph { a [_draw_/**/=\"I 0 0 9 9 4 -/etc\"] }",
            "digraph { // c \\\na [image=\"/x\"] }",   // a \ newline inside a // comment does not continue it
        };
        for (String x : checkRefuses) eq("strict check refuses: " + x.replace("\n", "\\n"), Graphics.REFUSED_ATTRIBUTE, Graphviz.strictCheck(x));
        for (String x : strictRefuses) eq("strict check refuses: " + x.replace("\n", "\\n"), Graphics.REFUSED_ATTRIBUTE, Graphviz.strictCheck(x));
        // no false positives: comments and comment-looking text inside strings are fine
        String[] pass = {
            "digraph { // phones\n phone -> server /* every 15 min */ -> tablet # done\n}",
            "digraph { a [label=\"image /* x */ = y\"] }",
            "digraph { a [label=\"see http://example.org\"] }",
            "digraph { a [label=<<b>a // b</b>>] }",
            "digraph { a [label=\"# not a comment\"] }",
        };
        for (String x : pass) {
            eq("Graphics.check passes: " + x.replace("\n", "\\n"), null, Graphics.check(x));
            eq("strict check passes: " + x.replace("\n", "\\n"), null, Graphviz.strictCheck(x));
        }
    }

    /** Gap 1: who may drive the headless/test extras (Headless.extrasAllowed, as MainActivity calls it). */
    private static void launcherTrust() {
        int me = 10129;
        check("trust: the shell (uid 2000)", Headless.extrasAllowed(2000, me));
        check("trust: another user's shell (uid 1002000)", Headless.extrasAllowed(1002000, me));
        check("trust: this app itself (HeadlessActivity forwarding)", Headless.extrasAllowed(me, me));
        check("trust: not another app (Termux, uid 10314)", !Headless.extrasAllowed(10314, me));
        check("trust: not this app's uid in another user", !Headless.extrasAllowed(1010129, me));
        check("trust: not unknown (-1, the platform would not say)", !Headless.extrasAllowed(-1, me));
        check("trust: not any negative uid", !Headless.extrasAllowed(-5, me));
        check("trust: not root/system (uid 0 / 1000)", !Headless.extrasAllowed(0, me) && !Headless.extrasAllowed(1000, me));
        check("trust: unknown own uid never matches unknown caller", !Headless.extrasAllowed(-1, -1));
    }

    private static void strict() {
        String[] refuse = {
            "digraph { a [\"image\"=\"/etc/passwd\"] }",
            "digraph { a [image\n=\"/etc/passwd\"] }",
            "digraph { a [\"ima\" + \"ge\"=\"/x.png\"] }",
            "digraph { a [\"ima\\\nge\"=\"/x.png\"] }",
            "digraph { a [<image>=\"/x.png\"] }",
            "digraph { a [label=<<IMG SRC=\"/sdcard/x.png\"/>>] }",
            "digraph { a [label=< < img src='x'/> >] }",
            "digraph { a [_draw_=\"I 0 0 9 9 4 -/etc\"] }",
            "digraph { a [_ldraw_=\"T 0 0 0 1 1 -x\"] }",
            "digraph { graph [xdotversion=1.2] }",
            "digraph { a [labelfontname=x] }",
            "digraph { a [SHAPEFILE = \"/x\"] }",
            "digraph { graph [fontnames=svg] }",
        };
        for (String s : refuse) eq("strict check refuses: " + s.replace("\n", "\\n"), Graphics.REFUSED_ATTRIBUTE, Graphviz.strictCheck(s));
        String[] pass = {
            "digraph { phone -> server -> tablet }",
            "digraph { a [label=\"an imaginary node\"] }",
            "digraph { a [label=<<b>bold</b>>] }",
            "digraph { a [label=\"draw\"] }",
            "graph { a -- b [color=red, style=dashed] }",
        };
        for (String s : pass) eq("strict check passes: " + s, null, Graphviz.strictCheck(s));
        // Graphics.check (channels.sh, unchanged) does NOT catch the quoted / split forms: that is why the stricter one exists
        eq("Graphics.check alone misses a quoted attribute name", null, Graphics.check("digraph { a [\"image\"=\"/etc/passwd\"] }"));
        eq("Graphics.check alone misses an attribute split over two lines", null, Graphics.check("digraph { a [image\n=\"/etc/passwd\"] }"));
    }

    // ---- the sink with fakes -----------------------------------------------------------------------

    static final class FakeLayout implements Graphviz.Layout {
        Graphviz.Outcome next;
        RuntimeException throwIt;
        int calls;
        byte[] lastDot;
        Graphviz.Limits lastLimits;
        @Override public Graphviz.Outcome layout(byte[] dot, Graphviz.Limits l) {
            calls++; lastDot = dot; lastLimits = l;
            if (throwIt != null) throw throwIt;
            return next;
        }
    }

    static final class FakeRaster implements Graphviz.Raster {
        IOException fail;
        int calls;
        Xdot.Fit lastFit;
        @Override public Graphviz.Picture draw(Xdot.Drawing d, Xdot.Fit fit, File png) throws IOException {
            calls++; lastFit = fit;
            if (fail != null) throw fail;
            Text.writeAtomic(png, "PNG " + d.ops.size());
            return new Graphviz.Picture(fit.width, fit.height, 123);
        }
    }

    static final Pattern TS_FILE = Pattern.compile(".*/out-[a-z]+/20261115-120000-\\d+\\.(dot|png)");

    private static void sinkKinds() throws Exception {
        File out = new File(work, "out-sink");
        FakeLayout lay = new FakeLayout();
        FakeRaster ras = new FakeRaster();
        Graphviz.Sink sink = new Graphviz.Sink(out, CLOCK, lay, ras, new Graphviz.Limits());
        String dot = "digraph { phone -> server -> tablet }";

        lay.next = new Graphviz.Outcome("ok", "", b(SMALL));
        Graphics.Result r = sink.render(dot);
        check("sink ok: notice is the shell's [graphics: <path>.png]", r.notice.matches("\\[graphics: .*/out-sink/20261115-120000-1\\.png\\]"));
        check("sink ok: not bad, no detail", !r.bad && r.detail == null);
        check("sink ok: .dot saved next to the .png with the DOT text", Text.read(new File(out, "20261115-120000-1.dot")).equals(dot));
        check("sink ok: .png written by the raster", new File(out, "20261115-120000-1.png").isFile() && ras.calls == 1);
        check("sink ok: .xdot kept for inspection", Text.read(new File(out, "20261115-120000-1.xdot")).equals(SMALL));
        check("sink ok: the layout got the DOT bytes and the limits", Arrays.equals(lay.lastDot, b(dot)) && lay.lastLimits.nodes == 100);
        eq("sink ok: Graphviz.pngPath reads the notice back", r.path, Graphviz.pngPath(r.notice));
        eq("sink ok: the raster got the 320x240 fit of the drawing", 87, ras.lastFit.width);
        List<Graphviz.Render> rs = sink.drain();
        check("sink: drain returns this render with its texts, then forgets it", rs.size() == 1 && rs.get(0).texts.equals(List.of("a")) && sink.drain().isEmpty());

        String[][] kinds = {
            {"syntax", "Error: syntax error in line 1 near 'x'\n", "[graphics error: syntax: syntax error in line 1 near 'x']"},
            {"layout", "Error: trouble in init_rank\n", "[graphics error: layout: trouble in init_rank]"},
            {"render", "", "[graphics error: render: failed]"},
            {"fatal", "graphviz stopped (exit status 1)\n", "[graphics error: fatal: graphviz stopped (exit status 1)]"},
            {"timeout", "layout still running after 4012 ms (limit 4000)", "[graphics error: layout took longer than 4 s, stopped]"},
            {"crashed", "the graphviz process died", "[graphics error: the graphviz process stopped (the graphviz process died)]"},
            {"unavailable", "the graphviz process did not start within 8000 ms", "[graphics error: graphviz is not available (the graphviz process did not start within 8000 ms)]"},
            {"weird", "", "[graphics error: weird: failed]"},
        };
        int n = 1;
        for (String[] k : kinds) {
            lay.next = new Graphviz.Outcome(k[0], k[1], null);
            r = sink.render(dot);
            n++;
            check("sink " + k[0] + ": [graphics failed to render: <path>.dot] (shell's notice)", r.notice.equals("[graphics failed to render: " + new File(out, "20261115-120000-" + n + ".dot").getPath() + "]"));
            eq("sink " + k[0] + ": detail", k[2], r.detail);
            check("sink " + k[0] + ": bad", r.bad);
            check("sink " + k[0] + ": no png", !new File(out, "20261115-120000-" + n + ".png").exists());
        }
        lay.next = new Graphviz.Outcome("limit", "too many nodes: 150 (limit 100)\n", null);
        r = sink.render(dot);
        eq("sink limit: refusal names the limit", "[graphics refused: too many nodes: 150 (limit 100)]", r.notice);
        check("sink limit: bad, no detail", r.bad && r.detail == null);
        lay.next = new Graphviz.Outcome("memory", "layout grew the process by 300 MB (limit 256)", null);
        eq("sink memory: refusal names the cap", "[graphics refused: layout used more than 256 MB, stopped]", sink.render(dot).notice);

        lay.next = new Graphviz.Outcome("ok", "", b("not xdot at all {"));
        r = sink.render(dot);
        check("sink: unparsable xdot -> failed + bad", r.bad && r.notice.startsWith("[graphics failed to render: ") && r.detail.startsWith("[graphics error: bad xdot output: "));
        lay.next = new Graphviz.Outcome("ok", "", null);
        check("sink: ok without xdot -> failed", sink.render(dot).detail.equals("[graphics error: no xdot output]"));
        lay.next = new Graphviz.Outcome("ok", "", b(SMALL));
        ras.fail = new IOException("disk full");
        r = sink.render(dot);
        eq("sink: raster failure -> failed", "[graphics error: cannot draw the diagram: disk full]", r.detail);
        ras.fail = null;
        lay.throwIt = new IllegalStateException("boom");
        r = sink.render(dot);
        check("sink: a Layout that throws -> failed, never an exception", r.bad && r.detail.contains("boom"));
        lay.throwIt = null;
        lay.next = null;
        check("sink: a Layout that returns null -> failed", sink.render(dot).bad);

        // before layout: the stricter check and the byte limit, and the layout is not called
        int calls = lay.calls;
        r = sink.render("digraph { a [\"image\"=\"/etc/passwd\"] }");
        eq("sink: stricter check refuses before layout", Graphics.REFUSED_ATTRIBUTE, r.notice);
        StringBuilder big = new StringBuilder("digraph {");
        while (big.length() <= 8192) big.append(" n").append(big.length()).append(";");
        big.append("}");
        r = sink.render(big.toString());
        check("sink: too big -> refused with the size and the limit", r.bad && r.notice.matches("\\[graphics refused: too big: \\d+ bytes \\(limit 8192\\)\\]"));
        eq("sink: neither reached the layout", calls, lay.calls);
        String exact = "digraph {" + "x".repeat(8192 - 10) + "}";
        lay.next = new Graphviz.Outcome("ok", "", b(SMALL));
        check("sink: exactly the byte limit is allowed through", exact.length() == 8192 && !sink.render(exact).bad);
        String multi = "digraph {" + "\u00e9".repeat(4092) + "}";       // 8194 bytes, 4102 chars: bytes count, not chars
        check("sink: the byte limit counts UTF-8 bytes", sink.render(multi).notice.contains("8194 bytes"));

        // limits are copied (a caller changing its object later does not change the sink)
        Graphviz.Limits l = new Graphviz.Limits();
        l.timeoutMs = 1234;
        Graphviz.Sink s2 = new Graphviz.Sink(new File(work, "out-limits"), CLOCK, lay, ras, l);
        l.timeoutMs = 1;
        lay.next = new Graphviz.Outcome("timeout", "", null);
        eq("sink: the limits are the sink's own copy", "[graphics error: layout took longer than 1.2 s, stopped]", s2.render(dot).detail);
        eq("seconds(): whole and fractional", "4 s|0.5 s", Graphviz.seconds(4000) + "|" + Graphviz.seconds(500));

        // unwritable out dir -> failed, not an exception
        File blocker = new File(work, "out-blocked");
        Text.writeAtomic(blocker, "a file, not a directory");
        Graphviz.Sink s3 = new Graphviz.Sink(blocker, CLOCK, lay, ras, new Graphviz.Limits());
        r = s3.render(dot);
        check("sink: cannot save the .dot -> failed, layout not called", r.bad && r.detail.startsWith("[graphics error: cannot save the diagram"));
    }

    // ---- the real entrypoint: Basicly.ask with a model that writes G lines ------------------------

    private static void throughAsk() throws Exception {
        File lib = new File(work, "ask-lib");
        lib.mkdirs();
        for (File f : new File(root, "library").listFiles()) Text.writeAtomic(new File(lib, f.getName()), Text.read(f));
        File log = new File(work, "ask-log");
        File out = new File(work, "out-ask");
        String prefix = Text.read(new File(root, "prompts/prefix.txt"));
        FakeLayout lay = new FakeLayout();
        FakeRaster ras = new FakeRaster();
        Graphviz.Sink sink = new Graphviz.Sink(out, CLOCK, lay, ras, new Graphviz.Limits());
        Basicly.Settings s = new Basicly.Settings();

        lay.next = new Graphviz.Outcome("ok", "", b(SMALL));
        MockModel m = new MockModel("S The phone sends notes to the server, the tablet fetches them.\nG digraph {\nG   phone -> server\nG   server -> tablet\nG }\nT sources: note-sync\n");
        Basicly b = new Basicly(lib, log, Tools.standard(lib, CLOCK, null, G), prefix, m, x -> {}, sink, null, CLOCK);
        Basicly.Result r = b.ask("how do notes get to the tablet", s, null);
        check("ask: the passage is found (note-sync)", r.passages.contains("note-sync"));
        eq("ask: the G lines reach the layout as one DOT text, in order", "digraph {\n  phone -> server\n  server -> tablet\n}\n", new String(lay.lastDot, StandardCharsets.UTF_8));
        check("ask: a graphics line [graphics: <path>.png]", r.lines.stream().anyMatch(l -> l.channel == Basicly.Channel.GRAPHICS && l.text.matches("\\[graphics: .*\\.png\\]")));
        eq("ask: a rendered diagram is not gfx_bad", 0, r.gfxBad);
        List<Graphviz.Render> rs = sink.drain();
        check("ask: the render report is collected for last-run.json", rs.size() == 1 && rs.get(0).pngPath != null);
        String logText = Text.read(new File(log, "20261115.log"));
        check("ask: the log has the G lines and gfx_bad=0", logText.contains("\nG digraph {\n") && logText.contains(" gfx_bad=0 guard=0\n"));

        // failed: the notice then the detail, both on the graphics channel, gfx_bad=1
        lay.next = new Graphviz.Outcome("syntax", "Error: syntax error in line 2 near '->'\n", null);
        m = new MockModel("S Here.\nG digraph {\nG   a -> -> b\nG }\n");
        b = new Basicly(lib, log, Tools.standard(lib, CLOCK, null, G), prefix, m, x -> {}, sink, null, CLOCK);
        r = b.ask("how do notes get to the tablet", s, null);
        List<String> g = new ArrayList<>();
        for (Basicly.Line l : r.lines) if (l.channel == Basicly.Channel.GRAPHICS) g.add(l.text);
        check("ask: failed render -> notice, then the error detail", g.size() == 2 && g.get(0).startsWith("[graphics failed to render: ") && g.get(0).endsWith(".dot]")
                && g.get(1).equals("[graphics error: syntax: syntax error in line 2 near '->']"));
        eq("ask: failed render counts as gfx_bad", 1, r.gfxBad);
        check("ask: STAT gfx_bad=1 in the log", Text.read(new File(log, "20261115.log")).contains(" gfx_bad=1 guard=0\n"));

        // Graphics.check stays first: non-DOT and forbidden attributes never reach the sink at all
        int calls = lay.calls;
        m = new MockModel("S Here.\nG rm -rf /\n");
        b = new Basicly(lib, log, Tools.standard(lib, CLOCK, null, G), prefix, m, x -> {}, sink, null, CLOCK);
        r = b.ask("how do notes get to the tablet", s, null);
        check("ask: non-DOT refused by Graphics.check", r.lines.stream().anyMatch(l -> l.text.equals(Graphics.REFUSED_NOT_DOT)) && r.gfxBad == 1);
        m = new MockModel("S Here.\nG digraph { a [image=\"/etc/passwd\"] }\n");
        b = new Basicly(lib, log, Tools.standard(lib, CLOCK, null, G), prefix, m, x -> {}, sink, null, CLOCK);
        r = b.ask("how do notes get to the tablet", s, null);
        check("ask: forbidden attribute refused by Graphics.check", r.lines.stream().anyMatch(l -> l.text.equals(Graphics.REFUSED_ATTRIBUTE)) && r.gfxBad == 1);
        eq("ask: neither reached the Graphviz sink's layout", calls, lay.calls);
        eq("ask: and the sink recorded no render for them", 1, sink.drain().size());   // only the failed one above

        // the stricter check, through ask (Graphics.check passes, the sink refuses, layout not called)
        m = new MockModel("S Here.\nG digraph { a [\"image\"=\"/etc/passwd\"] }\n");
        b = new Basicly(lib, log, Tools.standard(lib, CLOCK, null, G), prefix, m, x -> {}, sink, null, CLOCK);
        r = b.ask("how do notes get to the tablet", s, null);
        check("ask: quoted attribute refused by the stricter check", r.lines.stream().anyMatch(l -> l.text.equals(Graphics.REFUSED_ATTRIBUTE)) && r.gfxBad == 1);
        eq("ask: and not laid out", calls, lay.calls);

        // gap 2: a DOT comment between the name and its '=' is no way round either check
        m = new MockModel("S Here.\nG digraph { a [image/**/=\"/etc/passwd\"] }\n");
        b = new Basicly(lib, log, Tools.standard(lib, CLOCK, null, G), prefix, m, x -> {}, sink, null, CLOCK);
        r = b.ask("how do notes get to the tablet", s, null);
        check("ask: image/**/= refused (Graphics.check, comments stripped)", r.lines.stream().anyMatch(l -> l.text.equals(Graphics.REFUSED_ATTRIBUTE)) && r.gfxBad == 1);
        eq("ask: image/**/= never reached the sink's layout", calls, lay.calls);
        m = new MockModel("S Here.\nG digraph { a [image // a comment\nG =\"/etc/passwd\"] }\n");
        b = new Basicly(lib, log, Tools.standard(lib, CLOCK, null, G), prefix, m, x -> {}, sink, null, CLOCK);
        r = b.ask("how do notes get to the tablet", s, null);
        check("ask: image // comment + newline + = refused (the stricter check)", r.lines.stream().anyMatch(l -> l.text.equals(Graphics.REFUSED_ATTRIBUTE)) && r.gfxBad == 1);
        eq("ask: and not laid out either", calls, lay.calls);

        // two diagrams in one reply: both rendered, in order
        lay.next = new Graphviz.Outcome("ok", "", b(SMALL));
        m = new MockModel("S Two.\nG digraph { a }\nS and\nG graph { b }\n");
        b = new Basicly(lib, log, Tools.standard(lib, CLOCK, null, G), prefix, m, x -> {}, sink, null, CLOCK);
        sink.drain();
        r = b.ask("how do notes get to the tablet", s, null);
        eq("ask: two diagrams -> two renders", 2, sink.drain().size());
    }

    // ---- the fuzz generator ------------------------------------------------------------------------

    private static void fuzzGenerator() throws Exception {
        Graphviz.Fuzz a = new Graphviz.Fuzz(7), c = new Graphviz.Fuzz(7), d = new Graphviz.Fuzz(8);
        List<String> la = new ArrayList<>(), lc = new ArrayList<>(), ld = new ArrayList<>();
        for (int i = 0; i < 250; i++) { la.add(a.next()); lc.add(c.next()); ld.add(d.next()); }
        eq("fuzz: deterministic for a seed (replayable)", la, lc);
        check("fuzz: another seed gives other inputs", !la.equals(ld));
        Set<String> distinct = new HashSet<>(la);
        check("fuzz: at least 200 distinct inputs in 250 (" + distinct.size() + ")", distinct.size() >= 200);
        long notDot = la.stream().filter(x -> Graphics.check(x) == Graphics.REFUSED_NOT_DOT).count();
        long valid = la.stream().filter(x -> x.startsWith("digraph") || x.startsWith("graph") || x.startsWith("strict")).count();
        check("fuzz: a mix of DOT-looking and garbage inputs (" + valid + " / " + notDot + ")", valid > 100 && notDot > 5);
        check("fuzz: no input contains a NUL (that case is tested on its own)", la.stream().noneMatch(x -> x.indexOf('\0') >= 0));
        check("fuzz: some exceed the node limit, so the limit path is fuzzed too", la.stream().anyMatch(x -> x.split("\n  n").length > 40));
        // every fuzz input through the sink with a layout that answers with each kind: always a clean Result
        FakeLayout lay = new FakeLayout();
        String[] k = {"ok", "syntax", "limit", "layout", "fatal", "timeout", "crashed", "memory"};
        Graphviz.Sink sink = new Graphviz.Sink(new File(work, "out-fuzz"), CLOCK, lay, new FakeRaster(), new Graphviz.Limits());
        int clean = 0;
        for (int i = 0; i < la.size(); i++) {
            String kind = k[i % k.length];
            lay.next = new Graphviz.Outcome(kind, "Error: x\n", kind.equals("ok") ? b(SMALL) : null);
            try {
                String x = la.get(i);
                if (Graphics.check(x) != null) { clean++; continue; }
                Graphics.Result r = sink.render(x);
                if (r.notice != null && (kind.equals("ok") || r.bad)) clean++;
            } catch (RuntimeException e) {
                System.out.println("  " + e);
            }
        }
        eq("fuzz: 250 inputs through Graphics.check + the sink, every one a clean Result", la.size(), clean);
    }

    // ---- diagram first (app only) -------------------------------------------------------------------

    private static void diagramFirst() throws Exception {
        for (String q : new String[]{"draw a diagram of how notes get to the tablet", "Draw how notes get to the tablet",
                "show the note sync as a flowchart", "sketch the backups", "diagrams of the wifi"})
            check("wantsDiagram: " + q, Search.wantsDiagram(q));
        for (String q : new String[]{"how do notes get to the tablet", "what does a G line hold", "which channel code is used for speech",
                "graphviz dot graph", "", null, "withdrawal from the bank"})
            check("not wantsDiagram: " + q, !Search.wantsDiagram(q));

        String base = Text.read(new File(root, "grammar/lines.gbnf"));
        String g = ToolGrammar.requireDiagram(base);
        Gbnf gb = new Gbnf(g);
        String ok1 = "S Here is a diagram.\nG digraph {\nG   \"phone\" -> \"server\" [label=\"every 15 min\"]\nG   \"server\" -> \"tablet\"\nG }\nT sources: note-sync";
        check("diagram grammar: a diagram, then a T line", gb.matches("root", ok1));
        check("diagram grammar: no S line after the diagram", !gb.matches("root", "S Here is a diagram.\nG digraph {\nG   \"a\" -> \"b\"\nG }\nS more"));
        check("diagram grammar: at most one T line", !gb.matches("root", "S Here is a diagram.\nG digraph {\nG   \"a\" -> \"b\"\nG }\nT a\nT b"));
        check("diagram grammar: may end right after G }", gb.matches("root", "S Here is a diagram.\nG digraph {\nG   \"a\" -> \"b\"\nG }"));
        check("diagram grammar: unquoted names (DOT keywords like node/edge) are not allowed", !gb.matches("root", "S Here is a diagram.\nG digraph {\nG   node -> edge\nG }"));
        check("diagram grammar: quoted node names", gb.matches("root", "S Here is a diagram.\nG digraph {\nG   \"The phone\" -> \"Server 2\"\nG }\n"));
        String[] bad = {
            "S Notes go to the server.",                                                              // no diagram
            "S Here is a diagram.\nG digraph {\nG }",                                               // no edge
            "S Here is a diagram.\nG digraph {\nG   \"a\" -> \"b\"\nG }\nX {\"tool\":\"now\"}",          // no X
            "S Here is a diagram.\nG digraph {\nG   \"a\" -> \"b\"\nG }\nG digraph { c }",                    // no second G block
            "S Here is a diagram.\nG digraph {\nG   \"a\" -> \"b\" [image=\"x\"]\nG }",                     // no other attribute
            "S Here is a diagram.\nG digraph {\nG   \"a\" -> \"b\\\" ]\"\nG }",                       // no quote inside a name
            "S Something else.\nG digraph {\nG   \"a\" -> \"b\"\nG }",                                     // the first line is fixed
        };
        for (String b : bad) check("diagram grammar rejects: " + b.replace("\n", "\\n"), !gb.matches("root", b));
        StringBuilder six = new StringBuilder("S Here is a diagram.\nG digraph {");
        for (int i = 0; i < 6; i++) six.append("\nG   \"a").append(i).append("\" -> \"b\"");
        check("diagram grammar: 6 edges allowed", gb.matches("root", six + "\nG }"));
        check("diagram grammar: 7 edges not", !gb.matches("root", six + "\nG   \"x\" -> \"y\"\nG }"));
        // every diagram the grammar allows passes both checks
        String dot = "digraph {\n  phone -> server [label=\"every 15 min\"]\n  \"The tablet\" -> x\n}\n";
        check("diagram grammar output passes Graphics.check and the stricter check", Graphics.check(dot) == null && Graphviz.strictCheck(dot) == null);
        eq("forOptions: requireDiagram picks it", g, ToolGrammar.forOptions(base, opts(true, false, false)));
        eq("forOptions: tool first wins over diagram first", ToolGrammar.forOptions(base, opts(false, true, false)), ToolGrammar.forOptions(base, opts(true, true, false)));
        eq("forOptions: static grammar ignores it", base, ToolGrammar.forOptions(base, staticOpts()));

        // through ask: round 1 gets requireDiagram, a model that follows it renders; flags in the result
        File lib = new File(work, "ask-lib");
        File out = new File(work, "out-diagram");
        String prefix = Text.read(new File(root, "prompts/prefix.txt"));
        FakeLayout lay = new FakeLayout();
        lay.next = new Graphviz.Outcome("ok", "", b(SMALL));
        Graphviz.Sink sink = new Graphviz.Sink(out, CLOCK, lay, new FakeRaster(), new Graphviz.Limits());
        MockModel m = new MockModel("S Here is a diagram.\nG digraph {\nG   phone -> server\nG   server -> tablet\nG }\nT sources: note-sync\n");
        Basicly bb = new Basicly(lib, new File(work, "diagram-log"), Tools.standard(lib, CLOCK, null, G), prefix, m, x -> {}, sink, null, CLOCK);
        Basicly.Result r = bb.ask("draw a diagram of how notes get to the tablet", new Basicly.Settings(), null);
        check("ask: the diagram question found its passage", r.passages.contains("note-sync"));
        check("ask: round 1 had requireDiagram", m.options.get(0).requireDiagram);
        check("ask: the result says so", r.wantsDiagram && r.diagramForced);
        check("ask: the diagram rendered", r.lines.stream().anyMatch(l -> l.text.matches("\\[graphics: .*\\.png\\]")) && r.gfxBad == 0);
        eq("ask: the DOT the layout got", "digraph {\n  phone -> server\n  server -> tablet\n}\n", new String(lay.lastDot, StandardCharsets.UTF_8));
        Basicly.Settings off = new Basicly.Settings();
        off.diagramFirst = false;
        m = new MockModel("S Notes go to the server.\n");
        bb = new Basicly(lib, new File(work, "diagram-log"), Tools.standard(lib, CLOCK, null, G), prefix, m, x -> {}, sink, null, CLOCK);
        r = bb.ask("draw a diagram of how notes get to the tablet", off, null);
        check("ask: no_diagram_first turns it off", !m.options.get(0).requireDiagram && r.wantsDiagram && !r.diagramForced);
        m = new MockModel("S Notes go to the server.\n");
        bb = new Basicly(lib, new File(work, "diagram-log"), Tools.standard(lib, CLOCK, null, G), prefix, m, x -> {}, sink, null, CLOCK);
        r = bb.ask("how do notes get to the tablet", new Basicly.Settings(), null);
        check("ask: a question that does not ask for a diagram is not forced", !m.options.get(0).requireDiagram && !r.diagramForced);
        m = new MockModel("S One moment.\nX {\"tool\":\"now\"}\n", "S It is noon.\n");
        bb = new Basicly(lib, new File(work, "diagram-log"), Tools.standard(lib, CLOCK, null, G), prefix, m, x -> {}, sink, null, CLOCK);
        r = bb.ask("draw the time now", new Basicly.Settings(), null);
        check("ask: tool first wins (time question with 'draw'): round 1 requireTool, not requireDiagram",
                m.options.get(0).requireTool == !r.toolsFirst.isEmpty() && !(m.options.get(0).requireTool && m.options.get(0).requireDiagram));
        check("ask: round 2 (after a tool) is never diagram-forced", m.options.size() < 2 || !m.options.get(1).requireDiagram);
        RunReport rr = new RunReport();
        rr.result = r;
        check("report: wants_diagram / diagram_forced / settings.diagram_first", rr.toJson().contains("\"wants_diagram\": true") && rr.toJson().contains("\"diagram_first\": "));
    }

    static Model.Options opts(boolean diagram, boolean tool, boolean after) {
        Model.Options o = new Model.Options();
        o.requireDiagram = diagram; o.requireTool = tool; o.afterTool = after;
        Tools.Tool t = Tools.standard(new File(work, "ask-lib"), CLOCK, null, G).get("now");
        o.tools.add(t);
        return o;
    }
    static Model.Options staticOpts() { Model.Options o = opts(true, false, false); o.toolGrammar = false; return o; }

    // ---- headless extras ---------------------------------------------------------------------------

    private static void headless() {
        eq("dot_file: a plain name", "a.dot", Headless.dotFileName(" a.dot "));
        check("dot_file: no paths, no dot-files, not empty", Headless.dotFileName("../x.dot") == null && Headless.dotFileName("out/x.dot") == null
                && Headless.dotFileName(".hidden") == null && Headless.dotFileName("") == null && Headless.dotFileName(null) == null
                && Headless.dotFileName("a\\b") == null && Headless.dotFileName("x".repeat(101)) == null);
        check("gv_fuzz: absent/0/negative -> off, capped", Headless.fuzzCount(0) == 0 && Headless.fuzzCount(-3) == 0
                && Headless.fuzzCount(200) == 200 && Headless.fuzzCount(1_000_000) == Headless.MAX_GV_FUZZ);
        eq("firstMessage: the first Error line wins over earlier warnings", "syntax error in line 3 near 'x'",
                new Graphviz.Outcome("syntax", "Warning: badly delimited number\nError: syntax error in line 3 near 'x'\n", null).firstMessage());
        eq("firstMessage: else the first line", "Warning: w", new Graphviz.Outcome("layout", "\nWarning: w\nmore\n", null).firstMessage());
        eq("pngPath: only an ok notice", "/x/y.png", Graphviz.pngPath("[graphics: /x/y.png]"));
        check("pngPath: not for other notices", Graphviz.pngPath("[graphics failed to render: /x/y.dot]") == null
                && Graphviz.pngPath("[graphics saved: /x/y.dot]") == null && Graphviz.pngPath(null) == null);
    }

    // ---- last-run.json "graphics" ------------------------------------------------------------------

    private static void report() throws Exception {
        RunReport r = new RunReport();
        r.question = "how do notes get to the tablet";
        Graphviz.Render g = new Graphviz.Render();
        g.notice = "[graphics: /o/1.png]"; g.kind = "ok"; g.pngPath = "/o/1.png"; g.dotPath = "/o/1.dot"; g.width = 320; g.height = 120;
        g.inkPixels = 999; g.texts = List.of("phone", "server", "tab\"let"); g.layoutMs = 12; g.ops = 30;
        Graphviz.Render f = new Graphviz.Render();
        f.notice = "[graphics failed to render: /o/2.dot]"; f.detail = "[graphics error: syntax: x]"; f.bad = true; f.kind = "syntax"; f.dotPath = "/o/2.dot";
        r.graphics.add(g);
        r.graphics.add(f);
        Text.writeAtomic(new File(work, "report-m4.json"), r.toJson());
        Text.writeAtomic(new File(work, "report-m4-empty.json"), new RunReport().toJson());
        check("report: graphics array written", r.toJson().contains("\"graphics\": [") && r.toJson().contains("\"texts\": [\"phone\", \"server\", \"tab\\\"let\"]"));
    }
}
