package com.ft.sdk.sessionreplay.internal.recorder;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import androidx.annotation.UiThread;

import java.util.concurrent.TimeUnit;

public class Debouncer {
    private static final long DEBOUNCE_TIME_IN_MS = 64L;
    private static final long MAX_DELAY_THRESHOLD_NS = TimeUnit.MILLISECONDS.toNanos(DEBOUNCE_TIME_IN_MS);

    private final Handler handler;
    private final long maxRecordDelayInNs;
    private final boolean fixedDeadline;
    private final Runnable dispatch = this::dispatchPending;
    private Runnable pending;
    private long lastTimeRecordWasPerformed;
    private long nextCaptureUptimeMs;
    private boolean firstRequest = true;

    public Debouncer() {
        this(false);
    }

    Debouncer(boolean fixedDeadline) {
        this(new Handler(Looper.getMainLooper()), MAX_DELAY_THRESHOLD_NS, fixedDeadline);
    }

    public Debouncer(Handler handler, long maxRecordDelayInNs) {
        this(handler, maxRecordDelayInNs, false);
    }

    private Debouncer(Handler handler, long maxRecordDelayInNs, boolean fixedDeadline) {
        this.handler = handler;
        this.maxRecordDelayInNs = maxRecordDelayInNs;
        this.fixedDeadline = fixedDeadline;
    }

    @UiThread
    public void debounce(Runnable runnable) {
        if (fixedDeadline) {
            boolean alreadyPosted = pending != null;
            pending = runnable;
            if (alreadyPosted) return;
            long now = SystemClock.uptimeMillis();
            long due = firstRequest ? now : Math.max(now, nextCaptureUptimeMs);
            // Even an overdue draw runs after onDraw, never inside it.
            if (!handler.postAtTime(dispatch, due)) pending = null;
            return;
        }

        if (firstRequest) {
            lastTimeRecordWasPerformed = System.nanoTime();
            firstRequest = false;
        }
        if (pending != null) handler.removeCallbacks(dispatch);
        pending = runnable;
        if (System.nanoTime() - lastTimeRecordWasPerformed >= maxRecordDelayInNs) {
            dispatchPending();
        } else if (!handler.postDelayed(dispatch, DEBOUNCE_TIME_IN_MS)) {
            pending = null;
        }
    }

    private void dispatchPending() {
        Runnable current = pending;
        pending = null;
        if (current == null) return;
        if (fixedDeadline) {
            firstRequest = false;
            nextCaptureUptimeMs = SystemClock.uptimeMillis() + DEBOUNCE_TIME_IN_MS;
        }
        current.run();
        if (!fixedDeadline) lastTimeRecordWasPerformed = System.nanoTime();
    }

    @UiThread
    public void cancel() {
        handler.removeCallbacks(dispatch);
        pending = null;
        firstRequest = true;
    }
}
