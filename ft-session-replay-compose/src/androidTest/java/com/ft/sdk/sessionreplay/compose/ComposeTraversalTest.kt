package com.ft.sdk.sessionreplay.compose

import android.graphics.Point
import android.widget.TextView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.OutlinedTextField
import androidx.compose.material.Slider
import androidx.compose.material.LinearProgressIndicator
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.ft.sdk.sessionreplay.ImagePrivacy
import com.ft.sdk.sessionreplay.TextAndInputPrivacy
import com.ft.sdk.sessionreplay.TouchPrivacy
import com.ft.sdk.sessionreplay.internal.TouchPrivacyManager
import com.ft.sdk.sessionreplay.internal.recorder.resources.DefaultImageWireframeHelper
import com.ft.sdk.sessionreplay.model.PlaceholderWireframe
import com.ft.sdk.sessionreplay.model.ShapeWireframe
import com.ft.sdk.sessionreplay.model.TextWireframe
import com.ft.sdk.sessionreplay.recorder.MappingContext
import com.ft.sdk.sessionreplay.utils.NoOpInternalLogger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComposeTraversalTest {
    @Test fun basicTextUsesComposeDefaultAndPreservesExplicitSizeAndPlainTextBounds() {
        val context = MappingContext(
            null, DefaultImageWireframeHelper(null, null, null, null, null), false,
            TextAndInputPrivacy.MASK_SENSITIVE_INPUTS, ImagePrivacy.MASK_ALL,
            TouchPrivacyManager(TouchPrivacy.SHOW), null
        )
        lateinit var view: ComposeView
        ActivityScenario.launch(ReplayTestActivity::class.java).use { scenario ->
            scenario.onActivity { host ->
                view = ComposeView(host)
                view.setContent {
                    Column(Modifier.padding(12.dp)) {
                        BasicText("Basic")
                        BasicText("Explicit", Modifier.size(120.dp, 40.dp), style = TextStyle(fontSize = 22.sp))
                        BasicTextField("Editable", onValueChange = {})
                    }
                }
                host.setContentView(view)
            }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.onActivity {
                val mapper = ComposeExtensionSupport().getCustomViewMappers().single { it.supportsView(view) }
                val texts = mapper.unsafeMapper.map(view, context, NoImageJobs, NoOpInternalLogger())
                    .filterIsInstance<TextWireframe>().associateBy { it.text }
                assertEquals(14L, texts.getValue("Basic").textStyle.size)
                assertEquals(14L, texts.getValue("Editable").textStyle.size)
                assertEquals(22L, texts.getValue("Explicit").textStyle.size)
                assertEquals(120L, texts.getValue("Explicit").width)
            }
        }
    }

    @Test fun clipsPartialLazyRowAndSkipsItsOffscreenText() {
        val context = MappingContext(
            null, DefaultImageWireframeHelper(null, null, null, null, null), false,
            TextAndInputPrivacy.MASK_SENSITIVE_INPUTS, ImagePrivacy.MASK_ALL,
            TouchPrivacyManager(TouchPrivacy.SHOW), null
        )
        lateinit var view: ComposeView
        ActivityScenario.launch(ReplayTestActivity::class.java).use { scenario ->
            scenario.onActivity { host ->
                view = ComposeView(host)
                view.setContent {
                    Box(Modifier.fillMaxSize().padding(8.dp)) {
                        LazyColumn(Modifier.size(160.dp, 80.dp)) {
                            items(3) { index ->
                                Box(Modifier.size(160.dp, 64.dp).background(Color.Red).semantics { }) {
                                    BasicText("row $index", Modifier.padding(top = 24.dp))
                                }
                            }
                        }
                    }
                }
                host.setContentView(view)
            }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.onActivity {
                val mapper = ComposeExtensionSupport().getCustomViewMappers().single { it.supportsView(view) }
                val frames = mapper.unsafeMapper.map(view, context, NoImageJobs, NoOpInternalLogger())
                val rows = frames.filterIsInstance<ShapeWireframe>().filter { it.shapeStyle?.backgroundColor == "#ff0000ff" }
                assertEquals(rows.joinToString { it.toJson().toString() }, 2, rows.size)
                assertEquals(48L, rows.last().clip.bottom)
                assertEquals(listOf("row 0"), frames.filterIsInstance<TextWireframe>().map { it.text })
            }
        }
    }

    @Test fun inputMaskHidesSliderAndSwitchChildrenButKeepsReadOnlyProgress() {
        val context = MappingContext(
            null, DefaultImageWireframeHelper(null, null, null, null, null), false,
            TextAndInputPrivacy.MASK_ALL_INPUTS, ImagePrivacy.MASK_ALL,
            TouchPrivacyManager(TouchPrivacy.SHOW), null
        )
        lateinit var view: ComposeView
        ActivityScenario.launch(ReplayTestActivity::class.java).use { scenario ->
            scenario.onActivity { host ->
                view = ComposeView(host)
                view.setContent {
                    Column(Modifier.padding(12.dp)) {
                        Slider(0.25f, {}, colors = androidx.compose.material.SliderDefaults.colors(
                            activeTrackColor = Color.Red, thumbColor = Color.Red
                        ))
                        Box(Modifier.size(52.dp).background(Color.Red).semantics { role = Role.Switch }) {
                            BasicText("thumb")
                        }
                        LinearProgressIndicator(progress = 0.5f, color = Color.Green)
                    }
                }
                host.setContentView(view)
            }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.onActivity {
                val mapper = ComposeExtensionSupport().getCustomViewMappers().single { it.supportsView(view) }
                val frames = mapper.unsafeMapper.map(view, context, NoImageJobs, NoOpInternalLogger())
                val colors = frames.filterIsInstance<ShapeWireframe>().map { it.shapeStyle?.backgroundColor }
                assertFalse(colors.contains("#ff0000ff"))
                assertTrue(colors.contains("#00ff00ff"))
                assertTrue(frames.none { it is TextWireframe })
            }
        }
    }

    @Test fun inputMaskKeepsOrdinaryLabelsAndDoesNotTreatEveryWeightedToggleAsASegment() {
        val context = MappingContext(
            null, DefaultImageWireframeHelper(null, null, null, null, null), false,
            TextAndInputPrivacy.MASK_ALL_INPUTS, ImagePrivacy.MASK_ALL,
            TouchPrivacyManager(TouchPrivacy.SHOW), null
        )
        lateinit var view: ComposeView
        ActivityScenario.launch(ReplayTestActivity::class.java).use { scenario ->
            scenario.onActivity { host ->
                view = ComposeView(host)
                view.setContent {
                    Column(Modifier.background(Color.White).padding(12.dp)) {
                        Row {
                            Box(Modifier.weight(1f).semantics { toggleableState = ToggleableState.On }) {
                                BasicText("Ordinary label")
                            }
                        }
                        OutlinedTextField("private input", {}, label = { BasicText("Title") })
                    }
                }
                host.setContentView(view)
            }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.onActivity {
                val mapper = ComposeExtensionSupport().getCustomViewMappers().single { it.supportsView(view) }
                val labels = mapper.unsafeMapper.map(view, context, NoImageJobs, NoOpInternalLogger())
                    .filterIsInstance<TextWireframe>().map { it.text }
                assertTrue(labels.toString(), "Ordinary label" in labels)
                assertTrue(labels.toString(), "Title" in labels)
                assertFalse(labels.toString(), "private input" in labels)
                assertTrue(labels.toString(), "***" in labels)
            }
        }
    }

    @Test fun paddedScrollBackgroundStartsAtTheEmbeddedOwner() {
        val context = MappingContext(
            null, DefaultImageWireframeHelper(null, null, null, null, null), false,
            TextAndInputPrivacy.MASK_SENSITIVE_INPUTS, ImagePrivacy.MASK_ALL,
            TouchPrivacyManager(TouchPrivacy.SHOW), null
        )
        lateinit var view: ComposeView
        ActivityScenario.launch(ReplayTestActivity::class.java).use { scenario ->
            scenario.onActivity { host ->
                view = ComposeView(host)
                view.setPadding(40, 148, 0, 0)
                view.setContent {
                    Column(
                        Modifier.fillMaxSize().background(Color.Red)
                            .verticalScroll(rememberScrollState()).padding(12.dp)
                    ) {
                        BasicText("Below the header")
                    }
                }
                host.setContentView(view)
            }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.onActivity {
                val owner = view.getChildAt(0)
                val location = IntArray(2)
                owner.getLocationOnScreen(location)
                val density = view.resources.displayMetrics.density
                val mapper = ComposeExtensionSupport().getCustomViewMappers().single { it.supportsView(view) }
                val frames = mapper.unsafeMapper.map(view, context, NoImageJobs, NoOpInternalLogger())
                val background = frames.filterIsInstance<ShapeWireframe>().single()
                assertEquals((location[1] / density).toLong(), background.y)
                assertEquals((location[0] / density).toLong(), background.x)
                assertEquals((owner.width / density).toLong(), background.width)
                assertEquals((owner.height / density).toLong(), background.height)
            }
        }
    }

    @Test fun skipsOriginLeafAndHiddenChildrenAndPreservesInputTouchAndInterop() {
        val touches = TouchPrivacyManager(TouchPrivacy.SHOW)
        val interop = PlaceholderWireframe(99, 1, 2, 3, 4, null, "interop")
        var calls = 0
        val context = MappingContext(
            null, DefaultImageWireframeHelper(null, null, null, null, null), false,
            TextAndInputPrivacy.MASK_SENSITIVE_INPUTS, ImagePrivacy.MASK_ALL, touches
        ) { _, _ ->
            calls++
            listOf(interop)
        }
        lateinit var view: ComposeView
        ActivityScenario.launch(ReplayTestActivity::class.java).use { scenario ->
            scenario.onActivity { host ->
                view = ComposeView(host)
                view.setPadding(56, 180, 0, 0)
                view.setContent {
                    Column {
                        BasicText("origin")
                        BasicText("visible", Modifier.sessionReplayTouchPrivacy(TouchPrivacy.HIDE))
                        Box(Modifier.sessionReplayHide(true)) { BasicText("hidden child") }
                        BasicTextField(
                            value = "private", onValueChange = {},
                            modifier = Modifier.padding(2.dp).background(Color.Red, RoundedCornerShape(4.dp))
                                .sessionReplayTextAndInputPrivacy(TextAndInputPrivacy.MASK_ALL_INPUTS)
                        )
                        // No drawBehind: the checkbox mapper must use its manual fallback.
                        Box(Modifier.size(20.dp).semantics { role = Role.Checkbox })
                        AndroidView(factory = { TextView(it) }, modifier = Modifier.size(20.dp))
                    }
                }
                host.setContentView(view)
            }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.onActivity {
                val owner = view.getChildAt(0)
                val location = IntArray(2)
                owner.getLocationOnScreen(location)
                val density = view.resources.displayMetrics.density
                val mappers = ComposeExtensionSupport().getCustomViewMappers()
                val frames = mappers.single { it.supportsView(view) }.unsafeMapper
                    .map(view, context, NoImageJobs, NoOpInternalLogger())
                val text = frames.filterIsInstance<TextWireframe>()
                assertEquals(listOf("visible", "***"), text.map { it.text })
                val hidden = frames.filterIsInstance<PlaceholderWireframe>()
                assertEquals(listOf("Hidden", "interop"), hidden.map { it.label })
                assertEquals(1, calls)
                assertEquals(interop, frames.last())
                val shapes = frames.filterIsInstance<ShapeWireframe>()
                assertTrue(shapes.any { it.shapeStyle?.cornerRadius?.toFloat() == 4f })
                assertTrue(shapes.any { it.width == 20L && it.height == 20L })
                touches.updateCurrentTouchOverrideAreas()
                val y = ((text.first().y + text.first().height / 2) * density).toInt()
                val x = location[0] + 1
                assertEquals((location[0] / density).toLong(), text.first().x)
                assertTrue(text.first().y > (location[1] / density).toLong())
                assertTrue(hidden.first().y >= text.first().y)
                assertFalse(touches.shouldRecordTouch(Point(x, y)))
                assertTrue(touches.shouldRecordTouch(Point(1, y - location[1])))
                assertTrue(touches.shouldRecordTouch(Point(x, location[1] - 1)))

                // A moved host must be remeasured, including when mapped directly.
                view.translationY = 40 * density
                val moved = mappers.single { it.supportsView(owner) }.unsafeMapper
                    .map(owner, context, NoImageJobs, NoOpInternalLogger())
                assertEquals(text.first().y + 40, moved.filterIsInstance<TextWireframe>().first().y)
                assertEquals(interop, moved.last())
                assertEquals(2, calls)

                // AndroidView callbacks belong to the current capture, including a missing one.
                val mapper = mappers.single { it.supportsView(view) }.unsafeMapper
                val noCallback = MappingContext(
                    null, context.imageWireframeHelper, false, context.textAndInputPrivacy,
                    context.imagePrivacy, touches, null
                )
                val skipped = mapper.map(view, noCallback, NoImageJobs, NoOpInternalLogger())
                assertFalse(skipped.contains(interop))
                val replacement = PlaceholderWireframe(100, 1, 2, 3, 4, null, "next")
                val nextContext = MappingContext(
                    null, context.imageWireframeHelper, false, context.textAndInputPrivacy,
                    context.imagePrivacy, touches
                ) { _, _ -> listOf(replacement) }
                assertEquals(replacement, mapper.map(view, nextContext, NoImageJobs, NoOpInternalLogger()).last())
                assertEquals(2, calls)
            }
        }
    }
}
