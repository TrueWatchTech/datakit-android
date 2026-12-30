package com.ft.sdk.sessionreplay.compose

import android.content.ComponentCallbacks
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.ft.sdk.sessionreplay.compose.internal.utils.PainterSnapshots
import com.ft.sdk.sessionreplay.compose.internal.utils.SemanticsUtils
import com.ft.sdk.sessionreplay.internal.processor.RecordedQueuedItemContext
import com.ft.sdk.sessionreplay.internal.recorder.mapper.QueueStatusCallback
import com.ft.sdk.sessionreplay.utils.SessionReplayRumContext
import org.junit.Assert.*
import org.junit.Test

class PainterSnapshotDeviceTest {
    @Test fun oversizedPageReusesRealSnapshotsAndReleasesSpaceOnNavigationAndTrim() {
        val source = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        source.eraseColor(android.graphics.Color.RED)
        val bitmap = source.asImageBitmap()
        lateinit var view: ComposeView
        ActivityScenario.launch(ReplayTestActivity::class.java).use { scenario ->
            scenario.onActivity { host ->
                view = ComposeView(host)
                view.setContent { Image(bitmap, "photo") }
                host.setContentView(view)
            }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.onActivity { host ->
                val node = checkNotNull(SemanticsUtils().findRootSemanticsNode(view))
                val snapshots = PainterSnapshots()
                val painters = List(130) { BitmapPainter(bitmap) }
                fun capture(index: Int) = checkNotNull(
                    snapshots.snapshot(source, painters[index], node, null, ContentScale.None, 0.5f, null)
                )
                fun begin(rum: SessionReplayRumContext) {
                    snapshots.beginSnapshot(object : QueueStatusCallback(null) {
                        override fun getResourceContext() = RecordedQueuedItemContext(1L, rum)
                    })
                }
                val first = SessionReplayRumContext("app", "session", "one")
                begin(first)
                val page = (0..64).map(::capture)
                assertEquals(64 * 64 * 4, page.first().allocationByteCount)
                begin(SessionReplayRumContext()) // invalid context
                begin(first.clone())
                assertNotSame(page.last(), capture(64))
                repeat(64) { assertSame(page[it], capture(it)) }
                begin(SessionReplayRumContext("app", "session", "two"))
                val next = (65..128).map(::capture)
                repeat(64) { assertSame(next[it], capture(it + 65)) }
                val app = object : ContextWrapper(host) {
                    val registrations = mutableListOf<ComponentCallbacks2>()
                    override fun getApplicationContext(): Context = this
                    override fun registerComponentCallbacks(callback: ComponentCallbacks) {
                        registrations.add(callback as ComponentCallbacks2)
                    }
                }
                snapshots.registerMemoryCallbacks(app)
                snapshots.registerMemoryCallbacks(app)
                val callback = app.registrations.single()
                callback.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
                assertSame(next.last(), capture(128))
                assertNotSame(next.first(), capture(65))
                callback.onLowMemory()
                assertNotSame(next.last(), capture(128))
                assertFalse(next.last().isRecycled)
                assertFalse(page.first().isRecycled)
            }
        }
    }
}
