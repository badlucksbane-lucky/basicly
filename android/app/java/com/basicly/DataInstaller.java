package com.basicly;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Installs basicly's data from the APK's assets into the app's external files dir:
 * library/*.txt only when missing (a passage the user added, edited or pushed is never overwritten),
 * prompts/prefix.txt and grammar/lines.gbnf always refreshed (they are part of the app, like code).
 * The guardian's lists (guard/lists.txt and the files it names) are NOT installed: {@link #guard} reads them straight
 * from the APK, so a file pushed into the files dir can never weaken them.
 * Pure Java: the asset side is an interface (Android's AssetManager in the app, a folder in tests).
 */
public final class DataInstaller {
    public static final String PREFIX = "prompts/prefix.txt";
    public static final String GRAMMAR = "grammar/lines.gbnf";

    public interface Assets {
        /** File names directly under {@code dir} ("library"); empty when none. */
        String[] list(String dir) throws IOException;
        InputStream open(String path) throws IOException;
    }

    private DataInstaller() {}

    /**
     * The app's guardian: the APK's own guard/lists.txt and every list file it names (basicly/guard/, packaged by
     * build.sh: basicly's phrases.txt and e2guardian's lists) at {@link Guard#DEFAULT_LIMIT}. The APK's lists are
     * authoritative: they are read from the assets only, never from the (user-writable) files dir, and no setting or
     * intent extra changes them or the limit. A missing or bad lists file or list file gives a failed guardian, which
     * fails closed (every note denied, no passage returned, every output line withheld).
     */
    public static Guard guard(Assets assets) {
        String lists;
        try (InputStream in = assets.open(Guard.LISTS)) {
            lists = Text.read(in);
        } catch (IOException | RuntimeException e) {
            return Guard.failed("cannot read the lists file " + Guard.LISTS + " from the APK", Guard.DEFAULT_LIMIT);
        }
        return Guard.loadLists(lists, "assets/" + Guard.LISTS, "assets/guard", p -> {
            try (InputStream in = assets.open("guard/" + p)) { return Text.read(in); }
        }, Guard.DEFAULT_LIMIT);
    }

    /** Returns what was written, as relative paths. */
    public static List<String> install(Assets assets, File root) throws IOException {
        List<String> wrote = new ArrayList<>();
        String[] names = assets.list("library");
        if (names == null) names = new String[0];
        names = names.clone();
        Arrays.sort(names);
        for (String n : names) {
            if (!n.endsWith(".txt")) continue;
            File dest = new File(root, "library/" + n);
            if (dest.exists()) continue;
            copy(assets, "library/" + n, dest);
            wrote.add("library/" + n);
        }
        for (String p : new String[]{PREFIX, GRAMMAR}) {
            File dest = new File(root, p);
            String now;
            try (InputStream in = assets.open(p)) { now = Text.read(in); }
            String have = null;
            if (dest.isFile()) { try { have = Text.read(dest); } catch (IOException e) { have = null; } }
            if (now.equals(have)) continue;
            Text.writeAtomic(dest, now);
            wrote.add(p);
        }
        File log = new File(root, "log"), out = new File(root, "out");
        if (!log.isDirectory()) log.mkdirs();
        if (!out.isDirectory()) out.mkdirs();
        return wrote;
    }

    private static void copy(Assets a, String path, File dest) throws IOException {
        String s;
        try (InputStream in = a.open(path)) { s = Text.read(in); }
        Text.writeAtomic(dest, s);
    }

    /** A folder laid out like the APK's assets (basicly/ itself): for tests and the parity CLI. */
    public static Assets folder(File dir) {
        return new Assets() {
            @Override public String[] list(String d) {
                String[] n = new File(dir, d).list();
                return n == null ? new String[0] : n;
            }
            @Override public InputStream open(String path) throws IOException {
                return new java.io.FileInputStream(new File(dir, path));
            }
        };
    }
}
