package com.ft.sdk.sessionreplay.compose

import androidx.compose.foundation.background
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import com.ft.sdk.sessionreplay.compose.internal.mappers.semantics.formatComposeColor
import com.ft.sdk.sessionreplay.compose.internal.mappers.semantics.progressFraction
import com.ft.sdk.sessionreplay.compose.internal.utils.ReflectionUtils
import com.ft.sdk.sessionreplay.utils.DefaultColorStringFormatter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ComposeColorTest {
    private val formatter = DefaultColorStringFormatter.get()

    @Test fun readsLegacyBoxedColorsWithoutTreatingGradientsAsSolid() {
        val reader = ReflectionUtils()
        val color = Color.Red.copy(alpha = 0.5f)
        assertEquals(color.value.toLong(), reader.getColor(Modifier.background(color)))
        val gradient = Brush.horizontalGradient(listOf(Color.Red, Color.Blue))
        assertNull(reader.getColor(Modifier.background(gradient)))
    }

    @Test fun preserveAlphaAndConvertWideGamutToSrgb() {
        fun rgba(color: Color) = formatter.formatComposeColor(color.value.toLong())
        assertEquals("#ff000080", rgba(Color.Red.copy(alpha = 0.5f)))
        assertEquals("#00000000", rgba(Color.Transparent))
        assertNull(rgba(Color.Unspecified))
        assertEquals("#ff8600ff", rgba(Color(0.95f, 0.55f, 0.12f, 1f, ColorSpaces.DisplayP3)))
    }

    @Test fun trackColorsMeetAtTheNormalizedValue() {
        fun fraction(value: Float) = progressFraction(ProgressBarRangeInfo(value, 10f..20f))
        assertEquals(0f, fraction(0f))
        assertEquals(0.5f, fraction(15f))
        assertEquals(1f, fraction(40f))
        assertNull(progressFraction(ProgressBarRangeInfo.Indeterminate))
    }
}
