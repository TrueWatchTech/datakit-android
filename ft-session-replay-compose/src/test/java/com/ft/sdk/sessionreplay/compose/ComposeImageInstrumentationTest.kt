package com.ft.sdk.sessionreplay.compose

import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsModifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.role
import com.ft.sdk.sessionreplay.ImagePrivacy
import com.ft.sdk.sessionreplay.compose.internal.ComposeImageInstrumentation.mark
import com.ft.sdk.sessionreplay.compose.internal.replayRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class ComposeImageInstrumentationTest {
    @Test fun existingDescriptionsKeepTheOriginalModifier() {
        val original = Modifier.sessionReplayHide(true)
        assertSame(original, mark(original, "Logo"))
        assertSame(original, mark(original, ""))
        assertSame(Modifier, mark(null, "Logo"))
    }

    @Test fun onlyReplaySeesAnImageAndAnExplicitRoleTakesPrecedence() {
        val marker = mark(null, null)
        assertSame(marker, mark(Modifier, null))
        val semantics = (marker as SemanticsModifier).semanticsConfiguration.copy()
        assertNull(semantics.getOrNull(SemanticsProperties.ContentDescription))
        assertNull(semantics.getOrNull(SemanticsProperties.Role))
        assertEquals(Role.Image, semantics.replayRole())
        semantics.role = Role.Button
        assertEquals(Role.Button, semantics.replayRole())
    }

    @Test fun preservesPrivacyAndUsesAStableMarkerAcrossRecompositions() {
        val original = Modifier.sessionReplayImagePrivacy(ImagePrivacy.MASK_ALL)
        val marked = mark(original, null)
        assertEquals(marked, mark(original, null))
        assertEquals(original.then(mark(null, null)), marked)
    }
}
