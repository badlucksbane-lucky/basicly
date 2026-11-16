package com.basicly;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** File and string helpers with the shell's exact semantics. Pure Java. */
public final class Text {
    private Text() {}

    public static String read(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) { return read(in); }
    }

    public static String read(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
        return new String(b.toByteArray(), StandardCharsets.UTF_8);
    }

    /** Write via a temp file + rename, so a reader never sees half a file. */
    public static void writeAtomic(File f, String s) throws IOException {
        File dir = f.getParentFile();
        if (dir != null && !dir.isDirectory() && !dir.mkdirs()) throw new IOException("cannot create " + dir);
        File tmp = new File(f.getPath() + ".tmp");
        try (FileOutputStream o = new FileOutputStream(tmp)) {
            o.write(s.getBytes(StandardCharsets.UTF_8));
        }
        if (!tmp.renameTo(f)) throw new IOException("cannot rename " + tmp + " -> " + f);
    }

    /** What $(...) does to command output: every trailing newline removed. */
    public static String stripTrailingNewlines(String s) {
        int e = s.length();
        while (e > 0 && s.charAt(e - 1) == '\n') e--;
        return s.substring(0, e);
    }

    /** awk's records: split on \n; a final newline does not start an extra record; "" has none. */
    public static List<String> awkLines(String text) {
        List<String> out = new ArrayList<>();
        int i = 0;
        while (i < text.length()) {
            int nl = text.indexOf('\n', i);
            if (nl < 0) { out.add(text.substring(i)); break; }
            out.add(text.substring(i, nl));
            i = nl + 1;
        }
        return out;
    }
}
