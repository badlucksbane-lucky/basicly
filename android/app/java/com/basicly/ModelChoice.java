package com.basicly;

import java.io.File;
import java.io.IOException;

/**
 * Which GGUF in the app's models/ dir is loaded, and switching between them. Pure Java (java.* only), unit-tested
 * on a plain JVM (tests/run.sh, ModelTrialTest); {@code Engine} calls {@link #select} for the {@code model} extra and
 * {@link #ensureChosen} before every reply.
 *
 * <ul>
 * <li>The choice is a plain file name in models/ ({@link #validName}: no path, no dot file, ends in .gguf), persisted
 *   in {@code files/model-choice.txt} ({@link #SETTING_FILE}). No setting (the default): {@link ModelLocator#pick}'s
 *   order, i.e. {@link ModelLocator#DEFAULT_MODEL} when present. {@code --es model default} clears the setting.</li>
 * <li>A switch is clean: the resident model is unloaded (its KV cache with it), the conversation is forgotten, then
 *   the new one is loaded. The setting is written only after the new model loaded, so a model that cannot load is
 *   never persisted (the next question loads the previous choice again).</li>
 * </ul>
 */
public final class ModelChoice {
    /** The persisted choice, in the app's files dir (one line: the file name). */
    public static final String SETTING_FILE = "model-choice.txt";
    /** The extra value that clears the setting (back to the default model). Not a valid model name (no .gguf). */
    public static final String RESET = "default";
    public static final int MAX_NAME = 200;

    private ModelChoice() {}

    /**
     * {@code s} trimmed when it is a plain file name in models/ ending in .gguf (case-insensitive), else null:
     * no '/', '\\', NUL or other control character, not starting with '.', not "." / "..", at most
     * {@link #MAX_NAME} chars. Never a path.
     */
    public static String validName(String s) {
        if (s == null) return null;
        String n = s.trim();
        if (n.isEmpty() || n.length() > MAX_NAME || n.startsWith(".")) return null;
        for (int i = 0; i < n.length(); i++) {
            char c = n.charAt(i);
            if (c == '/' || c == '\\' || c < 0x20 || c == 0x7f) return null;
        }
        return ModelLocator.isGguf(n) ? n : null;   // so a partial push (*.gguf.part) is never a name
    }

    /** The persisted choice: null when there is no setting file, or it does not hold a valid name. */
    public static String read(File filesDir) {
        File f = new File(filesDir, SETTING_FILE);
        if (!f.isFile()) return null;
        try {
            return validName(Text.read(f));
        } catch (IOException e) {
            return null;
        }
    }

    static void write(File filesDir, String name) throws IOException {
        String n = validName(name);
        if (n == null) throw new IOException("not a model file name: " + name);
        Text.writeAtomic(new File(filesDir, SETTING_FILE), n + "\n");
    }

    static void clear(File filesDir) throws IOException {
        File f = new File(filesDir, SETTING_FILE);
        if (f.exists() && !f.delete()) throw new IOException("cannot delete " + f);
    }

    /** Loads and unloads the native model (Engine: the JNI; tests: a fake that records the calls). */
    public interface Loader {
        /** Drop the resident model and its context (KV cache). */
        void unload();
        /** Load {@code model} with a context of {@code ctxRequested}; returns the load time in ms. Throws on failure. */
        long load(File model, int ctxRequested) throws IOException;
    }

    /** What is resident. One per Engine; touched on the engine's executor thread only. */
    public static final class Slot {
        String loadedPath;               // null: nothing loaded
        int loadedCtx;

        public String loadedPath() { return loadedPath; }
        public int loadedCtx() { return loadedCtx; }
    }

    /** One {@link #ensure} call's outcome. */
    public static final class Outcome {
        public String name, path, previous;
        public long bytes, loadMs;
        public boolean loaded;           // a load happened in this call
        public boolean switched;         // a different model was resident before (it was unloaded first)
        public boolean conversationReset;
    }

