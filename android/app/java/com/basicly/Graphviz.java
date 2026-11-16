package com.basicly;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/**
 * M4: the G channel's real renderer. {@link Sink} is the {@link Graphics.Sink} the app uses: after
 * {@link Graphics#check} (always first, unchanged) it applies a stricter attribute check and the size
 * limits, saves the .dot, has Graphviz lay it out ({@link Layout}: on the phone, {@code GvClient} ->
 * the isolated {@code :gv} process -> libbasicly-gv.so), parses the xdot ({@link Xdot}) and draws the PNG
 * ({@link Raster}: on the phone, {@code CanvasRaster}). Pure Java: every seam is an interface, so the whole
 * flow is unit-tested on a plain JVM with fakes.
 *
 * Notices (the first is the shell's, byte for byte):
 *   [graphics: <out>/<ts>-<n>.png]                    rendered
 *   [graphics refused: <why>]                         too big / too many nodes / ... (before or during layout)
 *   [graphics failed to render: <out>/<ts>-<n>.dot]   anything else; followed by a second line
 *   [graphics error: <why>]                           (syntax error with Graphviz's message, layout timed out ...)
 * Every refusal and failure counts as bad graphics (gfx_bad), as in the shell.
 */
public final class Graphviz {
    private Graphviz() {}

    // ---- limits ------------------------------------------------------------------------------------

    /**
     * What a model-written diagram may be (see android/README.md "M4: limits"). The picture is 320x240 px:
     * past a few dozen nodes or a few dozen characters of label nothing is readable, so these refuse what
     * could never be a useful diagram long before Graphviz's own costs matter. The timeout and the memory cap
     * are what stop a pathological graph that IS inside them.
     */
    public static final class Limits {
        public int bytes = 8192;          // the DOT text, UTF-8 (a 512-token reply is ~2 KB; 4x that)
        public int nodes = 100;           // agnnodes after parsing
        public int edges = 200;           // agnedges after parsing
        public int label = 200;           // bytes of the longest label-ish attribute (label, xlabel, headlabel ...)
        public long timeoutMs = 4000;     // layout + xdot output, in the :gv process; then it is killed
        public long memoryMb = 256;       // growth of the :gv process's RSS during one layout; then it is killed
        public Limits copy() {
            Limits l = new Limits();
            l.bytes = bytes; l.nodes = nodes; l.edges = edges; l.label = label; l.timeoutMs = timeoutMs; l.memoryMb = memoryMb;
            return l;
        }
    }

    // ---- the layout seam ---------------------------------------------------------------------------

    /** What one layout call came back with. {@code kind}: ok | syntax | limit | layout | render | fatal (from
     *  the native library) | timeout | memory | crashed | unavailable (from the process isolation). */
    public static final class Outcome {
        public final String kind;
        public final String messages;     // Graphviz's errors/warnings (agerr + stdio), or why it failed
        public final byte[] xdot;         // ok only
        public long ms;                   // wall time of the call as the caller saw it
        public Outcome(String kind, String messages, byte[] xdot) {
            this.kind = kind; this.messages = messages == null ? "" : messages; this.xdot = xdot;
        }
        public boolean ok() { return "ok".equals(kind) && xdot != null; }
        /** The first message line, without Graphviz's "Error: " / "Warning: " prefix. */
        public String firstMessage() {
            for (String l : messages.split("\n")) {                  // an error says more than the warnings before it
                String t = l.trim();
                if (t.startsWith("Error: ")) return t.substring(7);
            }
            for (String l : messages.split("\n")) {
                String t = l.trim();
                if (t.isEmpty()) continue;
                if (t.startsWith("Error: ")) t = t.substring(7);
                return t;
            }
            return "";
        }
    }

    /** Lays out one DOT diagram with dot and returns xdot. Must never throw and must return within about
     *  {@code limits.timeoutMs} (the implementation enforces it). */
    public interface Layout {
        Outcome layout(byte[] dot, Limits limits);
    }

