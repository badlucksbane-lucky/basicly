package com.basicly;

import java.util.Arrays;
import java.util.Locale;

/** Picks the GGUF to load from the app's models/ dir listing. Pure Java, unit-tested (tests/run.sh). */
public final class ModelLocator {
    public static final String DEFAULT_MODEL = "qwen2.5-1.5b-instruct-q4_k_m.gguf";

    private ModelLocator() {}

    /**
     * {@code preferred} if present in {@code names}; else {@link #DEFAULT_MODEL} if present; else the
     * alphabetically first *.gguf (case-insensitive extension); null when there is none.
     * Partial pushes (*.gguf.part, *.tmp) never match.
     */
    public static String pick(String[] names, String preferred) {
        if (names == null || names.length == 0) return null;
        String[] sorted = names.clone();
        Arrays.sort(sorted);
        if (preferred != null) for (String n : sorted) if (n.equals(preferred) && isGguf(n)) return n;
        for (String n : sorted) if (n.equals(DEFAULT_MODEL)) return n;
        for (String n : sorted) if (isGguf(n)) return n;
        return null;
    }

    static boolean isGguf(String name) {
        return name != null && name.length() > 5 && name.toLowerCase(Locale.ROOT).endsWith(".gguf");
    }
}
