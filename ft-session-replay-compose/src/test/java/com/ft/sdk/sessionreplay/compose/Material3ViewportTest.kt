package com.ft.sdk.sessionreplay.compose

import androidx.compose.ui.unit.IntOffset
import com.ft.sdk.sessionreplay.compose.internal.mappers.semantics.clipFrames
import com.ft.sdk.sessionreplay.compose.internal.mappers.semantics.rangeBands
import com.ft.sdk.sessionreplay.compose.internal.reflection.Material3Draw
import com.ft.sdk.sessionreplay.compose.internal.reflection.Material3Picker
import com.ft.sdk.sessionreplay.model.ShapeWireframe
import com.ft.sdk.sessionreplay.model.Wireframe
import com.ft.sdk.sessionreplay.model.WireframeClip
import com.ft.sdk.sessionreplay.utils.GlobalBounds
import org.junit.Assert.*
import org.junit.Test

class Material3ViewportTest {
    private fun shape(id: Long, y: Long, clip: WireframeClip? = null) =
        ShapeWireframe(id, 92, y, 256, 64, clip, null, null)

    @Test fun scrollClipsPartialRowsAndRemovesOffscreenFramesWithoutChangingEarlierSiblings() {
        val sibling = shape(1, 4)
        val frames = mutableListOf<Wireframe>(sibling, shape(2, 6), shape(3, 326), shape(4, 344))
        clipFrames(frames, 1, GlobalBounds(92, 70, 256, 274))
        assertEquals(listOf(1L, 3L), frames.map { it.id })
        assertSame(sibling, frames.first())
        val last = frames.last() as ShapeWireframe
        assertEquals(46L, last.clip.bottom)
        assertEquals(64L, last.height)
    }

    @Test fun nestedViewportsIntersectRatherThanReplacingExistingClip() {
        val frames = mutableListOf<Wireframe>(shape(2, 50, WireframeClip(6, 3, 4, 1)))
        clipFrames(frames, 0, GlobalBounds(94, 55, 250, 60))
        clipFrames(frames, 0, GlobalBounds(90, 54, 255, 50))
        val clip = (frames.single() as ShapeWireframe).clip
        assertEquals(listOf(6L, 10L, 4L, 4L), listOf(clip.top, clip.bottom, clip.left, clip.right))
        clipFrames(frames, 0, GlobalBounds(92, 50, 4, 64))
        assertTrue(frames.isEmpty())
    }

    @Test fun pickerNumbersMustAppearInAccessibleDescriptionAsWholeTokens() {
        assertTrue(Material3Picker.matches("1", "Wednesday, January 1, 2025", 1..31))
        assertTrue(Material3Picker.matches("05", "5 minutes", 0..59))
        assertTrue(Material3Picker.matches("١٢", "١٢ يناير", 1..31))
        assertFalse(Material3Picker.matches("1", "January 10, 2025", 1..31))
        assertFalse(Material3Picker.matches("25", "2025", 1..31))
        assertFalse(Material3Picker.matches("32", "Day 32", 1..31))
        assertFalse(Material3Picker.matches("ID", "ID", 1..31))
        assertFalse(Material3Picker.matches("123", "123", 0..59))
    }

    @Test fun dateBandsHonorRtlWeekBreaksAndMonthBoundaries() {
        val grid = GlobalBounds(10, 30, 336, 288)
        val range = Material3Picker.Range(IntOffset(5, 1), IntOffset(3, 2), true, true, 0)
        val bands = rangeBands(grid, range, false)
        assertEquals(listOf(274L, 10L), bands.map { it.x })
        assertEquals(listOf(82L, 130L), bands.map { it.y })
        assertEquals(listOf(72L, 168L), bands.map { it.width })
        assertEquals(listOf(10L, 178L), rangeBands(grid, range, true).map { it.x })
        val continued = range.copy(first = false, last = false)
        assertEquals(listOf(96L, 192L), rangeBands(grid, continued, false).map { it.width })
        assertTrue(rangeBands(grid, range.copy(end = IntOffset(1, 8)), false).isEmpty())
        assertTrue(rangeBands(grid, range.copy(end = range.start), false).isEmpty())
    }

    @Test fun requireKnownMaterialOwnerAndCompleteSignature() {
        val name = "androidx.compose.material3.DatePickerKt\$\$ExternalSyntheticLambda57"
        val day = listOf("java.lang.String")
        assertEquals(Material3Draw.Kind.DAY, Material3Draw.identify(name, day))
        assertNull(Material3Draw.identify(name.replace("DatePicker", "TextField"), day))
        assertNull(Material3Draw.identify(name, day + "long"))
        for (kind in listOf(Material3Draw.Kind.DIAL, Material3Draw.Kind.CAROUSEL, Material3Draw.Kind.RANGE_DATES)) {
            assertEquals(kind, Material3Draw.identify(kind.prefix + "2", kind.signature))
            assertNull(Material3Draw.identify(kind.prefix + "2", kind.signature.dropLast(1)))
        }
    }
}
