package com.ft.sdk.sessionreplay.compose

import com.ft.sdk.sessionreplay.ImagePrivacy
import com.ft.sdk.sessionreplay.compose.internal.data.isLargeBitmap
import com.ft.sdk.sessionreplay.compose.internal.data.masksBitmap
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BitmapPrivacyTest {
    @Test fun maskAllIncludesLocalAndContextualImages() {
        assertTrue(ImagePrivacy.MASK_ALL.masksBitmap(contextual = false))
        assertTrue(ImagePrivacy.MASK_ALL.masksBitmap(contextual = true))
    }

    @Test fun eitherSourceDimensionAtOneHundredDpIsLarge() {
        assertFalse(isLargeBitmap(274, 274, 2.75f))
        assertTrue(isLargeBitmap(275, 1, 2.75f))
        assertTrue(isLargeBitmap(1, 275, 2.75f))
        assertFalse(isLargeBitmap(275, 275, 3f))
        assertTrue(isLargeBitmap(600, 360, 2.75f))
    }

    @Test fun maskLargeOnlyUsesTheBitmapClassification() {
        assertFalse(ImagePrivacy.MASK_LARGE_ONLY.masksBitmap(contextual = false))
        assertTrue(ImagePrivacy.MASK_LARGE_ONLY.masksBitmap(contextual = true))
    }

    @Test fun maskNoneNeverBorrowsSourceForPlaceholder() {
        assertFalse(ImagePrivacy.MASK_NONE.masksBitmap(contextual = false))
        assertFalse(ImagePrivacy.MASK_NONE.masksBitmap(contextual = true))
    }
}
