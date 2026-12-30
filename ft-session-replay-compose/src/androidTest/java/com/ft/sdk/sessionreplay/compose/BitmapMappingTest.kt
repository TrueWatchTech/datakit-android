package com.ft.sdk.sessionreplay.compose

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.filters.SdkSuppress
import com.ft.sdk.sessionreplay.ImagePrivacy
import com.ft.sdk.sessionreplay.compose.internal.utils.SemanticsUtils
import com.ft.sdk.sessionreplay.internal.recorder.resources.DefaultImageWireframeHelper
import com.ft.sdk.sessionreplay.model.PlaceholderWireframe
import com.ft.sdk.sessionreplay.model.WireframeClip
import com.ft.sdk.sessionreplay.utils.GlobalBounds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class BitmapMappingTest {
    private val utils = SemanticsUtils()
    private val helper = DefaultImageWireframeHelper(null, null, null, null, null)
    private val source = Bitmap.createBitmap(8, 4, Bitmap.Config.ARGB_8888)

    @Test fun maskedImagesUseSynchronousCorePlaceholderWithUnclippedScaledBounds() {
        for ((privacy, contextual, label) in listOf(
            Triple(ImagePrivacy.MASK_ALL, false, "Image"),
            Triple(ImagePrivacy.MASK_ALL, true, "Image"),
            Triple(ImagePrivacy.MASK_LARGE_ONLY, true, "Content Image")
        )) {
            val bitmap = checkNotNull(utils.bitmapForMapping(source, privacy, contextual, helper))
            assertSame(source, bitmap)
            val result = helper.createImageWireframeByBitmap(
                42L, GlobalBounds(-3, 5, 14, 7), bitmap, 2f, contextual, privacy,
                NoImageJobs, WireframeClip(1, 0, 2, 0), null, null
            )
            assertEquals(PlaceholderWireframe(42, -3, 5, 14, 7, null, label).toJson(), result?.toJson())
        }
    }

    @Test fun customHelpersReceiveIndependentImmutableCopies() {
        val custom = object : DefaultImageWireframeHelper(null, null, null, null, null) {}
        source.eraseColor(Color.RED)
        val copies = listOf(
            utils.bitmapForMapping(source, ImagePrivacy.MASK_ALL, false, custom),
            utils.bitmapForMapping(source, ImagePrivacy.MASK_LARGE_ONLY, true, custom),
            utils.bitmapForMapping(source, ImagePrivacy.MASK_LARGE_ONLY, false, custom),
            utils.bitmapForMapping(source, ImagePrivacy.MASK_NONE, true, custom)
        )
        source.eraseColor(Color.BLUE)
        for (copy in copies) {
            checkNotNull(copy)
            assertNotSame(source, copy)
            assertFalse(copy.isMutable)
            assertEquals(Color.RED, copy.getPixel(0, 0))
        }
    }

    @Test fun recycledImagesAreSkippedAndAlphaOnlyKeepsExistingConversionPath() {
        val alpha = Bitmap.createBitmap(8, 4, Bitmap.Config.ALPHA_8)
        source.recycle()
        for (privacy in ImagePrivacy.values()) {
            assertNull(utils.bitmapForMapping(source, privacy, false, helper))
            assertSame(alpha, utils.bitmapForMapping(alpha, privacy, false, helper))
        }
    }

    @Test @SdkSuppress(minSdkVersion = 26)
    fun hardwareBitmapIsReadBackOnlyWhenAllowed() {
        val hardware = checkNotNull(source.copy(Bitmap.Config.HARDWARE, false))
        assertSame(hardware, utils.bitmapForMapping(hardware, ImagePrivacy.MASK_ALL, false, helper))
        val custom = object : DefaultImageWireframeHelper(null, null, null, null, null) {}
        val snapshot = utils.bitmapForMapping(hardware, ImagePrivacy.MASK_NONE, false, custom)
        assertEquals(Bitmap.Config.ARGB_8888, snapshot?.config)
        assertFalse(hardware.isRecycled)
    }
}
