package com.ft.replay.r8test

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MultiChoiceSegmentedButtonRow
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import androidx.core.view.doOnPreDraw
import com.ft.sdk.sessionreplay.ImagePrivacy
import com.ft.sdk.sessionreplay.TextAndInputPrivacy
import com.ft.sdk.sessionreplay.TouchPrivacy
import com.ft.sdk.sessionreplay.compose.ComposeExtensionSupport
import com.ft.sdk.sessionreplay.internal.TouchPrivacyManager
import com.ft.sdk.sessionreplay.internal.recorder.resources.DefaultImageWireframeHelper
import com.ft.sdk.sessionreplay.model.ShapeWireframe
import com.ft.sdk.sessionreplay.model.TextWireframe
import com.ft.sdk.sessionreplay.recorder.MappingContext
import com.ft.sdk.sessionreplay.utils.NoOpAsyncJobStatusCallback
import com.ft.sdk.sessionreplay.utils.NoOpInternalLogger
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ControlsActivity : ComponentActivity() {
    val ready = CountDownLatch(1)
    val loadImages = mutableStateOf(false)
    val imagesReady = CountDownLatch(6)
    val alternate = mutableStateOf(false)
    val updated = CountDownLatch(1)
    private val host by lazy { ComposeView(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        host.setContent {
            val colors = lightColorScheme(primary = Color.Red, outline = Color.Blue, outlineVariant = Color.Green)
            MaterialTheme(colorScheme = colors) {
                Column(Modifier.padding(12.dp).width(200.dp)) {
                    LinearProgressIndicator(
                        progress = { .25f }, modifier = Modifier.width(200.dp).height(6.dp),
                        color = Color(0xFF008276), trackColor = Color(0xFFB9DCCD)
                    )
                    LinearProgressIndicator(
                        progress = { .5f }, modifier = Modifier.width(148.dp),
                        color = Color.Magenta, trackColor = Color.Cyan, drawStopIndicator = {}
                    )
                    Slider(value = 12.5f, valueRange = 10f..20f, steps = 3, onValueChange = {})
                    RadioButton(selected = true, onClick = {})
                    HorizontalDivider(color = Color(0xFFE6E8F2))
                    // Thin drawing with the same modifier types, but a non-Material fill fraction.
                    Canvas(Modifier.fillMaxWidth(.5f).height(1.dp)) { drawCircle(Color.Magenta) }
                    // Even an exact layout match is insufficient without matching draw captures.
                    Canvas(Modifier.fillMaxWidth().height(1.dp)) { drawCircle(Color.Cyan) }
                    OutlinedTextField(value = "sample", onValueChange = {}, singleLine = true)
                    ReplayLayouts(alternate.value)
                    if (loadImages.value) CoilImages(imagesReady, alternate.value, updated)
                    MultiChoiceSegmentedButtonRow {
                        repeat(2) { index ->
                            SegmentedButton(
                                checked = index == (if (alternate.value) 1 else 0),
                                onCheckedChange = {},
                                shape = SegmentedButtonDefaults.itemShape(index, 2),
                                colors = SegmentedButtonDefaults.colors(
                                    activeContainerColor = Color(0xff283950),
                                    inactiveContainerColor = Color(0xffe5eef9)
                                ),
                                icon = {}
                            ) { Text("Choice$index") }
                        }
                    }
                }
            }
        }
        setContentView(host)
        host.doOnPreDraw { ready.countDown() }
    }

    fun verify() {
        val mapper = ComposeExtensionSupport().getCustomViewMappers().single { it.supportsView(host) }
        verifyCoilImages(alternate.value) { context ->
            mapper.unsafeMapper.map(host, context, NoOpAsyncJobStatusCallback(), NoOpInternalLogger())
        }
        for (masked in listOf(false, true)) {
            val privacy = if (masked) TextAndInputPrivacy.MASK_ALL_INPUTS else TextAndInputPrivacy.MASK_SENSITIVE_INPUTS
            val context = MappingContext(
                null, DefaultImageWireframeHelper(null, null, null, null, null), false,
                privacy, ImagePrivacy.MASK_ALL, TouchPrivacyManager(TouchPrivacy.SHOW), null
            )
            val frames = mapper.unsafeMapper.map(host, context, NoOpAsyncJobStatusCallback(), NoOpInternalLogger())
            val shapes = frames.filterIsInstance<ShapeWireframe>()
            verifyLayouts(shapes, alternate.value)
            val bar = shapes.single { it.height in 5L..6L && it.shapeStyle?.backgroundColor == "#008276ff" }
            check(bar.width in 52L..54L && bar.shapeStyle?.cornerRadius?.toFloat() == bar.height / 2f) { "Fill and cap" }
            val track = shapes.single { it.shapeStyle?.backgroundColor == "#b9dccdff" }
            check(track.x - (bar.x + bar.width) in 3L..5L) { "Progress gap" }
            check(shapes.any { it.width == 4L && it.height == 4L && it.shapeStyle?.backgroundColor == "#008276ff" }) {
                "Default stop marker"
            }
            check(shapes.none { it.width == 4L && it.height == 4L && it.shapeStyle?.backgroundColor == "#ff00ffff" }) {
                "Custom progress without a stop marker"
            }
            check(shapes.none { it.width == 20L && it.height == 20L && it.border == null }) { "Unexpected thumb" }
            check(shapes.count { it.width in 3L..4L && it.height in 43L..44L } == if (masked) 0 else 1) { "Slider thumb" }
            check(shapes.any { it.height in 15L..16L } == !masked) { "Slider track" }
            check(shapes.any { it.width == 10L && it.shapeStyle?.backgroundColor == "#ff0000ff" } == !masked) {
                "Radio selection"
            }
            val lines = shapes.filter { it.height == 1L && it.width > 60L && it.border == null }
            check(lines.size == 1 && lines.single().shapeStyle?.backgroundColor == "#e6e8f2ff") {
                "Expected one divider, found " + lines.map { it.width to it.shapeStyle?.backgroundColor }
            }
            check(shapes.any { it.border?.color == "#0000ffff" }) { "Text field outline" }
            val labels = frames.filterIsInstance<TextWireframe>().map { it.text }
            val expected = if (masked) listOf("***") else listOf("sample", "Choice0", "Choice1")
            check(labels.sorted() == expected.sorted()) { "Input and segment privacy: $labels" }
            // Each end segment uses two clipped copies to draw its different corner radii.
            val segments = shapes.filter {
                it.shapeStyle?.backgroundColor in setOf("#283950ff", "#e5eef9ff")
            }
            val fills = segments.sortedBy { it.x }.map { it.shapeStyle?.backgroundColor }
            val colors = listOf("#283950ff", "#283950ff", "#e5eef9ff", "#e5eef9ff")
            val reversed = alternate.value != (host.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL)
            val expectedFills = if (masked) emptyList() else if (reversed) colors.reversed() else colors
            check(fills == expectedFills && segments.all { it.clip != null }) {
                "Segment selection privacy: $segments"
            }
        }
    }
}

// Run inside the same minified APK. External test references must not keep the SDK or Material classes alive.
class ReplayR8Test : Instrumentation() {
    override fun onCreate(arguments: Bundle?) = start()

    override fun onStart() {
        val result = runCatching {
            val intent = Intent(targetContext, ControlsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val activity = startActivitySync(intent) as ControlsActivity
            check(activity.ready.await(10, TimeUnit.SECONDS)) { "No frame" }
            // startActivitySync waits for idle, so start the fades only after the activity is ready.
            runOnMainSync { activity.loadImages.value = true }
            check(activity.imagesReady.await(10, TimeUnit.SECONDS)) {
                "Coil requests still pending: ${activity.imagesReady.count}"
            }
            fun verifyFrame() {
                val checks = java.util.concurrent.FutureTask { activity.verify() }
                runOnMainSync(checks)
                checks.get()
            }
            verifyFrame()
            runOnMainSync { activity.alternate.value = true }
            check(activity.updated.await(5, TimeUnit.SECONDS)) { "No recomposition" }
            verifyFrame()
        }
        val report = Bundle().apply {
            putString("replay", result.exceptionOrNull()?.stackTraceToString() ?: "PASS")
        }
        finish(if (result.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED, report)
    }
}
