package com.ft.replay.r8test

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.compose.rememberAsyncImagePainter
import coil3.compose.AsyncImage as AsyncImage3
import coil3.compose.rememberAsyncImagePainter as rememberAsyncImagePainter3
import coil3.request.crossfade
import com.ft.sdk.sessionreplay.ImagePrivacy
import com.ft.sdk.sessionreplay.TextAndInputPrivacy
import com.ft.sdk.sessionreplay.TouchPrivacy
import com.ft.sdk.sessionreplay.compose.sessionReplayHide
import com.ft.sdk.sessionreplay.compose.sessionReplayImagePrivacy
import com.ft.sdk.sessionreplay.internal.TouchPrivacyManager
import com.ft.sdk.sessionreplay.internal.recorder.resources.DefaultImageWireframeHelper
import com.ft.sdk.sessionreplay.model.PlaceholderWireframe
import com.ft.sdk.sessionreplay.model.ShapeBorder
import com.ft.sdk.sessionreplay.model.ShapeStyle
import com.ft.sdk.sessionreplay.model.Wireframe
import com.ft.sdk.sessionreplay.model.WireframeClip
import com.ft.sdk.sessionreplay.recorder.MappingContext
import com.ft.sdk.sessionreplay.utils.AsyncJobStatusCallback
import com.ft.sdk.sessionreplay.utils.GlobalBounds
import java.util.concurrent.CountDownLatch

// Keep the fade active during capture. Do not read Coil state here: only the consumer rules
// should keep the accessors used by Replay in the minified APK.
@Composable
internal fun CoilImages(ready: CountDownLatch, alternate: Boolean, updated: CountDownLatch) {
    val context = LocalContext.current
    val loader = remember { coil.ImageLoader.Builder(context).build() }
    val loader3 = remember { coil3.ImageLoader.Builder(context).build() }
    val modifier = Modifier.size(32.dp)
    val large = (context.resources.displayMetrics.density * 120).toInt()
    fun bitmap(size: Int, color: Int) =
        Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
    fun request(size: Int, color: Int) = coil.request.ImageRequest.Builder(context)
        .data(bitmap(size, color)).crossfade(30_000).build()
    fun request3(size: Int, color: Int) = coil3.request.ImageRequest.Builder(context)
        .data(bitmap(size, color)).crossfade(30_000).build()

    Row {
        AsyncImage(remember { request(large, Color.RED) }, "Coil 2", loader, modifier,
            onSuccess = { ready.countDown() })
        Image(rememberAsyncImagePainter(remember { request(16, Color.GREEN) }, loader,
            onSuccess = { ready.countDown() }), "Painter 2", modifier)
        AsyncImage3(remember { request3(large, Color.BLUE) }, "Coil 3", loader3, modifier,
            onSuccess = { ready.countDown() })
        Image(rememberAsyncImagePainter3(remember { request3(16, Color.YELLOW) }, loader3,
            onSuccess = { ready.countDown() }), "Painter 3", modifier)
    }
    Row {
        AsyncImage(remember { request(large, Color.CYAN) }, null, loader, modifier,
            onSuccess = { ready.countDown() })
        AsyncImage3(remember { request3(16, Color.MAGENTA) }, null, loader3, modifier,
            onSuccess = { ready.countDown() })
        if (alternate) {
            // A remote avatar inside a clickable parent, with an explicit modifier and crop.
            Box(modifier.clickable { }) {
                val avatar = remember { bitmap(24, Color.GRAY).asImageBitmap() }
                Image(avatar, null, Modifier.fillMaxSize().clip(CircleShape), contentScale = ContentScale.Crop)
            }
        } else {
            Image(remember { bitmap(24, Color.WHITE).asImageBitmap() }, null)
        }
        IconButton(onClick = {}) {
            Icon(Icons.Filled.Star, null, modifier, tint = androidx.compose.ui.graphics.Color(
                if (alternate) Color.YELLOW else Color.GREEN
            ))
        }
        androidx.compose.material.Icon(Icons.Filled.Star, null, tint = androidx.compose.ui.graphics.Color.Red)
    }
    Row {
        val privateImage = remember { bitmap(24, Color.BLACK).asImageBitmap() }
        Image(privateImage, null, modifier.sessionReplayImagePrivacy(ImagePrivacy.MASK_ALL))
        Image(privateImage, null, modifier.sessionReplayHide(true))
        Image(privateImage, null, modifier.clearAndSetSemantics { })
    }
    if (alternate) SideEffect { updated.countDown() }
}

internal fun verifyCoilImages(alternate: Boolean, capture: (MappingContext) -> List<Wireframe>) {
    val colors = mutableListOf<Int>()
    val helper = object : DefaultImageWireframeHelper(null, null, null, null, null) {
        override fun createImageWireframeByBitmap(
            id: Long, bounds: GlobalBounds, bitmap: Bitmap, density: Float, large: Boolean,
            privacy: ImagePrivacy, jobs: AsyncJobStatusCallback, clip: WireframeClip?,
            style: ShapeStyle?, border: ShapeBorder?
        ): Wireframe? {
            if (privacy == ImagePrivacy.MASK_ALL || (privacy == ImagePrivacy.MASK_LARGE_ONLY && large)) {
                return super.createImageWireframeByBitmap(id, bounds, bitmap, density, large, privacy, jobs, clip, style, border)
            }
            colors.add(bitmap.getPixel(bitmap.width / 2, bitmap.height / 2))
            return null
        }
    }
    fun checkImages(privacy: ImagePrivacy, expected: List<Int>, masked: Int) {
        colors.clear()
        val context = MappingContext(null, helper, false, TextAndInputPrivacy.MASK_SENSITIVE_INPUTS,
            privacy, TouchPrivacyManager(TouchPrivacy.SHOW), null)
        val labels = capture(context).filterIsInstance<PlaceholderWireframe>().map { it.label }
        val label = if (privacy == ImagePrivacy.MASK_ALL) "Image" else "Content Image"
        val extra = if (BuildConfig.INSTRUMENT_IMAGES) listOf("Image") else emptyList()
        // The hidden layout precedes this image group, which ends with a hidden image.
        val expectedLabels = listOf("Hidden") + List(masked) { label } + extra + "Hidden"
        check(colors == expected && labels == expectedLabels) {
            "Images $privacy: pixels=$colors, placeholders=$labels"
        }
    }
    val small = if (BuildConfig.INSTRUMENT_IMAGES) {
        listOf(Color.MAGENTA, if (alternate) Color.GRAY else Color.WHITE,
            if (alternate) Color.YELLOW else Color.GREEN, Color.RED)
    } else emptyList()
    val large = if (BuildConfig.INSTRUMENT_IMAGES) listOf(Color.CYAN) else emptyList()
    checkImages(ImagePrivacy.MASK_NONE, listOf(Color.RED, Color.GREEN, Color.BLUE, Color.YELLOW) + large + small, 0)
    checkImages(ImagePrivacy.MASK_LARGE_ONLY, listOf(Color.GREEN, Color.YELLOW) + small, 2 + large.size)
    checkImages(ImagePrivacy.MASK_ALL, emptyList(), 4 + small.size + large.size)
}
