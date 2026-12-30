package com.ft.sdk.sessionreplay.compose

import android.view.Window
import android.widget.FrameLayout
import androidx.test.core.app.ActivityScenario
import com.ft.sdk.sessionreplay.internal.SessionReplayLifecycleCallback
import com.ft.sdk.sessionreplay.internal.recorder.DefaultOptionSelectorDetector
import com.ft.sdk.sessionreplay.internal.recorder.ViewUtilsInternal
import com.ft.sdk.sessionreplay.internal.recorder.callback.OnWindowRefreshedCallback
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComponentActivityReplayTest {
    @Test
    fun plainContainerPassesWindowFiltersWithoutAppCompat() {
        ActivityScenario.launch(ReplayTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val container = FrameLayout(activity)
                assertFalse(ViewUtilsInternal().isSystemNoise(container))
                assertFalse(DefaultOptionSelectorDetector().isOptionSelector(container))
            }
        }
    }

    @Test
    fun windowTrackingWorksWithoutFragment() {
        // This test APK uses ComponentActivity without the optional Fragment runtime.
        val added = mutableListOf<Window>()
        val removed = mutableListOf<Window>()
        val lifecycle = SessionReplayLifecycleCallback(object : OnWindowRefreshedCallback {
            override fun onWindowsAdded(windows: List<Window>) { added.addAll(windows) }
            override fun onWindowsRemoved(windows: List<Window>) { removed.addAll(windows) }
        })

        ActivityScenario.launch(ReplayTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val expected = listOf(activity.window)
                lifecycle.setCurrentWindow(activity)
                lifecycle.registerFragmentLifecycleCallbacks(activity)
                lifecycle.onActivityCreated(activity, null)
                lifecycle.onActivityResumed(activity)
                assertEquals(expected, added)
                assertEquals(expected, lifecycle.currentWindows)

                lifecycle.onActivityPaused(activity)
                assertEquals(expected, removed)
                assertTrue(lifecycle.currentWindows.isEmpty())
                lifecycle.onActivityDestroyed(activity)
                lifecycle.unregisterFragmentLifecycleCallbacks()
            }
        }
    }
}
