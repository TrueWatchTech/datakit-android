package com.ft.sdk.sessionreplay.compose

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.ScaleFactor
import com.ft.sdk.sessionreplay.compose.internal.utils.painterDrawSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PainterDrawSizeTest {
    private val source = Size(64f, 32f)
    private val bounds = Size(120f, 120f)

    private fun scale(x: Float, y: Float) = object : ContentScale {
        override fun computeScaleFactor(srcSize: Size, dstSize: Size) = ScaleFactor(x, y)
    }

    @Test fun usesTheActualPainterScaleBeforeClipping() {
        assertEquals(Size(240f, 120f), painterDrawSize(source, bounds, ContentScale.Crop))
        assertEquals(Size(120f, 60f), painterDrawSize(source, bounds, ContentScale.Fit))
        assertEquals(source, painterDrawSize(source, bounds, ContentScale.Inside))
        assertEquals(bounds, painterDrawSize(Size.Unspecified, bounds, ContentScale.Fit))
        assertEquals(bounds, painterDrawSize(source, bounds, ContentScale.FillBounds))
    }

    @Test fun rejectsInvalidOrOversizedSnapshotsBeforeAllocating() {
        assertNull(painterDrawSize(source, Size.Zero, ContentScale.Fit))
        assertNull(painterDrawSize(source, bounds, scale(Float.NaN, 1f)))
        assertNull(painterDrawSize(source, bounds, scale(1f, Float.POSITIVE_INFINITY)))
        val limit = Size(256f, 256f)
        assertEquals(limit, painterDrawSize(source, limit, ContentScale.FillBounds))
        assertNull(painterDrawSize(source, Size(256.1f, 256f), ContentScale.FillBounds))
    }
}
