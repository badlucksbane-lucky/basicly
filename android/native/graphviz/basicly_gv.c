/* basicly_gv.c -- libbasicly-gv.so: Graphviz's dot layout + xdot output for basicly's G channel (M4).
 *
 * Loaded ONLY inside the app's isolated ":gv" service process (GvService, android:isolatedProcess), never in
 * the process that holds the model: a runaway layout is stopped by killing that process (GvService's
 * watchdog), and whatever Graphviz does, it does without access to the app's files.
 *
 * JNI (class com.basicly.GvNative):
 *   int      init()                         stdout/stderr -> a non-blocking pipe this file drains (Graphviz writes
 *                                           some messages straight to stderr); file loading off. 0 = ok.
 *   byte[][] layoutXdot(byte[] dot, int maxBytes, int maxNodes, int maxEdges, int maxLabel)
 *            -> { kind, messages, xdot }   kind: ok | syntax | limit | layout | render | fatal
 *               messages: every agerr error/warning (and anything written to stdout/stderr), bounded
 *               xdot: the laid-out graph in Graphviz's "xdot" format (only for ok), else null
 *   int      poisoned()                     1 after a "fatal" call: Graphviz's global state can no longer be
 *                                           trusted, the process must be recycled (GvService does)
 *   byte[]   version()                      "graphviz <version>"
 *
 * Calls are serialised (a mutex here; GvService also runs them on one worker thread). Each call creates
 * and frees its own GVC_t context (builtins only: dot_layout + core, demand_loading 0: no dlopen, no
 * config file) and graph, so nothing carries over from one diagram to the next.
 *
 * Nothing calls exit(): patches/graphviz/graphviz-no-exit.patch turns graphviz_exit() (and flex's fatal
 * error) into basicly_gv_exit(), which longjmps back to layoutXdot and reports "fatal".
 */
#include "config.h"

#include <jni.h>
#include <errno.h>
#include <fcntl.h>
#include <pthread.h>
#include <setjmp.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#include <gvc/gvc.h>
#include <gvc/gvplugin.h>
#include <cgraph/cgraph.h>

/* lib/common/globals.h: non-NULL means "running as a server": safefile() then refuses every file, so no
 * attribute (image, shapefile, imagepath, an HTML <IMG>) can make Graphviz open one. */
extern char *HTTPServerEnVar;

extern gvplugin_library_t gvplugin_dot_layout_LTX_library;
extern gvplugin_library_t gvplugin_core_LTX_library;

static const lt_symlist_t builtins[] = {
    {"gvplugin_dot_layout_LTX_library", &gvplugin_dot_layout_LTX_library},
    {"gvplugin_core_LTX_library", &gvplugin_core_LTX_library},
    {0, 0},
};

#define MSG_MAX 4096
static char msg[MSG_MAX + 1];
static size_t msg_len;
static int msg_cut;

static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
static jmp_buf *exit_jmp;          /* set while a call is inside Graphviz */
static int exit_status;
static int poisoned;               /* a call ended through basicly_gv_exit */
static int stdio_rd = -1;          /* read end of the pipe that replaced fds 1 and 2 */

static void msg_add(const char *s, size_t n) {
    if (msg_len + n > MSG_MAX) { n = MSG_MAX - msg_len; msg_cut = 1; }
    memcpy(msg + msg_len, s, n);
    msg_len += n;
    msg[msg_len] = 0;
}

static void msg_addf(const char *fmt, ...) {
    char b[512];
    va_list a;
    va_start(a, fmt);
    int n = vsnprintf(b, sizeof b, fmt, a);
    va_end(a);
    if (n > 0) msg_add(b, (size_t)n < sizeof b ? (size_t)n : sizeof b - 1);
}

/* agseterrf hook: every error and warning Graphviz reports through agerr (it calls this with the
 * "Error"/"Warning" prefix, ": ", then the message, as separate pieces). */
static int capture(char *m) {
    msg_add(m, strlen(m));
    return 0;
}

/* what Graphviz wrote straight to stdout/stderr since the last drain */
static void drain_stdio(void) {
    if (stdio_rd < 0) return;
    fflush(stdout);
    fflush(stderr);
    clearerr(stdout);
    clearerr(stderr);
    char b[1024];
    int first = 1;
    for (;;) {
        ssize_t n = read(stdio_rd, b, sizeof b);
        if (n <= 0) break;            /* EAGAIN: empty */
        if (first) { msg_add("[stdio] ", 8); first = 0; }
        msg_add(b, (size_t)n);
    }
}

