package com.basicly;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * bin/ask's log: one file per day, log/YYYYMMDD.log, appended a line at a time
 * ("== ts", "Q", "P", every model line, "R", "STAT ..."). A log that cannot be written never stops an
 * answer; the first error is kept in {@link #error()}.
 */
public final class AskLog implements AutoCloseable {
    static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyyMMdd", Locale.US);
    static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss", Locale.US);

    private final File file;
    private OutputStream out;
    private String error;

    /** Opens today's file under {@code dir} (created if needed) and writes the "== ts" line. */
    public AskLog(File dir, Clock clock) {
        ZonedDateTime now = ZonedDateTime.now(clock);
        file = new File(dir, DAY.format(now) + ".log");
        try {
            if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("cannot create " + dir);
            out = new FileOutputStream(file, true);
        } catch (IOException e) {
            error = e.getMessage();
        }
        line("== " + TS.format(now));
    }

    public File file() { return file; }
    public String error() { return error; }

    public void line(String s) {
        if (out == null) return;
        try {
            out.write((s + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
        } catch (IOException e) {
            if (error == null) error = e.getMessage();
        }
    }

    @Override public void close() {
        if (out == null) return;
        try { out.close(); } catch (IOException e) { if (error == null) error = e.getMessage(); }
        out = null;
    }
}
