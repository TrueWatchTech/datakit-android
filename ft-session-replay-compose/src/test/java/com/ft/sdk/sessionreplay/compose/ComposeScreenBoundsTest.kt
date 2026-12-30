package com.ft.sdk.sessionreplay.compose

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.IntOffset
import com.ft.sdk.sessionreplay.compose.internal.utils.screenBounds
import org.junit.Assert.assertEquals
import org.junit.Test

class ComposeScreenBoundsTest {
    @Test fun embeddedContentStartsBelowTheNativeHeader() {
        val origin = IntOffset(0, 232)
        val text = screenBounds(origin, Offset(66f, 66f), Size(275f, 55f), 2.75f)
        assertEquals(24L, text.x)
        assertEquals(108L, text.y)
        assertEquals(100L, text.width)
        assertEquals(20L, text.height)
    }

    @Test fun combinesPixelsBeforeRoundingAndPreservesOffscreenCoordinates() {
        val position = Offset(3f, -7f)
        val size = Size(100f, 30f)
        val embedded = screenBounds(IntOffset(1, -1), position, size, 2f)
        assertEquals(2L, embedded.x)
        assertEquals(-4L, embedded.y)
        val fullScreen = screenBounds(IntOffset.Zero, position, size, 2f)
        assertEquals(1L, fullScreen.x)
        assertEquals(-3L, fullScreen.y)
    }
}