void basicly_gv_exit(int status) {
    if (exit_jmp) { exit_status = status; longjmp(*exit_jmp, 1); }
    abort();                          /* outside a call: cannot happen; never exit() */
}

static jbyteArray bytes(JNIEnv *env, const char *s, size_t n) {
    jbyteArray a = (*env)->NewByteArray(env, (jsize)n);
    if (a && n) (*env)->SetByteArrayRegion(env, a, 0, (jsize)n, (const jbyte *)s);
    return a;
}

static int label_attr(const char *name) { return strstr(name, "label") != NULL; }

/* the longest "label"-ish attribute value (label, xlabel, headlabel, taillabel ...) of g, its subgraphs,
 * nodes and edges; *where gets the attribute's name */
static size_t longest_label(Agraph_t *g, const char **where) {
    size_t best = 0;
    for (int kind = AGRAPH; kind <= AGEDGE; kind++) {
        for (Agsym_t *s = agnxtattr(agroot(g), kind, NULL); s; s = agnxtattr(agroot(g), kind, s)) {
            if (!label_attr(s->name)) continue;
            size_t d = s->defval ? strlen(s->defval) : 0;
            if (d > best) { best = d; *where = s->name; }
        }
    }
    for (Agnode_t *n = agfstnode(g); n; n = agnxtnode(g, n)) {
        for (Agsym_t *s = agnxtattr(agroot(g), AGNODE, NULL); s; s = agnxtattr(agroot(g), AGNODE, s)) {
            if (!label_attr(s->name)) continue;
            size_t l = strlen(agxget(n, s));
            if (l > best) { best = l; *where = s->name; }
        }
        for (Agedge_t *e = agfstout(g, n); e; e = agnxtout(g, e)) {
            for (Agsym_t *s = agnxtattr(agroot(g), AGEDGE, NULL); s; s = agnxtattr(agroot(g), AGEDGE, s)) {
                if (!label_attr(s->name)) continue;
                size_t l = strlen(agxget(e, s));
                if (l > best) { best = l; *where = s->name; }
            }
        }
    }
    return best;
}

static size_t longest_graph_label(Agraph_t *g, const char **where) {
    size_t best = 0;
    for (Agsym_t *s = agnxtattr(agroot(g), AGRAPH, NULL); s; s = agnxtattr(agroot(g), AGRAPH, s)) {
        if (!label_attr(s->name)) continue;
        size_t l = strlen(agxget(g, s));
        if (l > best) { best = l; *where = s->name; }
    }
    for (Agraph_t *sg = agfstsubg(g); sg; sg = agnxtsubg(sg)) {
        const char *w = NULL;
        size_t l = longest_graph_label(sg, &w);
        if (l > best) { best = l; *where = w; }
    }
    return best;
}

JNIEXPORT jint JNICALL Java_com_basicly_GvNative_init(JNIEnv *env, jclass c) {
    (void)env; (void)c;
    pthread_mutex_lock(&lock);
    int rc = 0;
    if (stdio_rd < 0) {
        int p[2];
        if (pipe2(p, O_NONBLOCK | O_CLOEXEC) != 0) rc = errno ? errno : -1;
        else {
            /* a full pipe drops further writes (EAGAIN) instead of blocking Graphviz */
            if (dup2(p[1], 1) < 0 || dup2(p[1], 2) < 0) rc = errno ? errno : -1;
            close(p[1]);
            stdio_rd = p[0];
            setvbuf(stdout, NULL, _IONBF, 0);
        }
    }
    HTTPServerEnVar = (char *)"basicly";
    pthread_mutex_unlock(&lock);
    return rc;
}

JNIEXPORT jint JNICALL Java_com_basicly_GvNative_poisoned(JNIEnv *env, jclass c) {
    (void)env; (void)c;
    return poisoned;
}

JNIEXPORT jbyteArray JNICALL Java_com_basicly_GvNative_version(JNIEnv *env, jclass c) {
    (void)c;
    const char *v = "graphviz " PACKAGE_VERSION;
    return bytes(env, v, strlen(v));
}

