package com.ft.sdk.sessionreplay.compose

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.ScrollAxisRange
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.horizontalScrollAxisRange
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.scrollBy
import androidx.compose.ui.semantics.verticalScrollAxisRange
import com.ft.sdk.sessionreplay.compose.internal.hasScrollSemantics
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScrollSemanticsTest {
    @Test fun imageRoleAloneDoesNotIndicateScrolling() {
        val image = SemanticsConfiguration().apply { role = Role.Image }
        assertFalse(image.hasScrollSemantics())
    }

    @Test fun eitherScrollAxisIsEnoughEvenAtTheStartOfTheList() {
        val range = ScrollAxisRange({ 0f }, { 100f })
        assertTrue(SemanticsConfiguration().apply { verticalScrollAxisRange = range }.hasScrollSemantics())
        assertTrue(SemanticsConfiguration().apply { horizontalScrollAxisRange = range }.hasScrollSemantics())
    }

    @Test fun scrollActionAloneIsEnough() {
        val content = SemanticsConfiguration().apply { scrollBy { _, _ -> true } }
        assertTrue(content.hasScrollSemantics())
    }
}