    /** What a raster wrote. */
    public static final class Picture {
        public final int width, height;
        public final long inkPixels;      // pixels that are not the background (a blank image has 0)
        public Picture(int width, int height, long inkPixels) { this.width = width; this.height = height; this.inkPixels = inkPixels; }
    }

    /** Paints a drawing into a PNG of fit's size. */
    public interface Raster {
        Picture draw(Xdot.Drawing d, Xdot.Fit fit, File png) throws IOException;
    }

    // ---- the stricter check ------------------------------------------------------------------------

    /**
     * Graphics.check is channels.sh's per-line regex, kept as it is for parity. DOT lets an attribute name be
     * quoted ("image"=...), joined with + ("ima" + "ge"), continued across a line (\ + newline), or written on
     * a different line than its '=', all of which that regex misses. This check runs after it, on the text
     * with continuations and + joins removed, across lines, and also refuses HTML {@code <IMG>} and xdot's own
     * {@code _draw_} attributes (which would be passed through into the output). It is defence in depth:
     * file loading is off inside Graphviz (SERVER_NAME mode) and the :gv process is isolated anyway.
     */
    static final Pattern STRICT = Pattern.compile(
            "(image|shapefile|fontpath|imagepath|fontname|fontnames)[\"'>]?\\s*=|<\\s*img\\b|\\b_[a-z]*draw_\\b|\\bxdotversion\\b",
            Pattern.CASE_INSENSITIVE);

    /** null if the diagram passes, else the refusal notice. */
    public static String strictCheck(String dot) {
        // twice: on the text as written, and with DOT comments removed first (Graphics.stripComments), so a
        // comment between the name and its '=' or inside a + join can't hide it; stripping is never the only pass
        return strictMatch(dot) || strictMatch(Graphics.stripComments(dot)) ? Graphics.REFUSED_ATTRIBUTE : null;
    }

    private static boolean strictMatch(String text) {
        String t = text.replace("\\\r\n", "").replace("\\\n", "");
        t = t.replaceAll("\"\\s*\\+\\s*\"", "");
        return STRICT.matcher(t).find();
    }

    public static String refusedNotice(String why) { return "[graphics refused: " + why + "]"; }
    public static String failedNotice(String dotPath) { return "[graphics failed to render: " + dotPath + "]"; }
    public static String errorDetail(String why) { return "[graphics error: " + why + "]"; }
    public static String okNotice(String pngPath) { return "[graphics: " + pngPath + "]"; }

    /** The PNG path of an ok notice, else null (the UI shows that file inline). */
    public static String pngPath(String notice) {
        if (notice == null || !notice.startsWith("[graphics: ") || !notice.endsWith(".png]")) return null;
        return notice.substring("[graphics: ".length(), notice.length() - 1);
    }

    // ---- one render's report (last-run.json "graphics", last-dot.json) -------------------------------

    public static final class Render {
        public String notice, detail, dotPath, pngPath, xdotPath;
        public String kind = "";           // the layout outcome's kind ("" when refused before layout)
        public String messages = "";
        public boolean bad;
        public long bytes, layoutMs, drawMs;
        public int width, height, ops, images;
        public long inkPixels;
        public List<String> texts = new ArrayList<>();

        public String toJson(String indent) {
            StringBuilder b = new StringBuilder("{");
            String i2 = indent + "  ";
            b.append("\n").append(i2).append("\"notice\": ").append(qn(notice));
            b.append(",\n").append(i2).append("\"detail\": ").append(qn(detail));
            b.append(",\n").append(i2).append("\"bad\": ").append(bad);
            b.append(",\n").append(i2).append("\"kind\": ").append(RunReport.quote(kind));
            b.append(",\n").append(i2).append("\"messages\": ").append(RunReport.quote(messages));
            b.append(",\n").append(i2).append("\"bytes\": ").append(bytes);
            b.append(",\n").append(i2).append("\"dot\": ").append(qn(dotPath));
            b.append(",\n").append(i2).append("\"xdot\": ").append(qn(xdotPath));
            b.append(",\n").append(i2).append("\"png\": ").append(qn(pngPath));
            b.append(",\n").append(i2).append("\"width\": ").append(width);
            b.append(",\n").append(i2).append("\"height\": ").append(height);
            b.append(",\n").append(i2).append("\"ink_pixels\": ").append(inkPixels);
            b.append(",\n").append(i2).append("\"ops\": ").append(ops);
            b.append(",\n").append(i2).append("\"images_skipped\": ").append(images);
            b.append(",\n").append(i2).append("\"layout_ms\": ").append(layoutMs);
            b.append(",\n").append(i2).append("\"draw_ms\": ").append(drawMs);
            b.append(",\n").append(i2).append("\"texts\": [");
            for (int k = 0; k < texts.size(); k++) b.append(k == 0 ? "" : ", ").append(RunReport.quote(texts.get(k)));
            b.append("]\n").append(indent).append("}");
            return b.toString();
        }

