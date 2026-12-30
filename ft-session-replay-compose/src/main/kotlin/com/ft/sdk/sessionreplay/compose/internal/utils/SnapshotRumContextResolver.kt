package com.ft.sdk.sessionreplay.compose.internal.utils

import androidx.annotation.UiThread
import com.ft.sdk.sessionreplay.internal.recorder.mapper.QueueStatusCallback
import com.ft.sdk.sessionreplay.utils.AsyncJobStatusCallback
import com.ft.sdk.sessionreplay.utils.SessionReplayRumContext

/** Cache missing Core accessors, never the RUM context from a previous capture. */
internal class SnapshotRumContextResolver {
    private var missingResourceContext: Class<*>? = null
    private var missingViewActive: Class<*>? = null

    @UiThread
    fun resolve(callback: AsyncJobStatusCallback): SessionReplayRumContext? {
        if (callback !is QueueStatusCallback || callback.javaClass == missingResourceContext) return null
        val context = try {
            callback.resourceContext
        } catch (_: NoSuchMethodError) {
            // Before Core 0.1.8 the cache can only use its normal scan and timeout rules.
            missingResourceContext = callback.javaClass
            return null
        }
        val rum = context?.newRumContext ?: return null
        if (!rum.isValid) return null
        if (rum.javaClass != missingViewActive) {
            try {
                if (!rum.isViewActive) return null
            } catch (_: NoSuchMethodError) {
                // Core 0.1.8 supplies valid view IDs but has no separate active flag.
                missingViewActive = rum.javaClass
            }
        }
        return rum
    }
}
