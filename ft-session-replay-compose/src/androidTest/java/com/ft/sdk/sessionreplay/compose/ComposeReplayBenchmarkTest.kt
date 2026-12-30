package com.ft.sdk.sessionreplay.compose

import android.graphics.Bitmap
import android.os.Debug
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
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
import com.ft.sdk.sessionreplay.internal.recorder.resources.DefaultImageWireframeHelper
import com.ft.sdk.sessionreplay.model.PlaceholderWireframe
import com.ft.sdk.sessionreplay.model.TextWireframe
import com.ft.sdk.sessionreplay.model.Wireframe
import com.ft.sdk.sessionreplay.recorder.MappingContext
import com.ft.sdk.sessionreplay.utils.AsyncJobStatusCallback
import com.ft.sdk.sessionreplay.utils.DefaultColorStringFormatter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ReplayTestActivity : ComponentActivity()

internal object NoImageJobs : AsyncJobStatusCallback {
    override fun jobStarted() = error("Masked images must not start a job")
    override fun jobFinished() = error("Unexpected image job")
}

/** Default checks output. Use -e replayMode time, allocation, trace, firstTrace or cpu separately. */
class ComposeReplayBenchmarkTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val mode = InstrumentationRegistry.getArguments().getString("replayMode", "verify")
    private val scroll = ScrollState(0)
    private val utils = SemanticsUtils()
    private val mapper = RootSemanticsNodeMapper(DefaultColorStringFormatter.get(), utils)
    private val context = MappingContext(
        null, DefaultImageWireframeHelper(null, null, null, null, null), false,
        TextAndInputPrivacy.MASK_SENSITIVE_INPUTS, ImagePrivacy.MASK_ALL,
        TouchPrivacyManager(TouchPrivacy.SHOW), null
    )
    private lateinit var view: ComposeView

    @Test fun textList() = runScene("text", null)

    @Test fun maskedImages() {
        when (mode) {
            "portrait" -> runScene(mode, Bitmap.createBitmap(1080, 1920, Bitmap.Config.ARGB_8888))
            "landscape" -> runScene(mode, Bitmap.createBitmap(3840, 2160, Bitmap.Config.ARGB_8888))
            else -> runScene("images", Bitmap.createBitmap(384, 256, Bitmap.Config.ARGB_8888))
        }
    }

    private fun runScene(scene: String, source: Bitmap?) {
        val output = File(instrumentation.targetContext.filesDir, scene)
        ActivityScenario.launch(ReplayTestActivity::class.java).use { activity ->
            activity.onActivity { host ->
                view = ComposeView(host)
                view.setContent { Content(source) }
                host.setContentView(view)
            }
            instrumentation.waitForIdleSync()
            if (mode == "firstTrace" || mode == "cpu") {
                activity.onActivity {
                    if (mode == "cpu") {
                        measureCpu(output)
                    } else {
                        trace(output)
                    }
                }
                return
            }
            activity.onActivity {
                if (!largeImage) check(scroll.maxValue in 1 until Int.MAX_VALUE)
                val frames = capture()
                if (source == null) {
                    assertEquals(24, frames.count { it is TextWireframe })
                } else {
                    val images = frames.filterIsInstance<PlaceholderWireframe>()
                    assertEquals(if (largeImage) 1 else 10, images.size)
                    assertTrue(images.all { it.label == "Image" && it.clip == null })
                    assertTrue(images.all { (it.width > it.height) == (source.width > source.height) })
                }
            }
            when (mode) {
                "time" -> measureTime(activity, output)
                "allocation" -> activity.onActivity {
                    repeat(30) { capture() }
                    // Process-wide ART bytes. No serialization, scrolling or disk I/O inside the batch.
                    val before = allocated()
                    repeat(100) { capture() }
                    val bytes = allocated() - before
                    check(bytes > 0)
                    output.writeText("100,$bytes")
                }
                "trace" -> activity.onActivity { trace(output) }
                "portrait", "landscape" -> activity.onActivity {
                    trace(output)
                    output.writeText(capture().joinToString { it.toJson().toString() })
                }
                "verify" -> {
                    val results = (0 until 10).map { step ->
                        scrollTo(activity, step)
                        var json = ""
                        activity.onActivity {
                            json = capture().joinToString(prefix = "[", postfix = "]") { it.toJson().toString() }
                        }
                        json
                    }
                    assertTrue("scrolling must change geometry", results.first() != results.last())
                    output.writeText(results.joinToString("\n"))
                }
                else -> error("Unknown replayMode $mode")
            }
        }
    }

    private fun trace(output: File) {
        Debug.startMethodTracing(output.absolutePath + ".trace", 16 * 1024 * 1024)
        try {
            capture()
        } finally {
            Debug.stopMethodTracing()
        }
    }

    // Diagnostic only: launch one test method per process. Row 0 is the first capture.
    // Subsequent samples use a stationary layout to isolate mapper work from scrolling.
    private fun measureCpu(output: File) {
        val cpu = LongArray(331)
        val elapsed = LongArray(cpu.size)
        val counts = IntArray(cpu.size)
        for (i in cpu.indices) {
            val start = System.nanoTime()
            val threadStart = Debug.threadCpuTimeNanos()
            val frames = capture()
            cpu[i] = Debug.threadCpuTimeNanos() - threadStart
            elapsed[i] = System.nanoTime() - start
            counts[i] = frames.size
        }
        check(counts.first() > 0 && counts.all { it == counts.first() })
        output.writeText(cpu.indices.joinToString("\n") { "$it,${cpu[it]},${elapsed[it]},${counts[it]}" })
    }

    private fun measureTime(activity: ActivityScenario<ReplayTestActivity>, output: File) {
        val samples = LongArray(300)
        val counts = IntArray(samples.size)
        val start = SystemClock.uptimeMillis()
        for (i in -30 until samples.size) {
            val due = start + (i + 30) * 100L
            SystemClock.sleep((due - SystemClock.uptimeMillis()).coerceAtLeast(0))
            scrollTo(activity, i + 30)
            activity.onActivity {
                val before = System.nanoTime()
                val frames = capture()
                val elapsed = System.nanoTime() - before
                if (i >= 0) {
                    samples[i] = elapsed
                    counts[i] = frames.size
                }
            }
        }
        check(counts.first() > 0 && counts.all { it == counts.first() })
        output.writeText(samples.indices.joinToString("\n") { "$it,${samples[it]},${counts[it]}" })
    }

    private fun scrollTo(activity: ActivityScenario<ReplayTestActivity>, step: Int) {
        activity.onActivity {
            val target = kotlin.math.abs(step % 20 - 10) * scroll.maxValue / 10
            scroll.dispatchRawDelta((target - scroll.value).toFloat())
        }
        SystemClock.sleep(40)
        instrumentation.waitForIdleSync()
    }

    private fun allocated() = Debug.getRuntimeStat("art.gc.bytes-allocated").toLong()

    private val largeImage get() = mode == "portrait" || mode == "landscape"

    private fun capture(): List<Wireframe> = mapper.createComposeWireframes(
        checkNotNull(utils.findRootSemanticsNode(view)), view.getChildAt(0),
        context, NoImageJobs
    )

    @Composable
    private fun Content(source: Bitmap?) {
        Column(Modifier.size(300.dp, 320.dp).verticalScroll(scroll).padding(6.dp)) {
            val rows = when {
                source == null -> 24
                largeImage -> 1
                else -> 10
            }
            repeat(rows) { index ->
                val layers = Modifier.clip(RoundedCornerShape(6.dp)).background(Color.Blue)
                    .padding(3.dp).background(Color.White).padding(2.dp)
                if (source == null) {
                    BasicText("Row $index", layers.size(180.dp, 28.dp))
                } else {
                    Image(
                        source.asImageBitmap(), "Image $index", layers.size(76.dp),
                        alignment = Alignment.TopEnd, contentScale = ContentScale.Crop
                    )
                }
            }
        }
    }
}