        static String qn(String s) { return s == null ? "null" : RunReport.quote(s); }
    }

    // ---- the sink ----------------------------------------------------------------------------------

    /** The app's Graphics.Sink (see the class comment). Files: out/&lt;yyyyMMdd-HHmmss&gt;-&lt;n&gt;.{dot,xdot,png}. */
    public static final class Sink implements Graphics.Sink {
        private final File dir;
        private final Clock clock;
        private final Layout layout;
        private final Raster raster;
        private final Limits limits;
        private final AtomicInteger n = new AtomicInteger();
        private final List<Render> renders = new ArrayList<>();

        public Sink(File dir, Clock clock, Layout layout, Raster raster, Limits limits) {
            this.dir = dir; this.clock = clock; this.layout = layout; this.raster = raster; this.limits = limits.copy();
        }

        public Limits limits() { return limits.copy(); }

        /** The renders since the last call (for last-run.json), and forget them. */
        public synchronized List<Render> drain() {
            List<Render> r = new ArrayList<>(renders);
            renders.clear();
            return r;
        }

        @Override public Graphics.Result render(String dot) {
            Render r = renderFull(dot);
            synchronized (this) { renders.add(r); }
            return new Graphics.Result(r.notice, r.bad, r.pngPath != null ? r.pngPath : r.dotPath, r.detail);
        }

        /** The whole render, with its report. Graphics.check must already have passed (Basicly does it). */
        public Render renderFull(String dot) {
            Render r = new Render();
            byte[] src = dot.getBytes(StandardCharsets.UTF_8);
            r.bytes = src.length;
            String strict = strictCheck(dot);
            if (strict != null) return refuse(r, strict);
            if (src.length > limits.bytes) return refuse(r, refusedNotice("too big: " + src.length + " bytes (limit " + limits.bytes + ")"));
            String base = new File(dir, Graphics.DotFileSink.TS.format(ZonedDateTime.now(clock)) + "-" + n.incrementAndGet()).getPath();
            r.dotPath = base + ".dot";
            try {
                if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("cannot create " + dir);
                Text.writeAtomic(new File(r.dotPath), dot);
            } catch (IOException e) {
                return fail(r, "cannot save the diagram: " + e.getMessage());
            }
            long t0 = System.nanoTime();
            Outcome o;
            try {
                o = layout.layout(src, limits);
            } catch (RuntimeException e) {            // a Layout must not throw; if one does, it is a failure
                o = new Outcome("crashed", String.valueOf(e), null);
            }
            if (o == null) o = new Outcome("crashed", "no outcome", null);
            r.layoutMs = (System.nanoTime() - t0) / 1_000_000L;
            r.kind = o.kind;
            r.messages = o.messages;
            switch (o.kind) {
                case "ok": break;
                case "limit": return refuse(r, refusedNotice(o.firstMessage().isEmpty() ? "too big" : o.firstMessage()));
                case "memory": return refuse(r, refusedNotice("layout used more than " + limits.memoryMb + " MB, stopped"));
                case "timeout": return fail(r, "layout took longer than " + seconds(limits.timeoutMs) + ", stopped");
                case "syntax": return fail(r, "syntax: " + orElse(o.firstMessage(), "not valid DOT"));
                case "crashed": return fail(r, "the graphviz process stopped (" + orElse(o.firstMessage(), "crashed") + ")");
                case "unavailable": return fail(r, "graphviz is not available (" + orElse(o.firstMessage(), "?") + ")");
                default: return fail(r, o.kind + ": " + orElse(o.firstMessage(), "failed"));
            }
            if (o.xdot == null) return fail(r, "no xdot output");
            r.xdotPath = base + ".xdot";
            try {
                Text.writeAtomic(new File(r.xdotPath), new String(o.xdot, StandardCharsets.UTF_8));
            } catch (IOException e) {
                r.xdotPath = null;                    // the .xdot is a by-product; the picture still matters
            }
            Xdot.Drawing d;
            try {
                d = Xdot.parse(o.xdot);
            } catch (Xdot.ParseException e) {
                return fail(r, "bad xdot output: " + e.getMessage());
            }
            r.ops = d.ops.size();
            r.images = d.images;
            r.texts = d.texts();
            Xdot.Fit fit = Xdot.fit(d);
            long t1 = System.nanoTime();
            try {
                Picture p = raster.draw(d, fit, new File(base + ".png"));
                r.width = p.width; r.height = p.height; r.inkPixels = p.inkPixels;
            } catch (IOException | RuntimeException e) {
                return fail(r, "cannot draw the diagram: " + e.getMessage());
            }
            r.drawMs = (System.nanoTime() - t1) / 1_000_000L;
            r.pngPath = base + ".png";
            r.notice = okNotice(r.pngPath);
            r.bad = false;
            return r;
        }

