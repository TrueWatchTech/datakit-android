package com.ft.sdk.sessionreplay.compose

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsModifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.ft.sdk.sessionreplay.ImagePrivacy
import com.ft.sdk.sessionreplay.compose.internal.ComposeImageInstrumentation
import com.ft.sdk.sessionreplay.compose.internal.ComposeSemanticsInstrumentation.mark
import com.ft.sdk.sessionreplay.compose.internal.replayRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ComposeSemanticsInstrumentationTest {
    @Test fun leavesNullBareAndAlreadySemanticModifiersUntouched() {
        assertNull(mark(null))
        assertSame(Modifier, mark(Modifier))
        for (existing in listOf(
            Modifier.semantics { },
            Modifier.clearAndSetSemantics { },
            Modifier.sessionReplayHide(true),
            Modifier.sessionReplayImagePrivacy(ImagePrivacy.MASK_ALL),
            ComposeImageInstrumentation.mark(null, null)
        )) {
            val chain = Modifier.size(10.dp).then(existing).size(8.dp)
            assertSame(chain, mark(chain))
        }
    }

    @Test fun skipsPureLayoutChainsButChecksDecorationsOnEitherSide() {
        val layout = Modifier.fillMaxWidth().padding(4.dp).size(24.dp)
        assertSame(layout, mark(layout))
        assertTrue(mark(layout.background(Color.Red))!!.any { it is SemanticsModifier })
        assertTrue(mark(Modifier.background(Color.Red).then(layout))!!.any { it is SemanticsModifier })
    }

    @Test fun reusesOneMarkerAndPreservesElementOrderAndAccessibility() {
        val layout = Modifier.size(24.dp).background(Color.Red)
        val result = requireNotNull(mark(layout))
        assertEquals(result, mark(layout))
        assertSame(result, mark(result))
        val nested = result.then(layout)
        assertSame(nested, mark(nested))
        val marker = result.foldIn<SemanticsModifier?>(null) { found, element ->
            if (element is SemanticsModifier) element else found
        }!!
        assertEquals(marker.then(layout), result)
        assertTrue(requireNotNull(mark(Modifier.background(Color.Blue))).any { it === marker })
        val config = marker.semanticsConfiguration
        assertNull(config.replayRole())
        assertNull(config.getOrNull(SemanticsProperties.ContentDescription))
        assertNull(config.getOrNull(SemanticsProperties.Text))
    }
}
