package com.ft.sdk.sessionreplay.compose

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Debug
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.*
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.ft.sdk.sessionreplay.ImagePrivacy
import com.ft.sdk.sessionreplay.TextAndInputPrivacy
import com.ft.sdk.sessionreplay.TouchPrivacy
import com.ft.sdk.sessionreplay.compose.internal.mappers.semantics.RootSemanticsNodeMapper
import com.ft.sdk.sessionreplay.compose.internal.utils.SemanticsUtils
import com.ft.sdk.sessionreplay.internal.TouchPrivacyManager
import com.ft.sdk.sessionreplay.internal.async.DataQueueHandler
import com.ft.sdk.sessionreplay.internal.async.ResourceRecordedDataQueueItem
import com.ft.sdk.sessionreplay.internal.recorder.resources.BitmapCachesManager
import com.ft.sdk.sessionreplay.internal.recorder.resources.BitmapPool
import com.ft.sdk.sessionreplay.internal.recorder.resources.DefaultImageWireframeHelper
import com.ft.sdk.sessionreplay.internal.recorder.resources.MD5HashGenerator
import com.ft.sdk.sessionreplay.internal.recorder.resources.ResourceResolver
import com.ft.sdk.sessionreplay.internal.recorder.resources.ResourcesLRUCache
import com.ft.sdk.sessionreplay.internal.recorder.resources.WebPImageCompression
import com.ft.sdk.sessionreplay.model.ImageWireframe
import com.ft.sdk.sessionreplay.model.MobileRecord
import com.ft.sdk.sessionreplay.model.PlaceholderWireframe
import com.ft.sdk.sessionreplay.model.ShapeWireframe
import com.ft.sdk.sessionreplay.model.Wireframe
import com.ft.sdk.sessionreplay.model.TextWireframe
import com.ft.sdk.sessionreplay.compose.internal.utils.ColorUtils
import com.ft.sdk.sessionreplay.utils.PathUtils
import com.ft.sdk.sessionreplay.recorder.MappingContext
import com.ft.sdk.sessionreplay.recorder.SystemInformation
import com.ft.sdk.sessionreplay.utils.AsyncJobStatusCallback
import com.ft.sdk.sessionreplay.utils.DefaultColorStringFormatter
import com.ft.sdk.sessionreplay.utils.NoOpInternalLogger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Exercises the SDK's real bitmap helper, encoder and resource callbacks, stopping before storage. */
class ComposeImageRoutingTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val mapper = RootSemanticsNodeMapper(DefaultColorStringFormatter.get())
    private val queue = InMemoryQueue()
    private val executor = Executors.newSingleThreadExecutor()
    private val logger = NoOpInternalLogger()
    private val webp = WebPImageCompression(logger)
    private var encodes = 0
    private val caches = BitmapCachesManager(ResourcesLRUCache(), BitmapPool(), logger)
    private val resolver = ResourceResolver(
        caches, executor, PathUtils(logger, caches, null, null, null), null,
        { bitmap ->
            encodes++
            webp.compressBitmap(bitmap)
        }, logger, MD5HashGenerator(logger), queue
    )
    private val context = MappingContext(
        null, DefaultImageWireframeHelper(logger, resolver, null, null, null), false,
        TextAndInputPrivacy.MASK_ALL_INPUTS, ImagePrivacy.MASK_NONE, TouchPrivacyManager(TouchPrivacy.SHOW), null
    )

    @Test fun replayColorsUseTrailingAlpha() {
        val colors = ColorUtils()
        assertEquals(0x80123456.toInt(), colors.parseColorSafe("#12345680"))
        assertEquals(0xFF123456.toInt(), colors.parseColorSafe("#123456"))
        assertEquals(0xFF000000.toInt(), colors.parseColorSafe("#000000ff"))
        assertTrue(colors.isDarkColor("#0000ffff"))
        assertNull(colors.parseColorSafe("#bad"))
    }

    @Test fun materialControlsKeepColorsAndRespectInputMasking() {
        val host = instrumentation.startActivitySync(
            Intent(instrumentation.targetContext, ReplayTestActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        lateinit var view: ComposeView
        val drawn = CountDownLatch(1)
        try {
            instrumentation.runOnMainSync {
                view = ComposeView(host)
                view.setContent {
                    MaterialTheme(colors = darkColors()) {
                        Column(Modifier.padding(8.dp).background(Color(0xFF151719))) {
                            Row {
                                Checkbox(true, {}, colors = CheckboxDefaults.colors(
                                    checkedColor = Color.Red, checkmarkColor = Color.Blue
                                ))
                                RadioButton(true, {}, enabled = false)
                                Switch(true, {}, Modifier.background(Color.Magenta), colors = SwitchDefaults.colors(
                                    checkedThumbColor = Color.Yellow, checkedTrackColor = Color.Red
                                ))
                                CircularProgressIndicator(0.5f, color = Color.Green)
                            }
                            Slider(15f, {}, valueRange = 10f..20f, colors = SliderDefaults.colors(
                                thumbColor = Color.Yellow, activeTrackColor = Color.Red, inactiveTrackColor = Color.Green
                            ))
                            LinearProgressIndicator(0.4f)
                            TextField("disabled", {}, enabled = false)
                            OutlinedButton({}) { Text("outlined") }
                            TabRow(0) { Tab(true, {}, text = { Text("first") }) }
                            Box(Modifier.background(Color.Cyan).sessionReplayHide(true)) { Text("hidden") }
                        }
                    }
                }
                view.viewTreeObserver.addOnDrawListener { drawn.countDown() }
                host.setContentView(view)
            }
            assertTrue(drawn.await(5, TimeUnit.SECONDS))
            instrumentation.waitForIdleSync()

            fun capture(masked: Boolean): List<Wireframe> {
                val jobs = Jobs()
                val mapping = MappingContext(
                    null, DefaultImageWireframeHelper(logger, resolver, null, null, null), false,
                    if (masked) TextAndInputPrivacy.MASK_ALL_INPUTS else TextAndInputPrivacy.MASK_SENSITIVE_INPUTS,
                    if (masked) ImagePrivacy.MASK_ALL else ImagePrivacy.MASK_NONE, TouchPrivacyManager(TouchPrivacy.SHOW), null
                )
                var frames = emptyList<Wireframe>()
                instrumentation.runOnMainSync {
                    val root = checkNotNull(SemanticsUtils().findRootSemanticsNode(view))
                    frames = mapper.createComposeWireframes(root, view.getChildAt(0), mapping, jobs)
                }
                executor.submit {}.get(3, TimeUnit.SECONDS)
                assertEquals(jobs.started, jobs.finished)
                assertEquals(frames.size, frames.map { it.id }.distinct().size)
                return frames
            }

            val visible = capture(false)
            val shapes = visible.filterIsInstance<ShapeWireframe>()
            fun fill(color: String) = shapes.filter { it.shapeStyle?.backgroundColor == color }
            assertEquals(1, fill("#151719ff").size)
            assertTrue(fill("#00ffffff").isEmpty())
            assertTrue(shapes.any { it.border?.color == "#ffffff61" })
            assertTrue(shapes.any { it.border?.color == "#ffffff1f" })
            assertEquals(2, fill("#ffff00ff").size)
            assertTrue(fill("#ff00008a").isNotEmpty())
            val half = fill("#00ff00ff").single().width / 2
            assertTrue(fill("#ff0000ff").single().width in half - 1..half + 1)
            assertTrue(fill("#bb86fcff").any { it.height == 4L })
            assertTrue(fill("#ffffffff").any { it.height == 2L })
            assertTrue(fill("#ffffff1f").isNotEmpty())
            assertTrue(visible.filterIsInstance<TextWireframe>().any { it.text == "disabled" })
            val images = visible.filterIsInstance<ImageWireframe>()
            assertEquals(2, images.size)
            fun hasPixel(image: ImageWireframe, color: Int): Boolean {
                val data = queue.resources.getValue(image.resourceId)
                val bitmap = BitmapFactory.decodeByteArray(data, 0, data.size)
                return (0 until bitmap.height).any { y ->
                    (0 until bitmap.width).any { x -> bitmap.getPixel(x, y) == color }
                }.also { bitmap.recycle() }
            }
            assertTrue(hasPixel(images.first(), android.graphics.Color.BLUE))
            assertTrue(hasPixel(images.last(), android.graphics.Color.GREEN))
            val masked = capture(true)
            assertTrue(masked.none { it is ImageWireframe })
            assertTrue(masked.filterIsInstance<TextWireframe>().any { it.text == "***" })
            assertTrue(masked.filterIsInstance<ShapeWireframe>().none { it.shapeStyle?.backgroundColor == "#ff00008a" })
        } finally {
            instrumentation.runOnMainSync { host.finish() }
            executor.shutdown()
        }
    }

    @Test fun sharedSourceKeepsTintAlphaAndVectorColorsAfterEncoding() {
        val source = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply {
            eraseColor(android.graphics.Color.BLUE)
        }
        val bitmap = source.asImageBitmap()
        val vector = ImageVector.Builder("square", 16.dp, 16.dp, 16f, 16f).apply {
            path(fill = SolidColor(Color.Blue)) {
                moveTo(0f, 0f)
                lineTo(16f, 0f)
                lineTo(16f, 16f)
                lineTo(0f, 16f)
                close()
            }
        }.build()
        lateinit var view: ComposeView
        val drawn = CountDownLatch(1)
        val host = instrumentation.startActivitySync(
            Intent(instrumentation.targetContext, ReplayTestActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        try {
            instrumentation.runOnMainSync {
                view = ComposeView(host)
                view.setContent {
                    Column(Modifier.padding(8.dp)) {
                        val size = Modifier.size(32.dp)
                        Row {
                            Image(bitmap, "red", size, colorFilter = ColorFilter.tint(Color.Red))
                            Image(bitmap, "green", size, alpha = 0.5f, colorFilter = ColorFilter.tint(Color.Green))
                            Image(rememberVectorPainter(vector), "blue", size)
                            Image(bitmap, "hidden", size.sessionReplayImagePrivacy(ImagePrivacy.MASK_ALL),
                                colorFilter = ColorFilter.tint(Color.Yellow))
                        }
                        Box(Modifier.padding(start = 32.dp).size(64.dp).clipToBounds()) {
                            Image(bitmap, "shifted", Modifier.size(64.dp).offset(x = (-24).dp))
                        }
                    }
                }
                view.viewTreeObserver.addOnDrawListener { drawn.countDown() }
                host.setContentView(view)
            }
            assertTrue(drawn.await(5, TimeUnit.SECONDS))
            instrumentation.waitForIdleSync()

            fun capture(): List<ImageWireframe> {
                val jobs = Jobs()
                var frames = emptyList<Wireframe>()
                instrumentation.runOnMainSync {
                    val root = checkNotNull(SemanticsUtils().findRootSemanticsNode(view))
                    frames = mapper.createComposeWireframes(root, view.getChildAt(0), context, jobs)
                }
                executor.submit {}.get(3, TimeUnit.SECONDS)
                assertEquals(jobs.started, jobs.finished)
                assertEquals(1, frames.filterIsInstance<PlaceholderWireframe>().size)
                return frames.filterIsInstance<ImageWireframe>().also { assertEquals(4, it.size) }
            }

            val images = capture()
            assertEquals(4, images.map { it.resourceId }.distinct().size)
            assertEquals(4, encodes)
            assertTrue(images.last().width in 63L..65L)
            fun center(frame: ImageWireframe): Int {
                val bytes = queue.resources.getValue(checkNotNull(frame.resourceId))
                val decoded = checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
                return decoded.getPixel(decoded.width / 2, decoded.height / 2).also { decoded.recycle() }
            }
            assertTrue(android.graphics.Color.red(center(images[0])) > 240)
            val green = center(images[1])
            assertTrue(android.graphics.Color.green(green) > 240)
            assertTrue(android.graphics.Color.alpha(green) in 126..129)
            assertTrue(android.graphics.Color.blue(center(images[2])) > 240)
            val repeated = capture()
            assertEquals(images.map { it.resourceId }, repeated.map { it.resourceId })
            assertEquals(4, encodes)

            // A generation change must invalidate snapshots even when painter and tint did not change.
            source.eraseColor(android.graphics.Color.TRANSPARENT)
            val changed = capture()
            assertEquals(0, android.graphics.Color.alpha(center(changed[0])))
            assertNotEquals(images[0].resourceId, changed[0].resourceId)
            assertEquals(images[2].resourceId, changed[2].resourceId)
        } finally {
            executor.shutdownNow()
            instrumentation.runOnMainSync { host.finish() }
            instrumentation.waitForIdleSync()
        }
    }

    @Test fun partialLazyImageKeepsDeferredResourceAcrossColdAndWarmCaptures() {
        val source = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply {
            eraseColor(android.graphics.Color.RED)
        }.asImageBitmap()
        lateinit var view: ComposeView
        try {
            ActivityScenario.launch(ReplayTestActivity::class.java).use { scenario ->
                scenario.onActivity { host ->
                    view = ComposeView(host)
                    view.setContent {
                        Box(Modifier.fillMaxSize().padding(8.dp)) {
                            LazyColumn(Modifier.size(64.dp, 80.dp)) {
                                items(3) { Image(source, "photo $it", Modifier.size(64.dp)) }
                            }
                        }
                    }
                    host.setContentView(view)
                }
                instrumentation.waitForIdleSync()
                repeat(2) {
                    val jobs = Jobs()
                    val release = CountDownLatch(1)
                    val blocker = executor.submit { check(release.await(5, TimeUnit.SECONDS)) }
                    lateinit var images: List<ImageWireframe>
                    try {
                        scenario.onActivity {
                            val root = checkNotNull(SemanticsUtils().findRootSemanticsNode(view))
                            images = mapper.createComposeWireframes(root, view.getChildAt(0), context, jobs)
                                .filterIsInstance<ImageWireframe>()
                            assertEquals(2, images.size)
                            assertEquals(48L, images.last().clip.bottom)
                            assertNull(images.last().resourceId)
                        }
                    } finally {
                        release.countDown()
                    }
                    blocker.get(3, TimeUnit.SECONDS)
                    executor.submit {}.get(3, TimeUnit.SECONDS)
                    assertEquals(jobs.started, jobs.finished)
                    assertNotNull(images.last().resourceId)
                    assertEquals(images.first().resourceId, images.last().resourceId)
                    assertTrue(queue.ids.contains(images.last().resourceId))
                    assertEquals(1, encodes)
                }
            }
        } finally {
            executor.shutdownNow()
        }
    }

    @Test fun rootFillingImageAtOriginFollowsImagePrivacy() {
        val source = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).asImageBitmap()
        lateinit var view: ComposeView
        try {
            ActivityScenario.launch(ReplayTestActivity::class.java).use { scenario ->
                scenario.onActivity { host ->
                    view = ComposeView(host)
                    view.setContent {
                        Image(source, "photo", Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
                    }
                    host.setContentView(view)
                }
                instrumentation.waitForIdleSync()
                val jobs = Jobs()
                scenario.onActivity {
                    val root = checkNotNull(SemanticsUtils().findRootSemanticsNode(view))
                    val owner = view.getChildAt(0)
                    val location = IntArray(2)
                    owner.getLocationOnScreen(location)
                    val density = view.resources.displayMetrics.density
                    val masked = MappingContext(
                        null, context.imageWireframeHelper, false, TextAndInputPrivacy.MASK_ALL_INPUTS,
                        ImagePrivacy.MASK_ALL, TouchPrivacyManager(TouchPrivacy.SHOW), null
                    )
                    val placeholder = mapper.createComposeWireframes(root, owner, masked, NoImageJobs)
                        .filterIsInstance<PlaceholderWireframe>().single()
                    assertEquals("Image", placeholder.label)
                    val image = mapper.createComposeWireframes(root, owner, context, jobs)
                        .filterIsInstance<ImageWireframe>().single()
                    assertEquals(placeholder.id, image.id)
                    assertEquals((location[0] / density).toLong(), image.x)
                    assertEquals((location[1] / density).toLong(), image.y)
                    assertEquals(placeholder.x, image.x)
                    assertEquals(placeholder.y, image.y)
                    assertEquals(placeholder.width, image.width)
                    assertEquals(placeholder.height, image.height)
                }
                executor.submit {}.get(3, TimeUnit.SECONDS)
                assertEquals(1, jobs.started)
                assertEquals(1, jobs.finished)
                assertEquals(1, encodes)
                assertEquals(1, queue.ids.size)
            }
        } finally {
            executor.shutdownNow()
        }
    }

    @Test fun maskLargeOnlyUsesTheSourceBitmapSizeBeforeScalingOrApplyingAlpha() {
        lateinit var view: ComposeView
        val ready = CountDownLatch(1)
        try {
            ActivityScenario.launch(ReplayTestActivity::class.java).use { scenario ->
                scenario.onActivity { host ->
                    val limit = kotlin.math.ceil(100f * host.resources.displayMetrics.density).toInt()
                    val wide = Bitmap.createBitmap(limit, 16, Bitmap.Config.ARGB_8888).asImageBitmap()
                    val tall = Bitmap.createBitmap(16, limit, Bitmap.Config.ARGB_8888).asImageBitmap()
                    val small = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).asImageBitmap()
                    view = ComposeView(host)
                    view.setContent {
                        Column(Modifier.padding(8.dp).sessionReplayImagePrivacy(ImagePrivacy.MASK_LARGE_ONLY)) {
                            Image(wide, "wide", Modifier.size(32.dp), alpha = .5f)
                            Image(tall, "tall", Modifier.size(32.dp))
                            Image(small, "small", Modifier.size(112.dp), contentScale = ContentScale.FillBounds)
                            SideEffect { ready.countDown() }
                        }
                    }
                    host.setContentView(view)
                }
                assertTrue(ready.await(3, TimeUnit.SECONDS))
                instrumentation.waitForIdleSync()
                val jobs = Jobs()
                scenario.onActivity {
                    val root = checkNotNull(SemanticsUtils().findRootSemanticsNode(view))
                    val frames = mapper.createComposeWireframes(root, view.getChildAt(0), context, jobs)
                    val labels = frames.filterIsInstance<PlaceholderWireframe>().map { it.label }
                    assertEquals(listOf("Content Image", "Content Image"), labels)
                    assertEquals(1, frames.filterIsInstance<ImageWireframe>().size)
                }
                executor.submit {}.get(3, TimeUnit.SECONDS)
                assertEquals(1, jobs.started)
                assertEquals(1, jobs.finished)
                assertEquals(1, encodes)
                assertEquals(1, queue.ids.size)
            }
        } finally {
            executor.shutdownNow()
        }
    }

    @Test fun parentAndNodePrivacyFollowRecompositionWithoutLeakingPixels() {
        val source = Bitmap.createBitmap(60, 30, Bitmap.Config.ARGB_8888)
        val privacy = mutableStateOf<ImagePrivacy?>(null)
        var composed = CountDownLatch(1)
        lateinit var view: ComposeView
        try {
            ActivityScenario.launch(ReplayTestActivity::class.java).use { scenario ->
                scenario.onActivity { host ->
                    view = ComposeView(host)
                    view.setContent {
                        Column(Modifier.padding(8.dp).sessionReplayImagePrivacy(ImagePrivacy.MASK_ALL)) {
                            val override = privacy.value
                            val base = Modifier.size(40.dp).clip(RoundedCornerShape(7.dp)).background(Color.Red)
                            Image(
                                source.asImageBitmap(), "sample",
                                if (override == null) base else base.sessionReplayImagePrivacy(override),
                                alignment = Alignment.TopEnd, contentScale = ContentScale.Crop
                            )
                            SideEffect { composed.countDown() }
                        }
                    }
                    host.setContentView(view)
                }

                fun capture(override: ImagePrivacy?): List<Wireframe> {
                    if (privacy.value != override) {
                        composed = CountDownLatch(1)
                        scenario.onActivity { privacy.value = override }
                    }
                    assertTrue(composed.await(3, TimeUnit.SECONDS))
                    instrumentation.waitForIdleSync()
                    var frames = emptyList<Wireframe>()
                    val jobs = Jobs()
                    scenario.onActivity {
                        val root = checkNotNull(SemanticsUtils().findRootSemanticsNode(view))
                        frames = mapper.createComposeWireframes(root, view.getChildAt(0), context, jobs)
                    }
                    // Drain this test's single executor before inspecting callbacks and wireframes.
                    executor.submit {}.get(3, TimeUnit.SECONDS)
                    assertEquals(jobs.started, jobs.finished)
                    assertEquals(frames.count { it is ImageWireframe }, jobs.started)
                    assertTrue(frames.first() is ShapeWireframe)
                    return frames
                }

                val masked = capture(null).last() as PlaceholderWireframe
                assertEquals("Image", masked.label)
                assertNull(masked.clip)
                assertEquals(0, encodes)
                assertTrue(queue.ids.isEmpty())

                val allowed = capture(ImagePrivacy.MASK_NONE).last() as ImageWireframe
                assertEquals(masked.id, allowed.id)
                assertEquals(masked.x, allowed.x)
                assertEquals(masked.y, allowed.y)
                assertEquals(masked.width, allowed.width)
                assertEquals(masked.height, allowed.height)
                assertNotNull(allowed.clip)
                assertEquals(7f, allowed.shapeStyle.cornerRadius.toFloat(), 0.01f)
                assertEquals(queue.ids.single(), allowed.resourceId)

                source.eraseColor(android.graphics.Color.BLUE)
                val changed = capture(ImagePrivacy.MASK_LARGE_ONLY).last() as ImageWireframe
                assertNotEquals(allowed.resourceId, changed.resourceId)
                assertEquals(queue.ids.last(), changed.resourceId)
                val maskedAgain = capture(ImagePrivacy.MASK_ALL).last() as PlaceholderWireframe
                assertEquals(masked.toJson(), maskedAgain.toJson())
                assertEquals(2, encodes)
                assertEquals(2, queue.ids.size)

                if (InstrumentationRegistry.getArguments().getString("replayMode") == "reuse") {
                    recordReuse(source) { capture(ImagePrivacy.MASK_NONE).last() as ImageWireframe }
                }
            }
        } finally {
            executor.shutdownNow()
        }
    }

    private fun recordReuse(source: Bitmap, capture: () -> ImageWireframe) {
        val output = File(instrumentation.targetContext.filesDir, "reuse")
        output.writeText("round,frames,encodes,deliveries,elapsed_ns,resource_id\n")
        var lastId: String? = null
        repeat(5) { round ->
            source.eraseColor(android.graphics.Color.rgb(20 + round * 40, 150, 70))
            val startEncodes = encodes
            val startRequests = queue.ids.size
            val start = System.nanoTime()
            val first = capture()
            repeat(99) { assertEquals(first.resourceId, capture().resourceId) }
            val elapsed = System.nanoTime() - start
            assertNotEquals(lastId, first.resourceId)
            lastId = first.resourceId
            output.appendText("$round,100,${encodes - startEncodes},${queue.ids.size - startRequests},$elapsed,$lastId\n")
        }
        Debug.startMethodTracing(output.absolutePath + ".trace", 16 * 1024 * 1024)
        try {
            assertEquals(lastId, capture().resourceId)
        } finally {
            Debug.stopMethodTracing()
        }
    }

    private class Jobs : AsyncJobStatusCallback {
        var started = 0
        var finished = 0
        override fun jobStarted() { started++ }
        override fun jobFinished() { finished++ }
    }

    private class InMemoryQueue : DataQueueHandler {
        val ids = mutableListOf<String>()
        val resources = mutableMapOf<String, ByteArray>()
        override fun addResourceItem(identifier: String, resourceData: ByteArray): ResourceRecordedDataQueueItem? {
            check(resourceData.isNotEmpty())
            ids.add(identifier)
            resources[identifier] = resourceData
            return null
        }
        override fun addTouchEventItem(pointerInteractions: List<MobileRecord>) = error("Unexpected input")
        override fun addSnapshotItem(systemInformation: SystemInformation) = error("Unexpected snapshot")
        override fun tryToConsumeItems() = Unit
        override fun clearAndStopProcessingQueue() = Unit
    }
}
