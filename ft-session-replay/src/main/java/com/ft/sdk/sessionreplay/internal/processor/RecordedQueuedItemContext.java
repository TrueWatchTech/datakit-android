package com.ft.sdk.sessionreplay.internal.processor;

import com.ft.sdk.sessionreplay.utils.SessionReplayRumContext;

public class RecordedQueuedItemContext {

    // Shared by the snapshot and image conversions that can finish much later.
    private final long capturedAtNs = System.nanoTime();
    private final long timestamp;
    private final SessionReplayRumContext newRumContext;

    public RecordedQueuedItemContext(long timestamp, SessionReplayRumContext newRumContext) {
        this.timestamp = timestamp;
        this.newRumContext = newRumContext;
    }

    @androidx.annotation.RestrictTo(androidx.annotation.RestrictTo.Scope.LIBRARY_GROUP)
    public long getCapturedAtNs() {
        return capturedAtNs;
    }

    public long getTimestamp() {
        return timestamp;
    }

    public SessionReplayRumContext getNewRumContext() {
        return newRumContext;
    }
}
