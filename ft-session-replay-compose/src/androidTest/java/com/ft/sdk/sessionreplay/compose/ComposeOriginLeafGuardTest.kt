/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.ft.sdk.sessionreplay.compose

import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.scrollBy
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.ft.sdk.sessionreplay.compose.internal.utils.SemanticsUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComposeOriginLeafGuardTest {
    @Test fun onlyFullRootBackgroundCanBeALeafAtTheOrigin() {
        lateinit var view: ComposeView
        ActivityScenario.launch(ReplayTestActivity::class.java).use { scenario ->
            scenario.onActivity { host ->
                view = ComposeView(host).apply {
                    setContent {
                        Box(Modifier.fillMaxSize()) {
                            Box(Modifier.fillMaxSize().background(Color.Red).testTag("backdrop"))
                            Box(Modifier.size(40.dp).background(Color.Blue).testTag("small"))
                        }
                    }
                }
                host.setContentView(view)
            }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.onActivity {
                val utils = SemanticsUtils()
                val root = checkNotNull(utils.findRootSemanticsNode(view))
                val nodes = root.children.associateBy { it.config.getOrNull(SemanticsProperties.TestTag) }
                assertFalse(utils.isNodePositionUnavailable(nodes.getValue("backdrop"), true))
                assertTrue(utils.isNodePositionUnavailable(nodes.getValue("small"), true))
            }
        }
    }

    @Test fun keepsRootImageInsideNativeScrollView() {
        checkImage(unavailable = false, nativeScroll = true) { Photo(Modifier.fillMaxSize()) }
    }

    @Test fun skipsImageFillingOnlyItsParent() {
        checkImage(unavailable = true, fillsRoot = false) {
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.size(48.dp).testTag("card")) { Photo(Modifier.fillMaxSize()) }
            }
        }
    }

    @Test fun skipsViewportImageInLazyColumn() {
        checkImage(unavailable = true) {
            LazyColumn(Modifier.fillMaxSize(), state = rememberLazyListState(1)) {
                items(3) { Photo(Modifier.fillParentMaxSize()) }
            }
        }
    }

    @Test fun skipsViewportImageInLazyRow() {
        checkImage(unavailable = true) {
            LazyRow(Modifier.fillMaxSize(), state = rememberLazyListState(1)) {
                items(3) { Photo(Modifier.fillParentMaxSize()) }
            }
        }
    }

    @Test fun skipsImageWhenAnAncestorAboveItsParentHandlesScroll() {
        checkImage(unavailable = true) {
            Box(Modifier.fillMaxSize().semantics { scrollBy { _, _ -> true } }) {
                Box(Modifier.fillMaxSize().testTag("parent")) { Photo(Modifier.fillMaxSize()) }
            }
        }
    }

    @Test fun skipsPreviouslyPlacedImageAfterLayoutStopsPlacingIt() {
        val place = mutableStateOf(true)
        lateinit var view: ComposeView
        lateinit var image: SemanticsNode
        val utils = SemanticsUtils()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        ActivityScenario.launch(ReplayTestActivity::class.java).use { scenario ->
            scenario.onActivity { host ->
                view = ComposeView(host)
                view.setContent {
                    Layout(content = { Photo(Modifier.fillMaxSize()) }) { children, constraints ->
                        val child = children.single().measure(constraints)
                        layout(child.width, child.height) {
                            if (place.value) child.place(0, 0)
                        }
                    }
                }
                host.setContentView(view)
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity {
                image = checkNotNull(findImage(checkNotNull(utils.findRootSemanticsNode(view))))
                assertTrue(image.layoutInfo.isPlaced)
                place.value = false
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity {
                assertFalse(image.layoutInfo.isPlaced)
                assertTrue(utils.isNodePositionUnavailable(image, isLeaf = true))
            }
        }
    }

    @Composable private fun Photo(modifier: Modifier) {
        Image(ColorPainter(Color.Red), "photo", modifier)
    }

    private fun checkImage(
        unavailable: Boolean,
        fillsRoot: Boolean = true,
        nativeScroll: Boolean = false,
        content: @Composable () -> Unit
    ) {
        lateinit var view: ComposeView
        ActivityScenario.launch(ReplayTestActivity::class.java).use { scenario ->
            scenario.onActivity { host ->
                view = ComposeView(host).apply { setContent(content) }
                if (nativeScroll) {
                    // Give the Compose root a bounded height inside the scrolling content.
                    val contentView = LinearLayout(host).apply {
                        orientation = LinearLayout.VERTICAL
                        minimumHeight = 2 * host.resources.displayMetrics.heightPixels
                        addView(view, MATCH_PARENT, 240)
                    }
                    host.setContentView(ScrollView(host).apply { addView(contentView) })
                } else {
                    host.setContentView(view)
                }
            }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.onActivity {
                val utils = SemanticsUtils()
                val root = checkNotNull(utils.findRootSemanticsNode(view))
                val image = checkNotNull(findImage(root))
                assertTrue(image.children.isEmpty())
                assertEquals(Offset.Zero, image.positionInRoot)
                assertTrue(image.layoutInfo.isAttached && image.layoutInfo.isPlaced)
                assertFalse(image.boundsInRoot.isEmpty)
                assertEquals(fillsRoot, image.boundsInRoot == root.boundsInRoot)
                assertEquals(unavailable, utils.isNodePositionUnavailable(image, isLeaf = true))
            }
        }
    }

    private fun findImage(node: SemanticsNode): SemanticsNode? {
        if (node.config.getOrNull(SemanticsProperties.Role) == Role.Image) return node
        return node.children.firstNotNullOfOrNull { findImage(it) }
    }
}
