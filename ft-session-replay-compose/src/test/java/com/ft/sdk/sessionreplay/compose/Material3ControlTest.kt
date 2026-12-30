package com.ft.sdk.sessionreplay.compose

import androidx.compose.runtime.State
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import com.ft.sdk.sessionreplay.compose.internal.isAdjustable
import com.ft.sdk.sessionreplay.compose.internal.mappers.semantics.fallbackProgress
import com.ft.sdk.sessionreplay.compose.internal.mappers.semantics.progressSegments
import com.ft.sdk.sessionreplay.compose.internal.mappers.semantics.sliderMarkers
import com.ft.sdk.sessionreplay.compose.internal.mappers.semantics.sliderSegments
import com.ft.sdk.sessionreplay.compose.internal.mappers.semantics.progressStop
import com.ft.sdk.sessionreplay.compose.internal.reflection.MaterialControlReader.Ticks
import com.ft.sdk.sessionreplay.compose.internal.reflection.Material3Draw
import com.ft.sdk.sessionreplay.compose.internal.reflection.MaterialControlReader.Indicator
import com.ft.sdk.sessionreplay.compose.internal.reflection.MaterialControlReader.SliderTrack
import com.ft.sdk.sessionreplay.utils.GlobalBounds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Material3ControlTest {
    private val track = GlobalBounds(20, 10, 100, 16)
    private val first = GlobalBounds(43, 0, 4, 44)
    private val last = GlobalBounds(93, 0, 4, 44)
    private val slider = SliderTrack(track, listOf(first), 1, 2, 6f)

    @Test fun progressRoleDependsOnTheActionEvenForDisabledSliders() {
        val config = SemanticsConfiguration().apply {
            progressBarRangeInfo = ProgressBarRangeInfo(12.5f, 10f..20f, 3)
        }
        assertFalse(config.isAdjustable())
        config.setProgress { error("The recording must not call SetProgress") }
        config.disabled()
        assertTrue(config.isAdjustable())
    }

    @Test fun missingDrawInfoKeepsMeasuredThicknessAndRtlProgress() {
        val bar = fallbackProgress(track, true, 2f, Color.Red, Color.Blue)
        val parts = progressSegments(bar, 0.25f, true)
        assertEquals(listOf(95L, 20L), parts.map { it.bounds.x })
        assertEquals(listOf(25L, 75L), parts.map { it.bounds.width })
        assertTrue(parts.all { it.bounds.height == track.height })
        assertEquals(listOf(Color.Red.value.toLong(), Color.Blue.value.toLong()), parts.map { it.color })
    }

    @Test fun accessiblePaddingAndIndeterminateRangesDoNotProduceAThumb() {
        val bar = fallbackProgress(track, false, 2f, Color.Black, null)
        assertEquals(4L, bar.bounds.height)
        assertEquals(16L, bar.bounds.y)
        assertEquals(bar.background, progressSegments(bar, null, false).single().color)
        assertTrue(bar.background != bar.color)
    }

    @Test fun matchOwnerAndCaptureTypesWithoutDependingOnD8Numbering() {
        val name = "androidx.compose.material3.RadioButtonKt\$\$ExternalSyntheticLambda42"
        val signature = listOf(State::class.java.name, State::class.java.name)
        assertEquals(Material3Draw.Kind.RADIO, Material3Draw.identify(name, signature))
        assertNull(Material3Draw.identify(name.replace("RadioButtonKt", "CheckboxKt"), signature))
        assertNull(Material3Draw.identify(name, signature + "long"))
        assertNull(Material3Draw.identify(name, listOf("long", "long")))
        assertNull(Material3Draw.identify(name.removePrefix("androidx.compose.material3."), signature))
    }

    @Test fun horizontalSliderLeavesRoomForTheRealThumbAndReversesColorsInRtl() {
        val parts = sliderSegments(slider, false)
        assertEquals(listOf(1L, 2L), parts.map { it.color })
        assertEquals(listOf(20L, 53L), parts.map { it.bounds.x })
        assertEquals(listOf(17L, 67L), parts.map { it.bounds.width })
        assertEquals(listOf(2L, 1L), sliderSegments(slider, true).map { it.color })
    }

    @Test fun rangeUsesMeasuredPositionsAndEmitsTheSharedTrackOnce() {
        val range = slider.copy(thumbs = listOf(last, first))
        val parts = sliderSegments(range, true)
        assertEquals(listOf(2L, 1L, 2L), parts.map { it.color })
        assertEquals(listOf(17L, 34L, 17L), parts.map { it.bounds.width })
        assertEquals(0, sliderSegments(range.copy(thumbs = emptyList()), false).size)
        val collapsed = slider.copy(thumbs = listOf(first, first))
        assertEquals(listOf(2L, 2L), sliderSegments(collapsed, false).map { it.color })
    }

    @Test fun animatedProgressSeparatesTheTwoVisibleBands() {
        val bar = Indicator(track, 1, 2, null, 4f, bars = listOf(0.1f..0.3f, 0.6f..1f))
        val parts = progressSegments(bar, null, false)
        assertEquals(listOf(2L, 1L, 2L, 1L), parts.map { it.color })
        assertEquals(listOf(6L, 20L, 22L, 40L), parts.map { it.bounds.width })
    }

    @Test fun noInactiveLayerUnderTranslucentProgressAndNoGapAtZero() {
        val bar = Indicator(track, 1, 2, null, 4f)
        val rtl = progressSegments(bar, 0.4f, true)
        assertEquals(listOf(80L, 20L), rtl.map { it.bounds.x })
        assertEquals(listOf(40L, 56L), rtl.map { it.bounds.width })
        assertEquals(100L, progressSegments(bar, 0f, false).single().bounds.width)
        assertEquals(1L, progressSegments(bar, 1f, false).single().color)
    }

    @Test fun discreteMarkersUseTheMeasuredThumbGapAndDoNotDuplicateStops() {
        val center = GlobalBounds(68, 0, 4, 44)
        val discrete = slider.copy(thumbs = listOf(center), ticks = Ticks(5, 3, 4), stops = true)
        val dots = sliderMarkers(discrete, sliderSegments(discrete, false))
        assertEquals(listOf(26L, 40L, 54L, 82L, 96L, 110L), dots.map { it.bounds.x })
        assertEquals(listOf(3L, 3L, 3L, 4L, 4L, 1L), dots.map { it.color })
        val rtl = sliderMarkers(discrete, sliderSegments(discrete, true))
        assertEquals(listOf(1L, 4L, 4L, 3L, 3L, 3L), rtl.map { it.color })
    }

    @Test fun rangeMarkersFollowBothThumbsEvenWithIdenticalTrackColors() {
        val range = slider.copy(thumbs = listOf(last, first), inactive = 1, ticks = Ticks(5, 3, 4), stops = true)
        val dots = sliderMarkers(range, sliderSegments(range, true))
        assertEquals(listOf(26L, 54L, 68L, 82L, 110L), dots.map { it.bounds.x })
        assertEquals(listOf(1L, 3L, 3L, 3L, 1L), dots.map { it.color })
        assertEquals(emptyList<Any>(), sliderMarkers(range, emptyList()))
    }

    @Test fun unknownOrDenseTickDrawsDoNotGenerateSpuriousMarkers() {
        val parts = sliderSegments(slider, false)
        assertEquals(0, sliderMarkers(slider, parts).size)
        assertEquals(0, sliderMarkers(slider.copy(ticks = Ticks(Int.MAX_VALUE, 3, 4)), parts).size)
        assertEquals(0, sliderMarkers(slider.copy(ticks = Ticks(25, 3, 4)), parts).size)
        assertEquals(1, sliderMarkers(slider.copy(stops = true), parts).size)
    }

    @Test fun determinateProgressUsesCapExtentAndMirrorsTheTrailingStop() {
        val area = GlobalBounds(20, 10, 100, 8)
        val bar = Indicator(area, 1, 2, null, 4f, rounded = true, stopColor = 1)
        val parts = progressSegments(bar, 0.5f, false).sortedBy { it.bounds.x }
        assertEquals(listOf(54L, 42L), parts.map { it.bounds.width })
        assertEquals(listOf(20L, 78L), parts.map { it.bounds.x })
        assertEquals(114L, progressStop(bar, 0.5f, false)?.bounds?.x)
        assertEquals(22L, progressStop(bar, 0.5f, true)?.bounds?.x)
        assertEquals(12L, progressStop(bar, 0f, true)?.bounds?.y)
        assertEquals(2L, progressSegments(bar, 0f, false).single().color)
        assertEquals(100L, progressSegments(bar, 1f, true).single().bounds.width)
        assertNull(progressStop(bar, 1f, false))
        assertNull(progressStop(bar.copy(bars = listOf(0f..0.4f)), 0.4f, false))
        assertNull(progressStop(bar.copy(stopColor = null), 0.5f, false))
    }

    @Test fun defaultStopDrawRequiresMatchingOwnerAndSignature() {
        val name = Material3Draw.Kind.LINEAR_STOP.prefix + "43"
        assertEquals(Material3Draw.Kind.LINEAR_STOP, Material3Draw.identify(name, listOf("long", "int")))
        assertNull(Material3Draw.identify(name, listOf("int", "long")))
        assertNull(Material3Draw.identify("custom" + name, listOf("long", "int")))
    }
}
