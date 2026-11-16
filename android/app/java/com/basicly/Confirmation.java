package com.basicly;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The confirm dialog's waiting logic ({@link Tools.Confirm} for the UI), pure Java so it is unit-tested on a
 * plain JVM. The pipeline thread (Engine's executor, never the UI thread) asks {@link Asker} to show the exact
 * tool call and waits for the answer: Allow -> ALLOW; Deny, back or dismiss -> DENY ("refused by user"); no
 * answer within the timeout -> DENY (the dialog is closed); cancelled (Stop) while waiting -> DENY; nobody to
 * ask (no screen) -> CANNOT_ASK, as headless without the yes extra.
 */
public final class Confirmation implements Tools.Confirm {
    /** How long the dialog waits for an answer before it counts as Deny. */
    public static final long DEFAULT_TIMEOUT_MS = 60_000;

    /** The dialog. Implemented by MainActivity (AlertDialog); tests use a fake. */
    public interface Asker {
        /**
         * Show {@code json} (the exact tool call) and call {@code answer} once with the user's choice, from any
         * thread. Returns false when it cannot ask (no Activity on screen): nothing is shown.
         */
        boolean show(String name, String json, Answer answer);
        /** Close the dialog without an answer (timeout or cancel). May be called after it is already gone. */
        void dismiss();
    }

    public interface Answer {
        void answer(boolean allow);
    }

    private final Asker asker;
    private final long timeoutMs;
    private final Basicly.Cancel cancel;
    private volatile String outcome = "";

    public Confirmation(Asker asker, long timeoutMs, Basicly.Cancel cancel) {
        this.asker = asker;
        this.timeoutMs = timeoutMs;
        this.cancel = cancel == null ? Basicly.NEVER : cancel;
    }

    /** What decided the last confirm: allow, deny, timeout, cancelled, no_screen, error. */
    public String outcome() { return outcome; }

    @Override public Tools.Decision confirm(String name, String json) {
        if (asker == null) { outcome = "no_screen"; return Tools.Decision.CANNOT_ASK; }
        if (cancel.cancelled()) { outcome = "cancelled"; return Tools.Decision.DENY; }
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<Boolean> got = new AtomicReference<>();
        boolean shown;
        try {
            shown = asker.show(name, json, allow -> {
                if (got.compareAndSet(null, allow)) done.countDown();     // only the first answer counts
            });
        } catch (RuntimeException e) {
            outcome = "error";
            return Tools.Decision.CANNOT_ASK;
        }
        if (!shown) { outcome = "no_screen"; return Tools.Decision.CANNOT_ASK; }
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        try {
            while (true) {
                long left = deadline - System.nanoTime();
                if (left <= 0) { got.compareAndSet(null, Boolean.FALSE); asker.dismiss(); if (outcome(got, "timeout")) return Tools.Decision.DENY; break; }
                if (done.await(Math.min(left, TimeUnit.MILLISECONDS.toNanos(100)), TimeUnit.NANOSECONDS)) break;
                if (cancel.cancelled()) { got.compareAndSet(null, Boolean.FALSE); asker.dismiss(); if (outcome(got, "cancelled")) return Tools.Decision.DENY; break; }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            asker.dismiss();
            outcome = "cancelled";
            return Tools.Decision.DENY;
        }
        boolean allow = Boolean.TRUE.equals(got.get());
        outcome = allow ? "allow" : "deny";
        return allow ? Tools.Decision.ALLOW : Tools.Decision.DENY;
    }

    /** Sets the outcome to {@code why} unless the user's own answer won the race; true when it did not. */
    private boolean outcome(AtomicReference<Boolean> got, String why) {
        // got is FALSE either because we just set it (timeout/cancel) or because the user denied; both are DENY.
        // If the user allowed first, got is TRUE and the loop falls through to report "allow".
        if (Boolean.TRUE.equals(got.get())) return false;
        outcome = why;
        return true;
    }
}