        private static Render refuse(Render r, String notice) { r.notice = notice; r.bad = true; return r; }
        private static Render fail(Render r, String why) {
            r.notice = failedNotice(r.dotPath);
            r.detail = errorDetail(why);
            r.bad = true;
            return r;
        }
    }

    static String seconds(long ms) {
        return ms % 1000 == 0 ? (ms / 1000) + " s" : String.format(Locale.US, "%.1f s", ms / 1000.0);
    }

    private static String orElse(String s, String d) { return s == null || s.isEmpty() ? d : s; }

    // ---- fuzz inputs --------------------------------------------------------------------------------

    /**
     * Malformed and randomised DOT for the fuzz run (the device's {@code --ei gv_fuzz N}): deterministic for a
     * seed, so a failing case can be replayed. Each input is fed straight to {@link Layout} (no Java checks in
     * front, so the native library itself sees the hostile text) and must come back with an Outcome.
     */
    public static final class Fuzz {
        private final Random rnd;
        public Fuzz(long seed) { rnd = new Random(seed); }

        static final String[] ATTRS = {
            "rank=same", "rank=min", "rank=sink", "constraint=false", "minlen=0", "minlen=-3", "minlen=40", "weight=0",
            "weight=-1", "weight=1000", "splines=ortho", "splines=polyline", "splines=curved", "splines=none",
            "splines=false", "ranksep=-1", "ranksep=0.01", "nodesep=0", "nodesep=\"1e30\"", "size=\"0,0\"", "size=\"-1,x\"",
            "ratio=fill", "ratio=compress", "ratio=-2", "rotate=90", "rankdir=LR", "rankdir=BT", "newrank=true",
            "compound=true", "lhead=cluster_x", "ltail=cluster_y", "concentrate=true", "shape=record",
            "shape=Mrecord", "shape=plaintext", "shape=polygon", "sides=100000", "sides=-5", "skew=\"1e9\"", "distortion=-9",
            "peripheries=50", "peripheries=-1", "width=\"1e9\"", "height=-1", "fixedsize=true", "fontsize=0",
            "fontsize=\"1e9\"", "fontsize=-4", "labelangle=\"1e300\"", "labeldistance=-5", "arrowsize=\"1e6\"", "penwidth=\"1e9\"",
            "style=\"filled,dashed,bold,invis,setlinewidth(1e9)\"", "color=\"red:blue;0.3:green\"", "fillcolor=\"#zzzzzz\"",
            "gradientangle=\"1e300\"", "dir=both", "arrowhead=lnormalboxcrowodot", "headport=n", "tailport=\"sw:c\"",
            "xlabel=\"x\"", "headlabel=\"h\"", "taillabel=\"t\"", "label=\"\\N\\G\\E\\T\\H\\L\"", "label=\"\\l\\r\\n\"",
            "group=g", "samehead=a", "sametail=b", "ordering=out", "ordering=in", "mclimit=0.01", "nslimit=0",
            "searchsize=-1", "remincross=true", "clusterrank=none", "pack=true", "packmode=array_c4",
            "quantum=\"1e9\"", "outputorder=edgesfirst", "URL=\"http://example.com/x\"", "href=\"file:///etc/passwd\"",
            "tooltip=\"t\"", "target=_blank", "id=\"\\\"\"", "charset=latin1", "layers=\"a:b:c\"", "layer=\"b\"",
            "margin=-10", "pad=\"1e9\"", "dpi=0", "dpi=\"1e9\"", "landscape=true", "center=true", "nojustify=true",
            "labeljust=r", "labelloc=b", "pos=\"1,2!\"", "pin=true", "z=5", "K=0", "esep=\"1e9\"", "sep=-1",
        };
        static final String[] LABELS = {
            "a", "", "\\N", "{a|b|c}", "{a|{b|c}|d}", "{{{{{", "}}}}", "<p1> a|<p2> b", "|||", "{|}", "<>", "<<<",
            "\\\\", "\\\"", "éè中文", "😀", "x\\ly\\rz\\n", "%s%n%x", "${x}", "line1\nline2",
            "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
        };

