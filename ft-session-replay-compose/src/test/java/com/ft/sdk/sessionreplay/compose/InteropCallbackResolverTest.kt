package com.ft.sdk.sessionreplay.compose

import com.ft.sdk.sessionreplay.ImagePrivacy
import com.ft.sdk.sessionreplay.TextAndInputPrivacy
import com.ft.sdk.sessionreplay.compose.internal.mappers.semantics.InteropCallbackResolver
import com.ft.sdk.sessionreplay.recorder.InteropViewCallback
import com.ft.sdk.sessionreplay.recorder.MappingContext
import org.junit.Assert.*
import org.junit.Test

class InteropCallbackResolverTest {
    private class LegacyContext(callback: InteropViewCallback?) : MappingContext(
        null, null, false, TextAndInputPrivacy.MASK_ALL, ImagePrivacy.MASK_ALL, null, callback
    ) {
        var attempts = 0
        override fun getInteropViewCallback(): InteropViewCallback {
            attempts++
            throw NoSuchMethodError("Legacy Core")
        }
    }

    @Test fun missingGetterIsProbedOnceButCallbackIsAlwaysFromCurrentContext() {
        val resolver = InteropCallbackResolver()
        val first = InteropViewCallback { _, _ -> emptyList() }
        val next = InteropViewCallback { _, _ -> emptyList() }
        val legacy = LegacyContext(first)
        repeat(20) { assertSame(first, resolver.resolve(legacy)) }
        assertEquals(1, legacy.attempts)
        val second = LegacyContext(next)
        assertSame(next, resolver.resolve(second))
        assertEquals(0, second.attempts)
        assertNull(resolver.resolve(LegacyContext(null)))
        val current = MappingContext(
            null, null, false, TextAndInputPrivacy.MASK_ALL, ImagePrivacy.MASK_ALL, null, first
        )
        assertSame(first, resolver.resolve(current))
    }
}
