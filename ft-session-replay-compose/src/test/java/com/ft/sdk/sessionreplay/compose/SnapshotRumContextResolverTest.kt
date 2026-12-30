package com.ft.sdk.sessionreplay.compose

import com.ft.sdk.sessionreplay.compose.internal.utils.SnapshotRumContextResolver
import com.ft.sdk.sessionreplay.internal.processor.RecordedQueuedItemContext
import com.ft.sdk.sessionreplay.internal.recorder.mapper.QueueStatusCallback
import com.ft.sdk.sessionreplay.utils.SessionReplayRumContext
import org.junit.Assert.*
import org.junit.Test

class SnapshotRumContextResolverTest {
    private val resolver = SnapshotRumContextResolver()

    private class LegacyCallback : QueueStatusCallback(null) {
        var attempts = 0
        override fun getResourceContext(): RecordedQueuedItemContext {
            attempts++
            throw NoSuchMethodError("Core before 0.1.8")
        }
    }

    private class LegacyRum(viewId: String) : SessionReplayRumContext("app", "session", viewId) {
        var attempts = 0
        override fun isViewActive(): Boolean {
            attempts++
            throw NoSuchMethodError("Core 0.1.8")
        }
    }

    private fun callback(rum: SessionReplayRumContext?) = object : QueueStatusCallback(null) {
        override fun getResourceContext() = rum?.let { RecordedQueuedItemContext(1L, it) }
    }

    @Test fun missingResourceContextDisablesOnlyTheViewSignal() {
        val legacy = LegacyCallback()
        repeat(10) { assertNull(resolver.resolve(legacy)) }
        assertEquals(1, legacy.attempts)
        val current = SessionReplayRumContext("app", "session", "one")
        assertSame(current, resolver.resolve(callback(current)))
    }

    @Test fun missingActiveFlagStillUsesEachValidView() {
        val first = LegacyRum("one")
        val next = LegacyRum("two")
        repeat(10) { assertSame(first, resolver.resolve(callback(first))) }
        assertSame(next, resolver.resolve(callback(next)))
        assertEquals(1, first.attempts)
        assertEquals(0, next.attempts)
        val inactive = SessionReplayRumContext("app", "session", "three", emptyMap(), false)
        assertNull(resolver.resolve(callback(inactive)))
    }

    @Test fun missingInvalidAndInactiveContextsDoNotReuseThePreviousView() {
        val active = SessionReplayRumContext("app", "session", "one")
        assertSame(active, resolver.resolve(callback(active)))
        assertNull(resolver.resolve(callback(null)))
        assertNull(resolver.resolve(callback(SessionReplayRumContext())))
        assertNull(resolver.resolve(callback(SessionReplayRumContext("app", "session", "two", emptyMap(), false))))
    }
}