        public String next() {
            switch (rnd.nextInt(10)) {
                case 0: return randomBytes();
                case 1: return truncate(valid());
                case 2: return mutate(valid());
                case 3: return tokenSoup();
                case 4: return nesting();
                case 5: return records();
                default: return valid();
            }
        }

        /** a syntactically valid graph with random structure and attributes */
        String valid() {
            StringBuilder b = new StringBuilder();
            boolean di = rnd.nextBoolean();
            if (rnd.nextInt(5) == 0) b.append("strict ");
            b.append(di ? "digraph" : "graph").append(rnd.nextBoolean() ? " G" : "").append(" {\n");
            if (rnd.nextBoolean()) b.append("  graph [").append(attrs()).append("]\n");
            if (rnd.nextBoolean()) b.append("  node [").append(attrs()).append("]\n");
            if (rnd.nextBoolean()) b.append("  edge [").append(attrs()).append("]\n");
            int nodes = 1 + rnd.nextInt(rnd.nextInt(8) == 0 ? 60 : 12);
            int edges = rnd.nextInt(nodes * 3 + 1);
            String op = di ? " -> " : " -- ";
            int clusters = rnd.nextInt(3);
            for (int c = 0; c < clusters; c++) {
                b.append("  subgraph cluster_").append(c).append(" { label=\"c").append(c).append("\"; ");
                for (int k = 0; k < 3; k++) b.append(name(nodes)).append("; ");
                if (rnd.nextBoolean()) b.append(pick(ATTRS)).append("; ");
                b.append("}\n");
            }
            for (int k = 0; k < nodes; k++) {
                b.append("  n").append(k);
                if (rnd.nextBoolean()) b.append(" [label=\"").append(pick(LABELS)).append("\"").append(rnd.nextBoolean() ? ", " + attrs() : "").append("]");
                b.append(";\n");
            }
            for (int k = 0; k < edges; k++) {
                b.append("  ").append(port(nodes)).append(op).append(port(nodes));
                if (rnd.nextInt(4) == 0) b.append(op).append(port(nodes));
                if (rnd.nextBoolean()) b.append(" [").append(attrs()).append("]");
                b.append(";\n");
            }
            if (rnd.nextInt(6) == 0) b.append("  { rank=same; ").append(name(nodes)).append("; ").append(name(nodes)).append(" }\n");
            b.append("}\n");
            return b.toString();
        }

        String attrs() {
            int n = 1 + rnd.nextInt(3);
            StringBuilder b = new StringBuilder();
            for (int k = 0; k < n; k++) b.append(k == 0 ? "" : ", ").append(pick(ATTRS));
            return b.toString();
        }

