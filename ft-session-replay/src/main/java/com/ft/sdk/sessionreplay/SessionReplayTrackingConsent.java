package com.ft.sdk.sessionreplay;

/** User authorization for Session Replay data. Sampling is configured separately. */
@androidx.annotation.RestrictTo(androidx.annotation.RestrictTo.Scope.LIBRARY_GROUP)
public enum SessionReplayTrackingConsent {
    /** Allows eligible Replay data to enter the upload queue. */
    GRANTED,
    /** Stores eligible Replay data locally while waiting for the user's decision. */
    PENDING,
    /** Rejects new writes and discards pending data. Capture continues while recording is active. */
    NOT_GRANTED
}
