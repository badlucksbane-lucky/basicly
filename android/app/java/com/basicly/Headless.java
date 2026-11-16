package com.basicly;

/**
 * Intent-handling rules for
 * `am start -n com.basicly/.HeadlessActivity --es prompt "<question>" [--ez no_grammar true] [--ez open true]
 * [--ez yes true] [--ei max_tokens N] [--ei n_ctx N] [--ez new_conversation true] [--ez mute true]
 * [--ez cancel true] [--ez voice true] [--es voice_test EVENT] [--es tts_test init_error|retry] [--es model NAME]`. Pure Java so it
 * is unit-tested on a plain JVM (tests/run.sh).
 */
public final class Headless {
    public static final String EXTRA_PROMPT = "prompt";
    /** --ei max_tokens N (BASICLY_MAX_TOKENS); n_predict is M1's name for it, still accepted. */
    public static final String EXTRA_MAX_TOKENS = "max_tokens";
    public static final String EXTRA_N_PREDICT = "n_predict";
    /** --ez no_grammar true = BASICLY_NO_GRAMMAR=1 */
    public static final String EXTRA_NO_GRAMMAR = "no_grammar";
    /** --ez open true = BASICLY_OPEN=1: answer even when nothing matches */
    public static final String EXTRA_OPEN = "open";
    /** --ez yes true = BASICLY_YES=1: tools that change something run without asking */
    public static final String EXTRA_YES = "yes";
    /** --ez new_conversation true: forget the conversation history first (with or without a prompt) */
    public static final String EXTRA_NEW_CONVERSATION = "new_conversation";
    /** --ei n_ctx N: the context size in tokens (the model is reloaded when it changes) */
    public static final String EXTRA_N_CTX = "n_ctx";
    /** --ez static_grammar true: use grammar/lines.gbnf as it is (no per-question tool narrowing) */
    public static final String EXTRA_STATIC_GRAMMAR = "static_grammar";
    /** --ez no_tool_first true: do not force a tool call when search found tools but no passage */
    public static final String EXTRA_NO_TOOL_FIRST = "no_tool_first";
    /** --ez mute true = BASICLY_MUTE=1: S lines are shown and logged, not spoken (also sets the UI's toggle) */
    public static final String EXTRA_MUTE = "mute";
    /** --ez cancel true: stop the running question (and any queued behind it) now; works without a prompt */
    public static final String EXTRA_CANCEL = "cancel";
    /** --ez voice true: start listening as the mic button does (no permission prompt headless: denied is reported) */
    public static final String EXTRA_VOICE = "voice";
    /** --es voice_test EVENT: simulate one recognizer event (see VoiceText.parseHook) through the real handlers */
    public static final String EXTRA_VOICE_TEST = "voice_test";
    /** --es tts_test init_error|retry: TextToSpeech test hook (an init failure through the real handler; retry init) */
    public static final String EXTRA_TTS_TEST = "tts_test";
    /** M4 test extras (no model involved): --es dot "<DOT>" / --es dot_file NAME draw one diagram through the G
     *  channel's checks + renderer (files/last-dot.json); --es gv_raw "<DOT>" sends it straight to the :gv
     *  process with no Java checks (files/last-gvraw.json); --ei gv_fuzz N [--el gv_seed S] runs the fuzz set. */
    /** --es model NAME: load models/NAME (a plain *.gguf name, never a path) and keep it as the choice; "default"
     *  goes back to the default model (ModelChoice.select). Runs before the prompt of the same intent. */
    public static final String EXTRA_MODEL = "model";
    /** --ez no_diagram_first true: a question asking for a diagram is not forced into one (ToolGrammar.requireDiagram) */
    public static final String EXTRA_NO_DIAGRAM_FIRST = "no_diagram_first";
    public static final String EXTRA_DOT = "dot";
    public static final String EXTRA_DOT_FILE = "dot_file";
    public static final String EXTRA_GV_RAW = "gv_raw";
    public static final String EXTRA_GV_FUZZ = "gv_fuzz";
    public static final String EXTRA_GV_SEED = "gv_seed";
    /** The most the fuzz extra runs in one go. */
    public static final int MAX_GV_FUZZ = 2000;
    public static final int DEFAULT_N_PREDICT = Basicly.DEFAULT_MAX_TOKENS;
    public static final int MAX_N_PREDICT = 2048;
    public static final int DEFAULT_N_CTX = Basicly.DEFAULT_CONTEXT;
    /** The smallest context accepted; the largest is the model's trained context (applied by Engine). */
    public static final int MIN_N_CTX = 1024;

    private Headless() {}

