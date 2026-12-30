package com.ft.sdk.sessionreplay.compose

import android.graphics.Bitmap
import com.ft.sdk.sessionreplay.ImagePrivacy
import com.ft.sdk.sessionreplay.compose.internal.utils.SemanticsUtils
import com.ft.sdk.sessionreplay.internal.recorder.resources.DefaultImageWireframeHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28], shadows = [BitmapCopyFailureTest.FailingBitmap::class])
class BitmapCopyFailureTest {
    @Implements(Bitmap::class)
    class FailingBitmap {
        var attempts = 0

        @Implementation fun isRecycled() = false
        @Implementation fun getConfig() = Bitmap.Config.ARGB_8888

        @Implementation
        fun copy(config: Bitmap.Config, mutable: Boolean): Bitmap? {
            check(config == Bitmap.Config.ARGB_8888 && !mutable)
            attempts++
            if (attempts == 1) return null
            throw IllegalStateException("Recycled during copy")
        }
    }

    @Test fun failedCopiesNeverFallBackToBorrowingPixelsForUpload() {
        val bitmap = Shadow.newInstanceOf(Bitmap::class.java)
        val shadow = Shadow.extract<FailingBitmap>(bitmap)
        val utils = SemanticsUtils()
        val helper = DefaultImageWireframeHelper(null, null, null, null, null)

        assertSame(bitmap, utils.bitmapForMapping(bitmap, ImagePrivacy.MASK_ALL, false, helper))
        assertEquals(0, shadow.attempts)
        val custom = object : DefaultImageWireframeHelper(null, null, null, null, null) {}
        repeat(2) {
            assertNull(utils.bitmapForMapping(bitmap, ImagePrivacy.MASK_NONE, false, custom))
        }
        assertEquals(2, shadow.attempts)
    }
}
