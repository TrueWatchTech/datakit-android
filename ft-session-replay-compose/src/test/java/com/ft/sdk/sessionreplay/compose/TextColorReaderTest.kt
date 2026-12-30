package com.ft.sdk.sessionreplay.compose

import androidx.compose.ui.graphics.Color
import com.ft.sdk.sessionreplay.compose.internal.reflection.TextColorReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TextColorReaderTest {
    // Matches the unboxed ABI of ColorProducer without raising the Compose 1.4.3 dependency.
    fun interface Producer {
        operator fun invoke(): Color
    }

    private class Text(val color: Producer?)
    private class LegacyText(val color: () -> Color)
    private class UnknownText(val color: String)
    private val reader = TextColorReader(Text::class.java)

    @Test fun readsTheLatestColorFromTheSameProducer() {
        var value = Color.Red
        val text = Text { value }
        assertEquals(Color.Red, reader.read(text))
        value = Color.Green
        assertEquals(Color.Green, reader.read(text))
        value = Color.Transparent
        assertEquals(Color.Transparent, reader.read(text))
    }

    @Test fun fallsBackWhenTheProducerIsMissingUnspecifiedOrThrows() {
        assertNull(reader.read(Text(null)))
        assertNull(reader.read(Text { Color.Unspecified }))
        assertNull(reader.read(Text { error("outside draw") }))
    }

    @Test fun preservesLegacyBoxedColorsAndTheirFallback() {
        val legacy = TextColorReader(LegacyText::class.java)
        assertEquals(Color.Blue, legacy.read(LegacyText { Color.Blue }))
        assertNull(legacy.read(LegacyText { Color.Unspecified }))
        assertNull(legacy.read(LegacyText { error("outside draw") }))
    }

    @Test fun ignoresMissingOrIncompatibleFields() {
        assertNull(TextColorReader(Any::class.java).read(Any()))
        assertNull(TextColorReader(UnknownText::class.java).read(UnknownText("unknown")))
        assertNull(reader.read(Any()))
    }

    @Test(expected = AssertionError::class)
    fun doesNotSwallowErrorsFromTheProducer() {
        reader.read(Text { throw AssertionError("fatal") })
    }
}