    /** The prompt to run, or null when the extra is absent or only whitespace. */
    public static String promptFrom(String extra) {
        if (extra == null) return null;
        String p = extra.trim();
        return p.isEmpty() ? null : p;
    }

    /** max tokens from the intent: missing/<=0 -> default, clamped to MAX_N_PREDICT. */
    public static int nPredict(int requested) {
        if (requested <= 0) return DEFAULT_N_PREDICT;
        return Math.min(requested, MAX_N_PREDICT);
    }

    /** max_tokens wins over n_predict when both are given (0 = absent). */
    public static int nPredict(int maxTokens, int nPredict) {
        return nPredict(maxTokens > 0 ? maxTokens : nPredict);
    }

    /** The context size from the intent: missing/<=0 -> default, else at least MIN_N_CTX. The upper bound
     *  is the model's trained context, see {@link #clampToTrained}. */
    public static int nCtx(int requested) {
        if (requested <= 0) return DEFAULT_N_CTX;
        return Math.max(requested, MIN_N_CTX);
    }

    /** The context actually used: {@code requested}, at most the model's trained context (when known, > 0). */
    public static int clampToTrained(int requested, int trained) {
        return trained > 0 ? Math.min(requested, trained) : requested;
    }

    /** The pipeline settings for a headless run (or the UI, with every flag false and 0 tokens). */
    public static Basicly.Settings settings(boolean noGrammar, boolean open, int maxTokens, int nPredict) {
        return settings(noGrammar, open, maxTokens, nPredict, 0);
    }

    public static Basicly.Settings settings(boolean noGrammar, boolean open, int maxTokens, int nPredict, int nCtx) {
        Basicly.Settings s = new Basicly.Settings();
        s.grammar = !noGrammar;
        s.open = open;
        s.maxTokens = nPredict(maxTokens, nPredict);
        s.contextSize = nCtx(nCtx);
        return s;
    }

    /** The confirmation hook for a headless run: the yes extra allows changing tools, else they are refused. */
    public static Tools.Confirm confirmFor(boolean yes) {
        return yes ? Tools.ALLOW : Tools.REFUSE;
    }

    /**
     * Whether an intent's prompt should run now. Not when the Activity is being re-created from saved
     * state (a config change re-delivers the same intent) or relaunched from Recents (Android replays
     * the original intent with its extras): either would silently re-run a prompt that already ran.
     */
    public static boolean shouldRun(String prompt, boolean restoredFromState, boolean launchedFromHistory) {
        return prompt != null && !restoredFromState && !launchedFromHistory;
    }

    /**
     * --es dot_file NAME: a file directly in the app's files dir (pushed there by a test), never a path: a name
     * with a '/' or that starts with '.' is refused (null).
     */
    public static String dotFileName(String extra) {
        if (extra == null) return null;
        String n = extra.trim();
        if (n.isEmpty() || n.contains("/") || n.contains("\\") || n.startsWith(".") || n.length() > 100) return null;
        return n;
    }

    /** --ei gv_fuzz N: 0/absent = no fuzz, else 1..MAX_GV_FUZZ. */
    public static int fuzzCount(int requested) {
        if (requested <= 0) return 0;
        return Math.min(requested, MAX_GV_FUZZ);
    }

    // ---- who may drive these extras ---------------------------------------------------------------

    /** Android's shell uid (adb shell, `am start`): AID_SHELL. */
    public static final int SHELL_APP_ID = 2000;
    /** UserHandle.PER_USER_RANGE: a uid is userId * this + appId. */
    public static final int PER_USER_RANGE = 100000;

    /**
     * MainActivity is exported (it is the launcher activity), so any installed app can start it with these
     * extras. They are honoured only when the launch came from the shell (adb, any user's shell uid: appId
     * 2000) or from this app itself ({@code myUid}). Every other uid, and an unknown one (-1, Process.INVALID_UID:
     * the platform would not say who launched it), opens the app normally with every extra ignored.
     * {@code launchedFromUid} comes from the platform (Activity.getLaunchedFromUid, ComponentCaller.getUid),
     * never from the intent itself, which the sender controls.
     */
    public static boolean extrasAllowed(int launchedFromUid, int myUid) {
        if (launchedFromUid < 0) return false;
        if (launchedFromUid % PER_USER_RANGE == SHELL_APP_ID) return true;
        return myUid >= 0 && launchedFromUid == myUid;
    }

    /** The same rule for the new_conversation extra: reset only on a fresh delivery of an intent that asks for it. */
    public static boolean shouldRun(boolean newConversation, boolean restoredFromState, boolean launchedFromHistory) {
        return newConversation && !restoredFromState && !launchedFromHistory;
    }
}
