package com.ft.sdk.sessionreplay.internal.recorder.resources

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.IntOffset
import com.ft.sdk.sessionreplay.ImagePrivacy
import com.ft.sdk.sessionreplay.TextAndInputPrivacy
import com.ft.sdk.sessionreplay.compose.internal.data.UiContext
import com.ft.sdk.sessionreplay.compose.internal.mappers.semantics.CircularIndicator
import com.ft.sdk.sessionreplay.compose.internal.reflection.MaterialControlReader.Indicator
import com.ft.sdk.sessionreplay.compose.internal.utils.SemanticsUtils
import com.ft.sdk.sessionreplay.internal.async.NoopDataQueueHandler
import com.ft.sdk.sessionreplay.model.ImageWireframe
import com.ft.sdk.sessionreplay.utils.AsyncJobStatusCallback
import com.ft.sdk.sessionreplay.utils.GlobalBounds
import com.ft.sdk.sessionreplay.utils.NoOpInternalLogger
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class CircularIndicatorCacheTest {
    private val worker = ComposeImageClipTest.HeldExecutor()
    private val log = NoOpInternalLogger()
    private var encodes = 0
    private var pending = 0
    private val jobs = object : AsyncJobStatusCallback {
        override fun jobStarted() { pending++ }
        override fun jobFinished() { pending-- }
    }
    private val resolver = ResourceResolver(
        BitmapCachesManager(ResourcesLRUCache(), null, log), worker, null, null,
        { encodes++; byteArrayOf(encodes.toByte()) }, log, MD5HashGenerator(log), NoopDataQueueHandler()
    )
    private val context = UiContext(
        null, 1f, IntOffset.Zero, TextAndInputPrivacy.MASK_ALL, ImagePrivacy.MASK_NONE,
        imageWireframeHelper = DefaultImageWireframeHelper(log, resolver, null, null, null)
    )
    private val indicator = Indicator(
        GlobalBounds(0, 0, 40, 40), Color.Red.value.toLong(), Color.Blue.value.toLong(), Stroke(4f)
    )
    private val renderer = CircularIndicator(SemanticsUtils())

    private fun capture(indices: IntRange): List<String> {
        renderer.beginSnapshot()
        val frames = indices.map {
            renderer.map(it.toLong(), indicator, it / 128f, context, jobs) as ImageWireframe
        }
        worker.drain()
        assertEquals(0, pending)
        return frames.map { requireNotNull(it.resourceId) }
    }

    @Test fun oversizeScanRetainsEightAndAdmitsANewScreen() {
        for (n in listOf(8, 9, 12)) {
            val first = capture(1..n)
            val before = encodes
            repeat(10) {
                val current = capture(1..n)
                assertEquals(first.take(8), current.take(8))
            }
            assertEquals((n - 8) * 10, encodes - before)
        }
        val next = capture(21..28)
        val before = encodes
        assertEquals(next, capture(21..28))
        assertEquals(before, encodes)
    }

    @Test fun animationNeverReusesStaleProgressAndMaskingSchedulesNothing() {
        repeat(10) { i -> capture((9 * i + 1)..(9 * i + 9)) }
        assertEquals(90, encodes)
        assertNull(renderer.map(1, indicator, 0.5f, context.copy(imagePrivacy = ImagePrivacy.MASK_ALL), jobs))
        assertEquals(0, pending)
        assertTrue(worker.queue.isEmpty())
    }
}
