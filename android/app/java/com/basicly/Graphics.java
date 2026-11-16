package com.basicly;

import java.io.File;
import java.io.IOException;
import java.time.Clock;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/**
 * The G channel: lib/channels.sh's gfx_flush checks (DOT only, no file-reading attributes) in front of a
 * {@link Sink} that does the rendering. M2's sink saves the .dot (the shell's "no dot installed" path, still
 * used by the plain-JVM tests and parity); M4's {@link Graphviz.Sink} lays it out with the NDK Graphviz build
 * and draws a PNG. {@link #check} always runs first: the shell's rules, plus the same rules on the
 * comment-stripped text. Pure Java.
 */
public final class Graphics {
    /** channels.sh: grep -Eqi '(image|shapefile|fontpath|imagepath|fontname)[[:space:]]*=' (per line). */
    static final Pattern FORBIDDEN =
            Pattern.compile("(image|shapefile|fontpath|imagepath|fontname)[ \\t\\x0B\\f\\r]*=", Pattern.CASE_INSENSITIVE);

    public static final String REFUSED_NOT_DOT = "[graphics refused: only Graphviz DOT is accepted]";
    public static final String REFUSED_ATTRIBUTE = "[graphics refused: attribute not allowed]";

    /** What a sink made of one diagram: the line to show, and whether it counts as bad graphics. */
    public static final class Result {
        public final String notice;
        public final boolean bad;
        public final String path;      // the file written, or null
        public final String detail;    // M4: a second graphics line saying why it failed (null: none)
        public Result(String notice, boolean bad, String path) { this(notice, bad, path, null); }
        public Result(String notice, boolean bad, String path, String detail) {
            this.notice = notice; this.bad = bad; this.path = path; this.detail = detail;
        }
    }

    /** Renders one checked DOT diagram (every G line, each followed by "\n"). */
    public interface Sink {
        Result render(String dot);
    }

    private Graphics() {}

    /**
     * null when the diagram may be rendered, else the refusal notice. channels.sh's rules, per line, on the
     * text as written (the shell's behaviour, the reference); then the same per-line rule again on the text
     * with DOT comments removed ({@link #stripComments}), because Graphviz drops comments before it reads
     * attributes: {@code image/**}{@code /=} and {@code image /* x *}{@code / =} are {@code image =} to it.
     * That second pass is app-only (the shell's grep misses those forms; see the README's shell differences).
     */
    public static String check(String src) {
        if (!(src.startsWith("digraph") || src.startsWith("graph") || src.startsWith("strict "))) return REFUSED_NOT_DOT;
        if (forbiddenLine(src) || forbiddenLine(stripComments(src))) return REFUSED_ATTRIBUTE;
        return null;
    }

    private static boolean forbiddenLine(String text) {
        for (String line : text.split("\n", -1)) if (FORBIDDEN.matcher(line).find()) return true;
        return false;
    }

    /**
     * The DOT text with its comments removed the way Graphviz's own lexer (lib/cgraph/scan.l, 16.1.1) does it:
     * {@code /* ... *}{@code /} (to the end when unclosed), {@code //} to the end of the line, and {@code #}
     * to the end of the line (anywhere, not only at a line start; a line-start # is a preprocessor line,
     * also ignored). Each comment becomes one space, never a newline, so the attribute name and its '=' end
     * up on one line. Nothing inside a quoted string ({@code "..."}, with {@code \"} and {@code \\}
     * escapes) or an HTML string ({@code <...>}, nested) is a comment, as in the lexer; so a {@code //} in
     * a URL label is kept. Callers check this text in addition to the original, never instead of it.
     */
    public static String stripComments(String s) {
        StringBuilder b = new StringBuilder(s.length());
        int n = s.length(), i = 0;
        while (i < n) {
            char c = s.charAt(i);
            if (c == '"') {                                   // qstring: copied as it is
                b.append(c); i++;
                while (i < n) {
                    char d = s.charAt(i);
                    if (d == '\\' && i + 1 < n && (s.charAt(i + 1) == '"' || s.charAt(i + 1) == '\\')) {
                        b.append(d).append(s.charAt(i + 1)); i += 2; continue;
                    }
                    b.append(d); i++;
                    if (d == '"') break;
                }
            } else if (c == '<') {                            // hstring: nested <>, copied as it is
                int depth = 0;
                while (i < n) {
                    char d = s.charAt(i);
                    b.append(d); i++;
                    if (d == '<') depth++;
                    else if (d == '>' && --depth == 0) break;
                }
            } else if (c == '/' && i + 1 < n && s.charAt(i + 1) == '*') {
                int end = s.indexOf("*/", i + 2);
                i = end < 0 ? n : end + 2;
                b.append(' ');
            } else if ((c == '/' && i + 1 < n && s.charAt(i + 1) == '/') || c == '#') {
                int end = s.indexOf('\n', i);
                i = end < 0 ? n : end;                         // the newline itself is kept
                b.append(' ');
            } else {
                b.append(c); i++;
            }
        }
        return b.toString();
    }

    /** M2: save &lt;dir&gt;/&lt;yyyyMMdd-HHmmss&gt;-&lt;n&gt;.dot and say where. */
    public static final class DotFileSink implements Sink {
        static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.US);
        private final File dir;
        private final Clock clock;
        private final AtomicInteger n = new AtomicInteger();
        public DotFileSink(File dir, Clock clock) { this.dir = dir; this.clock = clock; }

        @Override public Result render(String dot) {
            File f = new File(dir, TS.format(ZonedDateTime.now(clock)) + "-" + n.incrementAndGet() + ".dot");
            try {
                Text.writeAtomic(f, dot);
            } catch (IOException e) {
                return new Result("[graphics failed to save: " + f + "]", true, null);
            }
            return new Result("[graphics saved: " + f.getPath() + "]", false, f.getPath());
        }
    }
}
