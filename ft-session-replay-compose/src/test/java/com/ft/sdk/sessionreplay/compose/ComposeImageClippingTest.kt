package com.ft.sdk.sessionreplay.compose

import android.graphics.Bitmap
import androidx.compose.ui.Alignment
import androidx.compose.ui.layout.ContentScale
import com.ft.sdk.sessionreplay.compose.internal.data.BitmapInfo
import com.ft.sdk.sessionreplay.compose.internal.mappers.semantics.ImageSemanticsNodeMapper
import com.ft.sdk.sessionreplay.compose.internal.utils.SemanticsUtils
import com.ft.sdk.sessionreplay.utils.DefaultColorStringFormatter
import com.ft.sdk.sessionreplay.utils.GlobalBounds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class ComposeImageClippingTest {
    private val mapper = ImageSemanticsNodeMapper(DefaultColorStringFormatter.get(), SemanticsUtils())
    private val landscape = Bitmap.createBitmap(320, 200, Bitmap.Config.ARGB_8888)

    @Test fun centerCropPreservesTheCarouselAndSquareThumbnailBounds() {
        val image = BitmapInfo(landscape, false, ContentScale.Crop)
        val card = mapper.calculateScaledImageBounds(GlobalBounds(24, 134, 125, 88), image, 2.75f)
        val thumbnail = mapper.calculateScaledImageBounds(GlobalBounds(22, 344, 42, 42), image, 2.75f)

        assertClip(card, top = 0, bottom = 0, left = 7, right = 8)
        assertClip(thumbnail, top = 0, bottom = 0, left = 12, right = 13)
    }

    @Test fun verticalOverflowClipsOnlyTheEdgeOppositeTheAlignment() {
        val frame = GlobalBounds(10, 20, 160, 60)
        val image = BitmapInfo(landscape, false, ContentScale.FillWidth, Alignment.TopCenter)
        val topAligned = mapper.calculateScaledImageBounds(frame, image, 2f)
        val bottomAligned = mapper.calculateScaledImageBounds(frame, image.copy(alignment = Alignment.BottomCenter), 2f)

        assertClip(topAligned, top = 0, bottom = 40, left = 0, right = 0)
        assertClip(bottomAligned, top = 40, bottom = 0, left = 0, right = 0)
    }

    @Test fun fitDoesNotClipAnImageInsideTheContainer() {
        val image = BitmapInfo(landscape, false, ContentScale.Fit)
        assertNull(mapper.calculateScaledImageBounds(GlobalBounds(7, 9, 80, 80), image, 2f).clipping)
    }

    private fun assertClip(
        image: ImageSemanticsNodeMapper.ScaledImageInfo,
        top: Long,
        bottom: Long,
        left: Long,
        right: Long
    ) {
        val clip = requireNotNull(image.clipping)
        assertEquals(listOf(top, bottom, left, right), listOf(clip.top, clip.bottom, clip.left, clip.right))
    }
}