    /**
     * Makes {@code preferred} (or {@link ModelLocator#pick}'s fallback when it is null or absent) resident with a
     * context of {@code ctxRequested}. Nothing happens when that file with that context is already resident.
     * Otherwise: unload the resident model (if any); if it was a different file, reset the conversation; then load.
     * A failed load leaves nothing resident (the slot is empty) and throws.
     */
    public static Outcome ensure(Slot slot, File modelsDir, String preferred, int ctxRequested, Loader loader, Runnable resetConversation)
            throws IOException {
        String name = ModelLocator.pick(modelsDir.list(), preferred);
        if (name == null) throw new IOException("no .gguf model in " + modelsDir + " (run push-model.sh, see README)");
        File f = new File(modelsDir, name);
        Outcome o = new Outcome();
        o.name = name;
        o.path = f.getPath();
        o.bytes = f.length();
        o.previous = slot.loadedPath;
        if (o.path.equals(slot.loadedPath) && ctxRequested == slot.loadedCtx) return o;
        if (!f.canRead()) throw new IOException("cannot read " + f);
        if (slot.loadedPath != null) {
            o.switched = !o.path.equals(slot.loadedPath);
            loader.unload();
            slot.loadedPath = null;
            slot.loadedCtx = 0;
            if (o.switched) {
                resetConversation.run();
                o.conversationReset = true;
            }
        }
        o.loadMs = loader.load(f, ctxRequested);
        o.loaded = true;
        slot.loadedPath = o.path;
        slot.loadedCtx = ctxRequested;
        return o;
    }

    /** Before a reply: the persisted choice (or the default) resident with {@code ctxRequested}. */
    public static Outcome ensureChosen(Slot slot, File filesDir, File modelsDir, int ctxRequested, Loader loader, Runnable resetConversation)
            throws IOException {
        return ensure(slot, modelsDir, read(filesDir), ctxRequested, loader, resetConversation);
    }

    /** The {@code model} extra's outcome (files/last-model.json). */
    public static final class Selection {
        public String requested = "";
        public String error;             // null: done
        public boolean reset;            // the extra was RESET: back to the default
        public String setting;           // the persisted choice afterwards (null: none = the default)
        public Outcome outcome;          // null when refused before loading
        public long atMs;

        public boolean ok() { return error == null; }

        public String toJson() {
            Outcome o = outcome;
            return "{\n  \"requested\": " + RunReport.quote(requested)
                    + ",\n  \"ok\": " + ok()
                    + ",\n  \"error\": " + (error == null ? "null" : RunReport.quote(error))
                    + ",\n  \"reset_to_default\": " + reset
                    + ",\n  \"setting\": " + (setting == null ? "null" : RunReport.quote(setting))
                    + ",\n  \"model\": " + (o == null ? "null" : RunReport.quote(o.name))
                    + ",\n  \"model_path\": " + (o == null ? "null" : RunReport.quote(o.path))
                    + ",\n  \"model_bytes\": " + (o == null ? 0 : o.bytes)
                    + ",\n  \"previous\": " + (o == null || o.previous == null ? "null" : RunReport.quote(o.previous))
                    + ",\n  \"loaded\": " + (o != null && o.loaded)
                    + ",\n  \"switched\": " + (o != null && o.switched)
                    + ",\n  \"conversation_reset\": " + (o != null && o.conversationReset)
                    + ",\n  \"load_ms\": " + (o == null ? 0 : o.loadMs)
                    + ",\n  \"at_ms\": " + atMs + "\n}\n";
        }
    }

    /**
     * The {@code model} extra: {@link #RESET} clears the setting and loads the default; otherwise {@code extra} must
     * be a {@link #validName} of a file that exists in models/. It is made resident first ({@link #ensure}: unload,
     * conversation reset, load) and persisted only when that worked. A refused or failed selection leaves the setting
     * as it was. Never throws: the error is in the result.
     */
    public static Selection select(String extra, Slot slot, File filesDir, File modelsDir, int ctxRequested, Loader loader,
                                   Runnable resetConversation) {
        Selection s = new Selection();
        s.requested = extra == null ? "" : extra;
        s.setting = read(filesDir);
        String trimmed = extra == null ? "" : extra.trim();
        String name = null;
        if (trimmed.equals(RESET)) {
            s.reset = true;
        } else {
            name = validName(trimmed);
            if (name == null) { s.error = "not a model file name (a plain *.gguf name in models/, no path): " + s.requested; return s; }
            if (!new File(modelsDir, name).isFile()) { s.error = "no such model in " + modelsDir + ": " + name; return s; }
        }
        try {
            if (s.reset) {
                clear(filesDir);         // first, so ensure's pick ignores it; the default needs no load to be valid
                s.setting = null;
            }
            s.outcome = ensure(slot, modelsDir, name, ctxRequested, loader, resetConversation);
            if (!s.reset) { write(filesDir, name); s.setting = name; }
        } catch (IOException | RuntimeException e) {
            s.error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            s.setting = read(filesDir);
        }
        return s;
    }
}