        String name(int nodes) { return "n" + rnd.nextInt(nodes); }

        String port(int nodes) {
            String p = name(nodes);
            switch (rnd.nextInt(8)) {
                case 0: return p + ":n";
                case 1: return p + ":sw";
                case 2: return p + ":p1";
                case 3: return p + ":p1:ne";
                case 4: return p + ":nosuchport:zz";
                default: return p;
            }
        }

        String records() {
            StringBuilder b = new StringBuilder("digraph { node [shape=record];\n");
            int n = 1 + rnd.nextInt(6);
            for (int k = 0; k < n; k++) {
                StringBuilder l = new StringBuilder();
                int len = rnd.nextInt(30);
                String alphabet = "{}|<>\\ ab\"";
                for (int j = 0; j < len; j++) l.append(alphabet.charAt(rnd.nextInt(alphabet.length())));
                String s = l.toString().replace("\"", "\\\"");
                if (s.endsWith("\\")) s = s + "x";
                b.append("  r").append(k).append(" [label=\"").append(s).append("\"];\n");
            }
            for (int k = 0; k < n; k++) b.append("  r").append(rnd.nextInt(n)).append(":p").append(rnd.nextInt(3)).append(" -> r").append(rnd.nextInt(n)).append(";\n");
            return b.append("}\n").toString();
        }

        String truncate(String s) { return s.substring(0, rnd.nextInt(s.length() + 1)); }

        String mutate(String s) {
            StringBuilder b = new StringBuilder(s);
            int n = 1 + rnd.nextInt(8);
            String junk = "{}[];=\"<>-:,\\#/*\n @!";
            for (int k = 0; k < n && b.length() > 0; k++) {
                int at = rnd.nextInt(b.length());
                switch (rnd.nextInt(3)) {
                    case 0: b.deleteCharAt(at); break;
                    case 1: b.insert(at, junk.charAt(rnd.nextInt(junk.length()))); break;
                    default: b.setCharAt(at, junk.charAt(rnd.nextInt(junk.length())));
                }
            }
            return b.toString();
        }

        String tokenSoup() {
            String[] t = {"digraph", "graph", "strict", "subgraph", "node", "edge", "{", "}", "[", "]", ";", "=", "->", "--",
                    ",", ":", "\"x\"", "<b>x</b>", "<", ">", "a", "b", "1", "-1.5e3", "\"\\\"", "/*", "*/", "//", "#", "\n",
                    "+", "\"a\" + \"b\"", "cluster_a", "label", "rank", "same"};
            StringBuilder b = new StringBuilder(rnd.nextBoolean() ? "digraph { " : "");
            int n = rnd.nextInt(80);
            for (int k = 0; k < n; k++) b.append(pick(t)).append(' ');
            return b.toString();
        }

        String nesting() {
            int depth = 1 + rnd.nextInt(300);
            StringBuilder b = new StringBuilder("digraph {");
            String open = rnd.nextBoolean() ? "subgraph { " : "{ ";
            for (int k = 0; k < depth; k++) b.append(open).append(rnd.nextInt(4) == 0 ? "a" + k + " -> a" + (k + 1) + "; " : "");
            int close = rnd.nextInt(5) == 0 ? depth / 2 : depth;
            for (int k = 0; k < close; k++) b.append("} ");
            if (rnd.nextBoolean()) b.append("}");
            return b.toString();
        }

        String randomBytes() {
            int n = rnd.nextInt(300);
            StringBuilder b = new StringBuilder(rnd.nextBoolean() ? "digraph {" : "");
            for (int k = 0; k < n; k++) {
                int c = rnd.nextInt(10) == 0 ? rnd.nextInt(0x3000) : 32 + rnd.nextInt(95);
                if (c == 0) c = 1;                    // a NUL is its own case (refused before Graphviz sees it)
                if (c >= 0xd800 && c <= 0xdfff) c = 'x';
                b.append((char) c);
            }
            return b.toString();
        }

        private <T> T pick(T[] a) { return a[rnd.nextInt(a.length)]; }
    }
}
