package com.basicly;

/**
 * libbasicly-gv.so (native/graphviz/basicly_gv.c): Graphviz's dot layout + xdot output. Loaded only in the
 * isolated :gv process ({@link GvService}); never in the app's main process, which holds the model.
 */
final class GvNative {
    static final String LIBRARY = "basicly-gv";

    private GvNative() {}

    /** stdout/stderr -> a pipe the library drains into each call's messages; file loading off. 0 = ok. */
    static native int init();

    /** {kind, messages, xdot}: kind ok | syntax | limit | layout | render | fatal; xdot only for ok. */
    static native byte[][] layoutXdot(byte[] dot, int maxBytes, int maxNodes, int maxEdges, int maxLabel);

    /** 1 after a "fatal" call (Graphviz's state can no longer be trusted: the process must restart). */
    static native int poisoned();

    static native byte[] version();
}
