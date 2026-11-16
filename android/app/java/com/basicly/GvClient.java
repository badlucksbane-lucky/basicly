package com.basicly;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import android.os.SystemClock;
import android.util.Log;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * The app side of {@link GvService}: a {@link Graphviz.Layout} that sends the DOT to the isolated :gv process
 * and waits for the answer, never longer than the request's timeout plus {@link #GRACE_MS}. Called on the
 * engine's executor thread (one diagram at a time); it never blocks the UI thread. If the process dies during
 * a call (killed by its watchdog, or crashed) the answer is the watchdog's own reply if it got out, else
 * "crashed"; the next call binds afresh (a new process at once, instead of the system's crash back-off). If no answer
 * comes at all (the process hung so badly its watchdog never ran), the client unbinds and binds again: an
 * isolated process is killed when its last binding goes.
 */
final class GvClient implements Graphviz.Layout {
    static final String TAG = "basicly";
    static final long CONNECT_MS = 8000;
    static final long GRACE_MS = 3000;

    private final Context app;
    private final Object lock = new Object();
    private IBinder service;            // guarded by lock
    private boolean bound;
    private volatile boolean needRebind;   // the process died: bind afresh before the next call
    private int connects;               // onServiceConnected count (1 + restarts)
    private int lastPid, lastUid;
    private boolean lastIsolated;
    private String lastVersion = "";

    GvClient(Context app) { this.app = app.getApplicationContext(); }

    private final ServiceConnection conn = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder b) {
            synchronized (lock) { service = b; connects++; lock.notifyAll(); }
            Log.i(TAG, "gv: connected to the :gv process (connection " + connects + ")");
        }
        @Override public void onServiceDisconnected(ComponentName name) {
            synchronized (lock) { service = null; needRebind = true; }
            Log.i(TAG, "gv: the :gv process went away (the system restarts it)");
        }
        @Override public void onBindingDied(ComponentName name) {
            Log.w(TAG, "gv: binding died; binding again");
            rebind();
        }
    };

    /** Bind now (starts the :gv process in the background so the first diagram does not wait for it). */
    void bind() {
        synchronized (lock) {
            if (bound) return;
            bound = app.bindService(new Intent(app, GvService.class), conn, Context.BIND_AUTO_CREATE);
            if (!bound) Log.e(TAG, "gv: bindService(GvService) failed");
        }
    }

    private void rebind() {
        synchronized (lock) {
            if (bound) { try { app.unbindService(conn); } catch (RuntimeException ignored) { } }
            bound = false;
            service = null;
        }
        bind();
    }

    int connects() { synchronized (lock) { return connects; } }

    private IBinder await(long ms) {
        long end = SystemClock.elapsedRealtime() + ms;
        synchronized (lock) {
            for (;;) {
                if (service != null && service.isBinderAlive()) return service;
                long left = end - SystemClock.elapsedRealtime();
                if (left <= 0) return null;
                try { lock.wait(Math.min(left, 100)); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return null; }
            }
        }
    }

    /** pid/uid/isolated of the :gv process, for the reports: "pid 123 uid 99012 isolated true graphviz 16.1.1". */
    String describe() {
        IBinder s = await(CONNECT_MS);
        if (s == null) return "not connected";
        Parcel d = Parcel.obtain(), r = Parcel.obtain();
        try {
            d.writeInterfaceToken(GvService.DESCRIPTOR);
            s.transact(GvService.PING, d, r, 0);
            lastPid = r.readInt(); lastUid = r.readInt(); lastIsolated = r.readInt() == 1;
            int init = r.readInt();
            lastVersion = r.readString();
            return "pid " + lastPid + " uid " + lastUid + " isolated " + lastIsolated + " init " + init + " " + lastVersion;
        } catch (RemoteException | RuntimeException e) {
            return "ping failed: " + e;
        } finally {
            d.recycle(); r.recycle();
        }
    }

    int lastPid() { return lastPid; }
    int lastUid() { return lastUid; }
    boolean lastIsolated() { return lastIsolated; }

    @Override public Graphviz.Outcome layout(byte[] dot, Graphviz.Limits l) {
        long t0 = SystemClock.elapsedRealtime();
        bind();
        synchronized (lock) {
            // The :gv process died since the last call (killed by its watchdog, or crashed). The system would
            // restart it itself, but with its crash back-off (10 s, then up to 30 min); a fresh binding gets a
            // fresh process now.
            if (service != null && !service.isBinderAlive() || service == null && connects > 0) needRebind = true;
        }
        if (needRebind) { needRebind = false; rebind(); }
        IBinder s = await(CONNECT_MS);
        if (s == null) return timed(new Graphviz.Outcome("unavailable", "the graphviz process did not start within " + CONNECT_MS + " ms", null), t0);
        BlockingQueue<Graphviz.Outcome> q = new ArrayBlockingQueue<>(4);
        Binder cb = new Binder() {
            @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
                if (code != GvService.REPLY) return false;
                data.enforceInterface(GvService.REPLY_DESCRIPTOR);
                String kind = data.readString();
                byte[] m = data.createByteArray();
                byte[] x = data.createByteArray();
                q.offer(new Graphviz.Outcome(kind == null ? "fatal" : kind, m == null ? "" : new String(m, StandardCharsets.UTF_8), x));
                return true;
            }
        };
        IBinder.DeathRecipient dr = () -> { needRebind = true; q.offer(new Graphviz.Outcome("crashed", "the graphviz process died", null)); };
        Parcel d = Parcel.obtain();
        try {
            s.linkToDeath(dr, 0);
            d.writeInterfaceToken(GvService.DESCRIPTOR);
            d.writeByteArray(dot);
            d.writeIntArray(new int[]{l.bytes, l.nodes, l.edges, l.label});
            d.writeLong(l.timeoutMs);
            d.writeLong(l.memoryMb);
            d.writeStrongBinder(cb);
            s.transact(GvService.LAYOUT, d, null, IBinder.FLAG_ONEWAY);
        } catch (RemoteException | RuntimeException e) {
            return timed(new Graphviz.Outcome("crashed", "cannot reach the graphviz process: " + e, null), t0);
        } finally {
            d.recycle();
        }
        Graphviz.Outcome o;
        try {
            o = q.poll(l.timeoutMs + GRACE_MS, TimeUnit.MILLISECONDS);
            // the watchdog's own reply and the death notice race: prefer the reply (it says why)
            if (o != null && "crashed".equals(o.kind)) {
                Graphviz.Outcome better = q.poll(200, TimeUnit.MILLISECONDS);
                if (better != null) o = better;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            o = new Graphviz.Outcome("crashed", "interrupted", null);
        }
        try { s.unlinkToDeath(dr, 0); } catch (RuntimeException ignored) { }
        // timeout / memory / fatal: the :gv process ends itself right after this reply. Do not send the next
        // diagram to it (it would die mid-call and look like a crash): bind afresh first.
        if (o != null && (o.kind.equals("timeout") || o.kind.equals("memory") || o.kind.equals("fatal") || o.kind.equals("crashed"))) needRebind = true;
        if (o == null) {
            Log.w(TAG, "gv: no answer in " + (l.timeoutMs + GRACE_MS) + " ms; dropping the :gv process");
            rebind();
            o = new Graphviz.Outcome("timeout", "no answer from the graphviz process within " + (l.timeoutMs + GRACE_MS) + " ms", null);
        }
        return timed(o, t0);
    }

    private static Graphviz.Outcome timed(Graphviz.Outcome o, long t0) {
        o.ms = SystemClock.elapsedRealtime() - t0;
        return o;
    }
}
