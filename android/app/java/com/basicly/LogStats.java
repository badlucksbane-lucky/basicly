package com.basicly;

import java.io.File;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** bin/stats (awk) in Java: the same counts, the same text. Pure Java; compared with bin/stats in tests/run.sh. */
public final class LogStats {
    private LogStats() {}

    public static String summarise(File logDir) {
        File[] files = logDir.listFiles((d, n) -> n.endsWith(".log") && !n.startsWith("."));
        if (files == null || files.length == 0) return "no logs yet in " + logDir.getPath() + "\n";
        Arrays.sort(files, (a, b) -> a.getName().compareTo(b.getName()));
        int asked = 0, declined = 0, flagged = 0, answered = 0, ok = 0, gfxbad = 0, empty = 0, nfirst = 0;
        double secs = 0, first = 0;
        Map<String, String> v = new HashMap<>();       // awk's v[] is never cleared between lines
        for (File f : files) {
            String text;
            try { text = Text.read(f); } catch (IOException e) { continue; }
            for (String line : Text.awkLines(text)) {
                if (line.startsWith("== ")) asked++;
                if (line.startsWith("STAT ") && FLAGGED.matcher(line).find()) flagged++;
                if (line.startsWith("STAT declined=1")) declined++;
                if (!line.startsWith("STAT lines=")) continue;
                String[] fields = line.trim().split("[ \\t]+");
                for (int i = 1; i < fields.length; i++) {
                    String[] kv = fields[i].split("=", -1);
                    v.put(kv[0], kv.length > 1 ? kv[1] : "");
                }
                if (num(v.get("lines")) == 0) { empty++; continue; }
                answered++;
                if (num(v.get("bad")) == 0) ok++;
                if (num(v.get("gfx_bad")) > 0) gfxbad++;
                secs += num(v.get("secs"));
                if (!"-".equals(v.get("first"))) { first += num(v.get("first")); nfirst++; }
            }
        }
        StringBuilder b = new StringBuilder();
        b.append(String.format(Locale.ROOT, "questions asked:        %d\n", asked));
        b.append(String.format(Locale.ROOT, "declined (no match):    %d\n", declined));
        b.append(String.format(Locale.ROOT, "flagged by guardian:    %d\n", flagged));
        b.append(String.format(Locale.ROOT, "answered by the model:  %d\n", answered));
        if (answered > 0) {
            b.append(String.format(Locale.ROOT, "followed line format:   %d of %d (%s%%)\n", ok, answered, fixed(100.0 * ok / answered, 0)));
            b.append(String.format(Locale.ROOT, "bad graphics:           %d\n", gfxbad));
            b.append(String.format(Locale.ROOT, "average seconds:        %s\n", fixed(secs / answered, 1)));
            if (nfirst > 0) b.append(String.format(Locale.ROOT, "average to first line:  %s s\n", fixed(first / nfirst, 1)));
        }
        if (empty > 0) b.append(String.format(Locale.ROOT, "no reply from model:    %d\n", empty));
        return b.toString();
    }

    /** bin/stats: / guard=1( |$)/ on a STAT line (a turn the guardian flagged). */
    private static final Pattern FLAGGED = Pattern.compile(" guard=1( |$)");

    private static final Pattern NUM = Pattern.compile("^[ \\t\\n]*([-+]?([0-9]+\\.?[0-9]*|\\.[0-9]+)([eE][-+]?[0-9]+)?)");

    /** awk's string-to-number: the longest numeric prefix, else 0. */
    static double num(String s) {
        if (s == null) return 0;
        Matcher m = NUM.matcher(s);
        return m.find() ? Double.parseDouble(m.group(1)) : 0;
    }

    /** C printf "%.Nf": the exact binary value, rounded half-to-even (Java's %f rounds half-up). */
    static String fixed(double d, int places) {
        return new BigDecimal(d).setScale(places, RoundingMode.HALF_EVEN).toPlainString();
    }
}
