package com.ft.sdk.sessionreplay.internal.recorder.resources

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import com.ft.sdk.sessionreplay.internal.async.DataQueueHandler
import com.ft.sdk.sessionreplay.internal.async.ResourceRecordedDataQueueItem
import com.ft.sdk.sessionreplay.model.MobileRecord
import com.ft.sdk.sessionreplay.recorder.SystemInformation
import com.ft.sdk.sessionreplay.utils.NoOpInternalLogger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Real WebP capture without SDK initialization, persistence or upload. */
class BitmapScaleTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val args = InstrumentationRegistry.getArguments()
    private val benchmark = args.getString("replayMode") == "scale"
    // "true" uses the resolver before scaling. "legacy" includes the old Compose-owned copy.
    private val baseline = if (benchmark) args.getString("scaleBaseline", "false") else "false"
    private val worker = Executors.newSingleThreadExecutor()
    private val logger = NoOpInternalLogger()
    private val webp = WebPImageCompression(logger)
    private val rows = mutableListOf(
        "case,iteration,source_w,source_h,encoded_w,encoded_h,argb_bytes,webp_bytes," +
            "main_ns,encode_ns,callback_ns,encodes,queue_requests,callbacks"
    )

    @Test fun scalesLargeResourcesAndPreservesImageContent() {
        try {
            require(baseline in listOf("false", "true", "legacy"))
            testImage("software4k", 3840, 2160, 1619, 910)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                testImage("hardware", 2048, 1536, 1619, 1214, hardware = true)
            }
            testImage("small", 64, 32, 64, 32)
            val mask = Bitmap.createBitmap(32, 16, Bitmap.Config.ALPHA_8)
            try {
                repeatMeasurements { iteration ->
                    // Reuse this resolver and bitmap to exercise cache invalidation on the second draw.
                    val sink = Sink()
                    val resolver = resolver(sink)
                    mask.eraseColor(Color.TRANSPARENT)
                    val empty = sample("alpha0", iteration, mask, resolver, sink, 32, 16)
                    mask.eraseColor(Color.WHITE)
                    val filled = sample("alpha255", iteration, mask, resolver, sink, 32, 16)
                    assertNotEquals(empty, filled)
                }
            } finally {
                mask.recycle()
            }
            if (benchmark) {
                File(instrumentation.targetContext.filesDir, "scale.csv").writeText(rows.joinToString("\n"))
            }
        } finally {
            worker.shutdownNow()
        }
    }

    private fun repeatMeasurements(block: (Int) -> Unit) {
        if (benchmark) block(0) // Unreported warmup.
        for (i in 1..(if (benchmark) 5 else 1)) block(i)
    }

    private fun testImage(
        name: String, width: Int, height: Int, expectedW: Int, expectedH: Int, hardware: Boolean = false
    ) {
        val pixels = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        pixels.eraseColor(Color.BLUE)
        Canvas(pixels).drawRect(0f, 0f, width / 2f, height.toFloat(), Paint().apply { color = Color.RED })
        val source = if (hardware && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                checkNotNull(pixels.copy(Bitmap.Config.HARDWARE, false)).also {
                    assertEquals(Bitmap.Config.HARDWARE, it.config)
                }
            } finally {
                pixels.recycle()
            }
        } else {
            pixels
        }
        try {
            repeatMeasurements { iteration ->
                // A fresh resolver for each cold miss; setup and verification are outside all timers.
                val sink = Sink()
                sample(name, iteration, source, resolver(sink), sink, expectedW, expectedH)
            }
        } finally {
            source.recycle()
        }
    }

    private fun resolver(sink: Sink) = ResourceResolver(
        BitmapCachesManager(ResourcesLRUCache(), BitmapPool(), logger), worker, null, null,
        { bitmap ->
            sink.encodes++
            sink.pixelBytes = bitmap.allocationByteCount
            val start = System.nanoTime()
            webp.compressBitmap(bitmap).also { sink.encodeNs = System.nanoTime() - start }
        }, logger, MD5HashGenerator(logger), sink
    )

    private fun sample(
        name: String, iteration: Int, source: Bitmap, resolver: ResourceResolver, sink: Sink,
        expectedW: Int, expectedH: Int
    ): String {
        val done = CountDownLatch(1)
        val previousEncodes = sink.encodes
        val previousRequests = sink.requests
        var callbacks = 0
        var callbackNs = 0L
        var mainNs = 0L
        var start = 0L
        var id: String? = null
        var legacyCopy: Bitmap? = null
        val callback = object : ResourceResolverCallback {
            override fun onSuccess(resourceId: String) {
                callbackNs = System.nanoTime() - start
                id = resourceId
                callbacks++
                done.countDown()
            }
            override fun onFailure() {
                callbacks++
                done.countDown()
            }
        }
        try {
            instrumentation.runOnMainSync {
                start = System.nanoTime()
                if (baseline == "legacy" && source.config != Bitmap.Config.ALPHA_8) {
                    legacyCopy = checkNotNull(source.copy(Bitmap.Config.ARGB_8888, false))
                }
                resolver.resolveResourceIdFromBitmap(legacyCopy ?: source, callback)
                mainNs = System.nanoTime() - start
            }
            assertTrue("Timeout: $name", done.await(10, TimeUnit.SECONDS))
            worker.submit {}.get(5, TimeUnit.SECONDS)
        } finally {
            legacyCopy?.recycle()
        }
        assertFalse(source.isRecycled)
        val result = checkNotNull(id) { "No resource returned for $name" }
        assertEquals(result, sink.lastId)
        assertEquals(1, callbacks)
        assertEquals(1, sink.encodes - previousEncodes)
        assertEquals(1, sink.requests - previousRequests)
        val bytes = sink.data
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        assertEquals("image/webp", bounds.outMimeType)
        assertEquals(if (baseline == "false") expectedW else source.width, bounds.outWidth)
        assertEquals(if (baseline == "false") expectedH else source.height, bounds.outHeight)
        verifyContent(name, bytes)
        if (benchmark && iteration > 0) {
            rows.add(
                listOf(name, iteration, source.width, source.height, bounds.outWidth, bounds.outHeight,
                    sink.pixelBytes, bytes.size, mainNs, sink.encodeNs, callbackNs,
                    sink.encodes - previousEncodes, sink.requests - previousRequests, callbacks).joinToString(",")
            )
        }
        return result
    }

    private fun verifyContent(name: String, bytes: ByteArray) {
        val options = BitmapFactory.Options().apply { inSampleSize = 8 }
        val image = checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options))
        try {
            val left = image.getPixel(image.width / 4, image.height / 2)
            val right = image.getPixel(3 * image.width / 4, image.height / 2)
            when (name) {
                "alpha0" -> assertTrue(Color.red(left) < 32)
                "alpha255" -> assertTrue(Color.red(left) > 223)
                else -> {
                    assertTrue(Color.red(left) > 200 && Color.blue(left) < 48)
                    assertTrue(Color.blue(right) > 200 && Color.red(right) < 48)
                }
            }
        } finally {
            image.recycle()
        }
    }

    private class Sink : DataQueueHandler {
        var encodes = 0
        var requests = 0
        var encodeNs = 0L
        var pixelBytes = 0
        var lastId: String? = null
        lateinit var data: ByteArray

        override fun addResourceItem(identifier: String, resourceData: ByteArray): ResourceRecordedDataQueueItem? {
            requests++
            lastId = identifier
            data = resourceData
            return null
        }
        override fun addTouchEventItem(pointerInteractions: List<MobileRecord>) = error("Unexpected touch")
        override fun addSnapshotItem(systemInformation: SystemInformation) = error("Unexpected snapshot")
        override fun tryToConsumeItems() = Unit
        override fun clearAndStopProcessingQueue() = Unit
    }
}
