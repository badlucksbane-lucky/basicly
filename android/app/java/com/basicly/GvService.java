package com.basicly;

import android.app.Service;
import android.content.Intent;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Process;
import android.os.RemoteException;
import android.os.SystemClock;
import android.util.Log;

import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The isolated Graphviz process (manifest: android:process=":gv", android:isolatedProcess="true"). It runs
 * as its own throw-away uid with no access to the app's files, network or other permissions, and it is the
 * only process that loads libbasicly-gv.so. A model-written diagram is hostile input; whatever Graphviz does
 * with it happens here, not next to the 2 GB model.
 *
 * One request at a time, on one worker thread (Graphviz has global state). While a layout runs, a watchdog
 * checks every {@link #TICK_MS} ms; past the request's timeout, or past its memory cap (RSS growth), it
 * answers "timeout" / "memory" and kills this process: native code cannot be interrupted, so the process is
 * the unit of cancellation. The system restarts the service for the next request (the client is still bound).
 * After a "fatal" result (graphviz_exit was called, see basicly_gv.c) the process also ends itself.
 *
 * Binder protocol (no AIDL; {@link GvClient} is the only client):
 *   LAYOUT (oneway): dot bytes, int[]{bytes, nodes, edges, label}, timeout ms, memory MB, the reply binder
 *          -> REPLY (oneway) on the reply binder: kind, messages bytes, xdot bytes (or null), ms
 *   PING: -> pid, uid, isolated, init rc, the library version
 */
public final class GvService extends Service {
    static final String TAG = "basicly-gv";
    static final String DESCRIPTOR = "com.basicly.GvService";
    static final String REPLY_DESCRIPTOR = "com.basicly.GvService.Reply";
    static final int LAYOUT = IBinder.FIRST_CALL_TRANSACTION;
    static final int PING = IBinder.FIRST_CALL_TRANSACTION + 1;
    static final int REPLY = IBinder.FIRST_CALL_TRANSACTION + 2;
    static final long TICK_MS = 25;
    static final long PAGE_KB = Math.max(1, android.system.Os.sysconf(android.system.OsConstants._SC_PAGESIZE) / 1024);

    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> new Thread(r, "gv-layout"));
    private int initRc = -1;
    private String version = "?";
    private String loadError;

    @Override public void onCreate() {
        super.onCreate();
        try {
            System.loadLibrary(GvNative.LIBRARY);
            initRc = GvNative.init();
            version = new String(GvNative.version(), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            loadError = t.toString();
            Log.e(TAG, "cannot load " + GvNative.LIBRARY, t);
        }
        Log.i(TAG, "gv process up: pid " + Process.myPid() + " uid " + Process.myUid() + " isolated " + Process.isIsolated()
                + ", " + version + ", init " + initRc);
    }

    @Override public IBinder onBind(Intent intent) { return binder; }

    private final Binder binder = new Binder() {
        @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
            if (code == PING) {
                data.enforceInterface(DESCRIPTOR);
                reply.writeInt(Process.myPid());
                reply.writeInt(Process.myUid());
                reply.writeInt(Process.isIsolated() ? 1 : 0);
                reply.writeInt(initRc);
                reply.writeString(loadError != null ? "error: " + loadError : version);
                return true;
            }
            if (code != LAYOUT) return super.onTransact(code, data, reply, flags);
            data.enforceInterface(DESCRIPTOR);
            byte[] dot = data.createByteArray();
            int[] lim = data.createIntArray();
            long timeoutMs = data.readLong();
            long memoryMb = data.readLong();
            IBinder cb = data.readStrongBinder();
            if (dot == null || lim == null || lim.length != 4 || cb == null) return true;
            worker.execute(() -> run(dot, lim, timeoutMs, memoryMb, cb));
            return true;
        }
    };

    private void run(byte[] dot, int[] lim, long timeoutMs, long memoryMb, IBinder cb) {
        if (loadError != null) { send(cb, "unavailable", loadError, null, 0); return; }
        AtomicBoolean answered = new AtomicBoolean();
        long t0 = SystemClock.elapsedRealtime();
        long rss0 = rssKb();
        Thread watchdog = new Thread(() -> {
            try {
                for (;;) {
                    Thread.sleep(TICK_MS);
                    long ms = SystemClock.elapsedRealtime() - t0;
                    long grown = rssKb() - rss0;
                    String kind = null, why = null;
                    if (ms > timeoutMs) { kind = "timeout"; why = "layout still running after " + ms + " ms (limit " + timeoutMs + ")"; }
                    else if (memoryMb > 0 && grown > memoryMb * 1024) { kind = "memory"; why = "layout grew the process by " + (grown / 1024) + " MB (limit " + memoryMb + ")"; }
                    if (kind == null) continue;
                    if (answered.compareAndSet(false, true)) {
                        Log.w(TAG, kind + ": " + why + "; killing the gv process (pid " + Process.myPid() + ")");
                        send(cb, kind, why, null, ms);
                    }
                    die();
                    return;
                }
            } catch (InterruptedException done) {
                // the layout finished first
            }
        }, "gv-watchdog");
        watchdog.setDaemon(true);
        watchdog.start();
        byte[][] r;
        try {
            r = GvNative.layoutXdot(dot, lim[0], lim[1], lim[2], lim[3]);
        } catch (Throwable t) {
            r = new byte[][]{"fatal".getBytes(StandardCharsets.UTF_8), t.toString().getBytes(StandardCharsets.UTF_8), null};
        }
        watchdog.interrupt();
        long ms = SystemClock.elapsedRealtime() - t0;
        String kind = r == null || r[0] == null ? "fatal" : new String(r[0], StandardCharsets.UTF_8);
        String msgs = r == null || r[1] == null ? "" : new String(r[1], StandardCharsets.UTF_8);
        byte[] xdot = r == null ? null : r[2];
        if (answered.compareAndSet(false, true)) send(cb, kind, msgs, xdot, ms);
        int poisoned;
        try { poisoned = GvNative.poisoned(); } catch (Throwable t) { poisoned = 1; }
        if (poisoned != 0) {
            Log.w(TAG, "graphviz state lost (" + kind + "): ending the gv process so the next diagram gets a fresh one");
            die();
        }
    }

    private static void send(IBinder cb, String kind, String msgs, byte[] xdot, long ms) {
        Parcel p = Parcel.obtain();
        try {
            p.writeInterfaceToken(REPLY_DESCRIPTOR);
            p.writeString(kind);
            p.writeByteArray(msgs.getBytes(StandardCharsets.UTF_8));
            p.writeByteArray(xdot);
            p.writeLong(ms);
            cb.transact(REPLY, p, null, IBinder.FLAG_ONEWAY);
        } catch (RemoteException | RuntimeException e) {
            Log.w(TAG, "cannot answer the client: " + e);
        } finally {
            p.recycle();
        }
    }

    /** Let the oneway reply leave, then end this process (the client sees binderDied; the service restarts). */
    private static void die() {
        SystemClock.sleep(50);
        Process.killProcess(Process.myPid());
    }

    /** This process's resident set, from /proc/self/statm (pages). */
    static long rssKb() {
        try (FileInputStream in = new FileInputStream("/proc/self/statm")) {
            byte[] b = new byte[128];
            int n = in.read(b);
            if (n <= 0) return 0;
            String[] f = new String(b, 0, n, StandardCharsets.US_ASCII).trim().split("\\s+");
            return Long.parseLong(f[1]) * PAGE_KB;
        } catch (IOException | RuntimeException e) {
            return 0;
        }
    }
}
