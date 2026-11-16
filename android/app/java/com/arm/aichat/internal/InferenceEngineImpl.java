package com.arm.aichat.internal;

/**
 * Plain-Java stand-in for upstream's Kotlin {@code InferenceEngineImpl}
 * (llama.cpp examples/llama.android/lib/src/main/java/com/arm/aichat/internal/InferenceEngineImpl.kt).
 * It keeps the same package and class name so the JNI symbols in upstream's ai_chat.cpp
 * ({@code Java_com_arm_aichat_internal_InferenceEngineImpl_*}) bind with no renaming.
 *
 * Only the native declarations are kept; upstream's coroutine/state-machine layer is replaced by
 * {@code com.basicly.Engine}. The native side keeps global state, so every call must come from ONE
 * thread (Engine's single-thread executor), exactly as upstream's limitedParallelism(1) dispatcher.
 */
public final class InferenceEngineImpl {
    /** {@code System.loadLibrary} name: upstream's CMake project is "ai-chat" -> libai-chat.so. */
    public static final String LIBRARY = "ai-chat";

    public native void init(String nativeLibDir);
    public native int load(String modelPath);
    public native int prepare();
    public native String systemInfo();
    public native String benchModel(int pp, int tg, int pl, int nr);
    public native int processSystemPrompt(String systemPrompt);
    public native int processUserPrompt(String userPrompt, int predictLength);
    /** Next piece of text; "" while a multi-byte UTF-8 char is incomplete; null at end-of-generation. */
    public native String generateNextToken();
    /** basicly patch (patches/ai_chat-prompt-token-count.patch): tokens decoded by the last processUserPrompt. */
    public native int lastPromptTokenCount();
    /**
     * basicly patch (patches/ai_chat-sampler-grammar-and-chat.patch): rebuild the sampler with temperature
     * {@code temp} and, when {@code gbnf} is non-null and non-empty, that GBNF grammar (fresh grammar state).
     * 0 = ok, 1 = llama.cpp rejected the grammar (the old sampler is kept).
     */
    public native int setSampler(String gbnf, float temp);
    /**
     * basicly patch: the whole conversation through the model's chat template (+ generation prompt), the
     * prefix shared with the KV cache reused; then generateNextToken() streams at most {@code nPredict}
     * tokens. 0 = ok, 1 = bad arguments, 2 = decode failed, 3 = does not fit the context.
     */
    public native int processChat(String[] roles, String[] contents, int nPredict);
    /** basicly patch: prompt tokens the last processChat reused from the KV cache (lastPromptTokenCount = decoded). */
    public native int lastPromptCachedTokens();
    /**
     * basicly patch (patches/ai_chat-stop-reason.patch): why the last reply stopped. 0 = still running /
     * stopped by the caller, 1 = EOG, 3 = nPredict. (2 was the removed line-end-EOG rule; no longer produced.)
     */
    public native int lastStopReason();
    /**
     * basicly patch (patches/ai_chat-tunable-context.patch): the context size in tokens that the NEXT
     * {@link #prepare} creates (default 8192). 0 = ok, 1 = too small (< 256; unchanged).
     */
    public native int setContextSize(int nCtx);
    /** basicly patch: the context length the loaded model was trained with (0: no model loaded). */
    public native int trainedContextSize();
    /** basicly patch: the current context's size in tokens (0 before prepare / after unload). */
    public native int contextSize();
    /**
     * basicly patch: how many tokens {@link #processChat} would put in the context for this conversation
     * (chat template and generation prompt included), without decoding; -1 on bad arguments / no context.
     */
    public native int chatTokenCount(String[] roles, String[] contents);
    /**
     * basicly patch (patches/ai_chat-unthinking-prompt.patch): 1 when the last processChat/chatTokenCount prompt
     * ended with the empty think block that puts a hybrid thinking model (Qwen3) in non-thinking mode, else 0.
     */
    public native int thinkingOff();
    public native void unload();
    public native void shutdown();
}
