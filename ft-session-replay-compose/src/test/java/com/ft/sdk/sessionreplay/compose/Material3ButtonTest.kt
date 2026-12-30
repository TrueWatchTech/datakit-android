package com.ft.sdk.sessionreplay.compose

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.ft.sdk.sessionreplay.compose.internal.mappers.semantics.buttonShadows
import com.ft.sdk.sessionreplay.compose.internal.mappers.semantics.splitSegment
import com.ft.sdk.sessionreplay.model.ShapeBorder
import com.ft.sdk.sessionreplay.model.ShapeStyle
import com.ft.sdk.sessionreplay.model.ShapeWireframe
import com.ft.sdk.sessionreplay.model.WireframeClip
import org.junit.Assert.*
import org.junit.Test

class Material3ButtonTest {
    private val style = ShapeStyle("#e8def8ff", null, 20f)
    private val border = ShapeBorder("#79747eff", 1L)
    private val button = ShapeWireframe(1L, 10L, 20L, 75L, 40L, null, style, border)
    private val first = RoundedCornerShape(50, 0, 0, 50)
    private val density = Density(2f)

    @Test fun oddWidthSegmentsMeetExactlyAndKeepTheirOuterBorder() {
        val (left, right) = checkNotNull(splitSegment(button, 2, first, density, LayoutDirection.Ltr))
        assertEquals(1L, left.id.toLong())
        assertEquals(2L, right.id.toLong())
        assertEquals(WireframeClip(0, 0, 0, 38), left.clip)
        assertEquals(WireframeClip(0, 0, 37, 0), right.clip)
        assertEquals(20f, left.shapeStyle.cornerRadius)
        assertEquals(0f, right.shapeStyle.cornerRadius)
        for (half in listOf(left, right)) {
            assertSame(border, half.border)
            assertEquals(button.width, half.width)
            assertEquals(style.backgroundColor, half.shapeStyle.backgroundColor)
        }
    }

    @Test fun rtlPlacesTheStartRadiusOnTheRight() {
        val (left, right) = checkNotNull(splitSegment(button, 2, first, density, LayoutDirection.Rtl))
        assertEquals(0f, left.shapeStyle.cornerRadius)
        assertEquals(20f, right.shapeStyle.cornerRadius)
    }

    @Test fun symmetricAndUnsupportedCornersKeepTheirSingleFrame() {
        for (shape in listOf(RoundedCornerShape(8.dp), RoundedCornerShape(topStart = 20.dp))) {
            assertNull(splitSegment(button, 2, shape, density, LayoutDirection.Ltr))
        }
    }

    @Test fun onlyPositiveElevationsAddBoundedShadowLayers() {
        for (value in listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY)) {
            assertTrue(buttonShadows(7, button, value).isEmpty())
        }
        assertEquals(1, buttonShadows(7, button, 1f).size)
        val layers = buttonShadows(7, button, 6f)
        assertEquals(2, layers.map { it.id }.distinct().size)
        assertEquals(79L, layers.first().width)
        assertEquals(75L, layers.last().width)
        assertTrue(layers.all { !it.shapeStyle.hasNonTranslucentColor() && it.border == null })
    }
}