JNIEXPORT jobjectArray JNICALL Java_com_basicly_GvNative_layoutXdot(JNIEnv *env, jclass c, jbyteArray jdot,
        jint maxBytes, jint maxNodes, jint maxEdges, jint maxLabel) {
    (void)c;
    jclass byteArr = (*env)->FindClass(env, "[B");
    if (!byteArr) return NULL;
    jobjectArray out = (*env)->NewObjectArray(env, 3, byteArr, NULL);
    if (!out) return NULL;
    jsize n = jdot ? (*env)->GetArrayLength(env, jdot) : 0;

    pthread_mutex_lock(&lock);
    msg_len = 0; msg[0] = 0; msg_cut = 0;
    const char *volatile kind = "ok";
    char *volatile xdot = NULL;
    volatile size_t xlen = 0;
    char *volatile src = NULL;
    GVC_t *volatile gvc = NULL;
    Agraph_t *volatile g = NULL;
    volatile int laid_out = 0;
    jmp_buf jb;

    if (poisoned) {
        kind = "fatal";
        msg_addf("graphviz state lost after an earlier failure; the process must restart\n");
        goto done;
    }
    if (maxBytes > 0 && n > maxBytes) {
        kind = "limit";
        msg_addf("too big: %d bytes (limit %d)\n", (int)n, (int)maxBytes);
        goto done;
    }
    src = malloc((size_t)n + 1);
    if (!src) { kind = "limit"; msg_addf("out of memory\n"); goto done; }
    if (n) (*env)->GetByteArrayRegion(env, jdot, 0, n, (jbyte *)src);
    src[n] = 0;
    if (strlen(src) != (size_t)n) {
        kind = "syntax";
        msg_addf("the diagram contains a NUL byte\n");
        goto done;
    }

    if (setjmp(jb)) {
        /* graphviz_exit (out of memory, an internal error) or flex's fatal error: nothing below can be
         * freed safely, and Graphviz's globals may be half-updated */
        exit_jmp = NULL;
        poisoned = 1;
        kind = "fatal";
        msg_addf("graphviz stopped (exit status %d)\n", exit_status);
        g = NULL; gvc = NULL; xdot = NULL;
        goto done;
    }
    exit_jmp = &jb;

    HTTPServerEnVar = (char *)"basicly";
    agseterr(AGWARN);
    agseterrf(capture);
    agreseterrors();

    gvc = gvContextPlugins(builtins, 0);
    if (!gvc) { kind = "layout"; msg_addf("no graphviz context\n"); goto free_all; }
    g = agmemread(src);
    if (!g) {
        kind = "syntax";
        if (msg_len == 0) msg_addf("syntax error\n");
        goto free_all;
    }
    {
        int nn = agnnodes(g), ne = agnedges(g);
        const char *where = "label", *gw = NULL;
        size_t ll = longest_label(g, &where);
        size_t gl = longest_graph_label(g, &gw);
        if (gl > ll) { ll = gl; where = gw; }
        if (maxNodes > 0 && nn > maxNodes) {
            kind = "limit"; msg_addf("too many nodes: %d (limit %d)\n", nn, (int)maxNodes); goto free_all;
        }
        if (maxEdges > 0 && ne > maxEdges) {
            kind = "limit"; msg_addf("too many edges: %d (limit %d)\n", ne, (int)maxEdges); goto free_all;
        }
        if (maxLabel > 0 && ll > (size_t)maxLabel) {
            kind = "limit"; msg_addf("%s too long: %d bytes (limit %d)\n", where, (int)ll, (int)maxLabel); goto free_all;
        }
    }
    if (gvLayout(gvc, g, "dot") != 0) {
        kind = "layout";
        if (msg_len == 0) msg_addf("layout failed\n");
        goto free_all;
    }
    laid_out = 1;
    {
        char *data = NULL;
        size_t len = 0;
        if (gvRenderData(gvc, g, "xdot", &data, &len) != 0 || !data) {
            kind = "render";
            if (msg_len == 0) msg_addf("xdot output failed\n");
        } else {
            xdot = malloc(len ? len : 1);
            if (xdot) { memcpy(xdot, data, len); xlen = len; }
            else { kind = "render"; msg_addf("out of memory\n"); }
        }
        if (data) gvFreeRenderData(data);
    }

free_all:
    if (laid_out) gvFreeLayout(gvc, g);
    if (g) agclose(g);
    if (gvc) gvFreeContext(gvc);
    g = NULL; gvc = NULL;
    exit_jmp = NULL;

done:
    drain_stdio();
    if (msg_cut) msg_addf("...");
    {
        const char *k = kind;
        (*env)->SetObjectArrayElement(env, out, 0, bytes(env, k, strlen(k)));
        (*env)->SetObjectArrayElement(env, out, 1, bytes(env, msg, msg_len));
        if (xdot && strcmp(k, "ok") == 0) (*env)->SetObjectArrayElement(env, out, 2, bytes(env, xdot, xlen));
    }
    free(xdot);
    free(src);
    pthread_mutex_unlock(&lock);
    return out;
}
