/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */
package com.ft.sdk.sessionreplay.compose.internal.mappers.semantics
import com.ft.sdk.sessionreplay.model.*

import android.graphics.Color
import android.graphics.Rect
import android.util.Log
import android.view.View
import android.view.WindowManager
import androidx.annotation.UiThread
import androidx.compose.ui.graphics.toAndroidRectF
import androidx.compose.ui.layout.LayoutInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.window.DialogWindowProvider
import com.ft.sdk.sessionreplay.TextAndInputPrivacy
import com.ft.sdk.sessionreplay.compose.internal.data.UiContext
import com.ft.sdk.sessionreplay.compose.internal.hasScrollSemantics
import com.ft.sdk.sessionreplay.compose.internal.replayRole
import com.ft.sdk.sessionreplay.compose.internal.isAdjustable
import com.ft.sdk.sessionreplay.compose.internal.utils.screenBounds
import com.ft.sdk.sessionreplay.compose.internal.reflection.Material3Draw
import com.ft.sdk.sessionreplay.compose.internal.reflection.MaterialControlReader
import com.ft.sdk.sessionreplay.compose.internal.utils.SemanticsUtils
import com.ft.sdk.sessionreplay.compose.internal.utils.withinComposeBenchmarkSpan
import com.ft.sdk.sessionreplay.internal.TouchPrivacyManager
import com.ft.sdk.sessionreplay.recorder.MappingContext
import com.ft.sdk.sessionreplay.utils.AsyncJobStatusCallback
import com.ft.sdk.sessionreplay.utils.ColorStringFormatter
import kotlin.math.roundToInt

internal class RootSemanticsNodeMapper(
    private val colorStringFormatter: ColorStringFormatter,
    private val semanticsUtils: SemanticsUtils = SemanticsUtils(),
    private val semanticsNodeMapper: Map<Role, SemanticsNodeMapper> = mapOf(
        Role.RadioButton to RadioButtonSemanticsNodeMapper(colorStringFormatter, semanticsUtils),
        Role.Tab to TabSemanticsNodeMapper(colorStringFormatter, semanticsUtils),
        Role.Button to ButtonSemanticsNodeMapper(colorStringFormatter, semanticsUtils),
        Role.Image to ImageSemanticsNodeMapper(colorStringFormatter, semanticsUtils),
        Role.Checkbox to CheckboxSemanticsNodeMapper(colorStringFormatter, semanticsUtils),
        Role.Switch to SwitchSemanticsNodeMapper(colorStringFormatter, semanticsUtils)
    ),
    // Text doesn't have a role in semantics, so it should be a fallback mapper.
    private val textSemanticsNodeMapper: TextSemanticsNodeMapper = TextSemanticsNodeMapper(
        colorStringFormatter
    ),
    private val textFieldSemanticsNodeMapper: TextFieldSemanticsNodeMapper = TextFieldSemanticsNodeMapper(
        colorStringFormatter
    ),
    private val containerSemanticsNodeMapper: ContainerSemanticsNodeMapper = ContainerSemanticsNodeMapper(
        colorStringFormatter,
        semanticsUtils
    ),
    private val composeHiddenMapper: ComposeHiddenMapper = ComposeHiddenMapper(
        colorStringFormatter,
        semanticsUtils
    ),
    private val sliderSemanticsNodeMapper: SliderSemanticsNodeMapper = SliderSemanticsNodeMapper(
        colorStringFormatter,
        semanticsUtils
    )
) {
    private val controls = MaterialControlReader(semanticsUtils)
    private val passiveControls = PassiveControls(colorStringFormatter, semanticsUtils, controls)
    private val pickers = PickerWireframes(colorStringFormatter, semanticsUtils, controls)
    private val interopCallbacks = InteropCallbackResolver()
    private var hasLoggedInteropMissing = false

    @UiThread
    internal fun createComposeWireframes(
        semanticsNode: SemanticsNode,
        owner: View,
        mappingContext: MappingContext,
        asyncJobStatusCallback: AsyncJobStatusCallback
    ): List<Wireframe> {
        val wireframes = mutableListOf<Wireframe>()
        withinComposeBenchmarkSpan(ROOT_NODE_SPAN_NAME, true) {
            semanticsUtils.painterSnapshots.beginSnapshot(asyncJobStatusCallback)
            sliderSemanticsNodeMapper.beginSnapshot()
            // Read the root once per snapshot so scrolling hosts and touch regions stay aligned.
            val location = IntArray(2)
            owner.getLocationOnScreen(location)
            windowDim(semanticsNode, owner)?.let { wireframes.add(it) }
            createComposerWireframes(
                semanticsNode = semanticsNode,
                wireframes = wireframes,
                backgrounds = LayoutBackgrounds(colorStringFormatter, semanticsUtils, pickers),
                parentLayout = null,
                touchPrivacyManager = mappingContext.touchPrivacyManager,
                parentUiContext = UiContext(
                    parentContentColor = null,
                    density = semanticsNode.layoutInfo.density.density,
                    screenOffsetPx = IntOffset(location[0], location[1]),
                    imagePrivacy = mappingContext.imagePrivacy,
                    textAndInputPrivacy = mappingContext.textAndInputPrivacy,
                    imageWireframeHelper = mappingContext.imageWireframeHelper
                ),
                asyncJobStatusCallback = asyncJobStatusCallback,
                mappingContext = mappingContext
            )
        }
        semanticsUtils.painterSnapshots.registerMemoryCallbacks(owner.context)
        return wireframes
    }

    // Android draws this layer behind the whole dialog window, outside its Compose layout.
    private fun windowDim(root: SemanticsNode, owner: View): ShapeWireframe? {
        val dialog = owner.parent as? DialogWindowProvider ?: return null
        val attributes = dialog.window.attributes
        if (attributes.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND == 0) return null
        val dim = attributes.dimAmount
        if (!dim.isFinite() || dim <= 0f) return null
        val frame = Rect()
        owner.getWindowVisibleDisplayFrame(frame)
        val density = root.layoutInfo.density.density
        if (frame.isEmpty || density <= 0f) return null
        val color = Color.argb((dim.coerceAtMost(1f) * 255).roundToInt(), 0, 0, 0)
        return ShapeWireframe(
            wireframeId(root.id, Int.MAX_VALUE), (frame.left / density).toLong(), (frame.top / density).toLong(),
            (frame.width() / density).toLong(), (frame.height() / density).toLong(), null,
            ShapeStyle(colorStringFormatter.formatColorAsHexString(color), null, null), null
        )
    }

    @Suppress("ReturnCount")
    @UiThread
    private fun createComposerWireframes(
        semanticsNode: SemanticsNode,
        touchPrivacyManager: TouchPrivacyManager,
        wireframes: MutableList<Wireframe>,
        backgrounds: LayoutBackgrounds,
        parentLayout: LayoutInfo?,
        inLazyViewport: Boolean = false,
        parentUiContext: UiContext,
        asyncJobStatusCallback: AsyncJobStatusCallback,
        mappingContext: MappingContext
    ) {
        // Inactive Material 3 TimeInput fields can retain bounds and text while unplaced.
        if (!semanticsNode.layoutInfo.isPlaced) return
        val children = semanticsNode.children
        // A placed lazy item can have no visible pixels. Do not enqueue resources for its leaves.
        if (inLazyViewport && children.isEmpty() && semanticsNode.boundsInRoot.isEmpty) return
        if (semanticsUtils.isNodePositionUnavailable(semanticsNode, children.isEmpty())) {
            // If we cant get the real position, we skip the node.
            // This is to prevent visual artifacts of leaf nodes at 0,0 in the replays.
            return
        }

        // If Hidden node is detected, add placeholder wireframe and return
        if (semanticsUtils.isNodeHidden(semanticsNode)) {
            composeHiddenMapper.map(
                semanticsNode,
                parentUiContext,
                asyncJobStatusCallback
            )?.let {
                wireframes.addAll(it.wireframes)
            }
            return
        }

        val context = backgrounds.appendAncestors(semanticsNode, parentLayout, parentUiContext, wireframes)
        val interopView = semanticsUtils.getInteropView(semanticsNode)

        if (interopView != null) {
            // Native mappers already resolve screen coordinates.
            val callback = interopCallbacks.resolve(mappingContext)
            if (callback == null) {
                logInteropCallbackMissing()
            } else {
                wireframes.addAll(callback.map(interopView, mappingContext).orEmpty())
            }
            return
        }

        val role = semanticsNode.config.replayRole()
        // A switch without an onCheckedChange handler has no Role. Its shape and
        // thumb are still emitted as semantics on current Material 3.
        val passiveSwitch = role == null && children.size == 1 &&
            context.textAndInputPrivacy != TextAndInputPrivacy.MASK_SENSITIVE_INPUTS &&
            children.first().layoutInfo.getModifierInfo().any {
                it.modifier.javaClass.name == Material3Draw.PACKAGE + "ThumbElement"
            }
        val isSwitch = role == Role.Switch || passiveSwitch
        // MultiChoiceSegmentedButton exposes ToggleableState without Role.Checkbox.
        val toggle = role == null && semanticsNode.config.contains(SemanticsProperties.ToggleableState)
        val toggleModifiers = if (toggle) semanticsNode.layoutInfo.getModifierInfo() else null
        val segment = toggleModifiers?.let { controls.segment(semanticsNode, it) }
        val choiceRole = isSwitch || role == Role.RadioButton || role == Role.Checkbox
        val isChoice = choiceRole || segment != null
        val slider = semanticsNode.config.isAdjustable()
        val privacy = if (isChoice || slider) semanticsUtils.getTextAndInputPrivacyOverride(semanticsNode) else null
        val effectiveContext = if (privacy == null) context else context.copy(textAndInputPrivacy = privacy)
        val masked = effectiveContext.textAndInputPrivacy != TextAndInputPrivacy.MASK_SENSITIVE_INPUTS
        // Material 3 uses checkbox/radio semantics for chips, segmented buttons and picker
        // surfaces. A Switch also has a real background and a separate thumb child.
        val surfaceModifiers = if ((choiceRole || segment?.passiveRow != null) && !masked && children.isNotEmpty()) {
            toggleModifiers ?: semanticsNode.layoutInfo.getModifierInfo()
        } else null
        val surface = surfaceModifiers != null && (segment != null || Material3Draw.isSurface(surfaceModifiers))
        // Selection is also visible in the fill and the horizontal position of the label.
        if (masked && isChoice && !isSwitch) {
            if (segment != null || controls.segment(semanticsNode, semanticsNode.layoutInfo.getModifierInfo()) != null) return
        }
        val effectiveRole = when {
            surface -> Role.Button
            passiveSwitch -> Role.Switch
            else -> role
        }
        val mapper = getSemanticsNodeMapper(semanticsNode, effectiveRole)
        updateTouchOverrideAreas(
            touchPrivacyManager = touchPrivacyManager,
            semanticsNode = semanticsNode,
            screenOffsetPx = parentUiContext.screenOffsetPx
        )
        // Material exposes the hour and minute as ordinary Text under selectable surfaces.
        // Mask the analog picker as a unit so neither those labels nor the AM/PM fill leak.
        if (mapper === containerSemanticsNodeMapper && children.size >= 3 &&
            (semanticsUtils.getTextAndInputPrivacyOverride(semanticsNode) ?: context.textAndInputPrivacy) !=
            TextAndInputPrivacy.MASK_SENSITIVE_INPUTS && pickers.isAnalogClock(children)) {
            composeHiddenMapper.map(semanticsNode, context, asyncJobStatusCallback)?.let { wireframes.addAll(it.wireframes) }
            return
        }
        // Both the track segments and the positions of the separate thumb nodes reveal
        // the value. A read-only progress indicator does not expose SetProgress.
        if (masked && slider && isSliderNode(semanticsNode)) return
        withinComposeBenchmarkSpan(
            mapper::class.java.simpleName,
            isContainer = mapper is ContainerSemanticsNodeMapper
        ) {
            // Reuse only this traversal's reads. Custom mappers keep the ordinary entry point.
            val semanticsWireframe = when (mapper) {
                is ButtonSemanticsNodeMapper -> mapper.mapButton(
                    semanticsNode, effectiveContext, asyncJobStatusCallback, children,
                    surfaceModifiers, toggle, segment?.passiveRow
                )
                is TextFieldSemanticsNodeMapper -> mapper.mapField(
                    semanticsNode, effectiveContext, asyncJobStatusCallback, children
                )
                is SliderSemanticsNodeMapper -> mapper.mapSlider(
                    semanticsNode, effectiveContext, asyncJobStatusCallback, children
                )
                else -> mapper.map(semanticsNode, effectiveContext, asyncJobStatusCallback)
            }
            val firstFrame = wireframes.size
            var currentUiContext = effectiveContext
            semanticsWireframe?.let {
                wireframes.addAll(it.wireframes)
                currentUiContext = it.uiContext ?: currentUiContext
            }
            // The thumb position (including thumbContent) reveals a masked switch's state.
            if (isSwitch && masked) return@withinComposeBenchmarkSpan
            // Eager scroll containers keep all descendants in their snapshots. Only indexed
            // lazy layouts retain prefetched items whose measured geometry is not visible.
            val lazyViewport = mapper === containerSemanticsNodeMapper &&
                semanticsNode.config.contains(SemanticsActions.ScrollToIndex) && semanticsNode.config.hasScrollSemantics()
            val firstChildFrame = wireframes.size
            if (mapper === containerSemanticsNodeMapper) {
                passiveControls.append(semanticsNode, currentUiContext, asyncJobStatusCallback, wireframes)
            }
            val cleared = children.isNotEmpty() && semanticsNode.config.isClearingSemantics
            children.forEach {
                if (cleared && controls.transparent(it)) return@forEach
                createComposerWireframes(
                    semanticsNode = it,
                    touchPrivacyManager = touchPrivacyManager,
                    wireframes = wireframes,
                    backgrounds = backgrounds,
                    // The field mapper already draws the decoration behind the text and label.
                    parentLayout = if (mapper === textFieldSemanticsNodeMapper) null else semanticsNode.layoutInfo,
                    inLazyViewport = inLazyViewport || lazyViewport,
                    parentUiContext = currentUiContext,
                    asyncJobStatusCallback = asyncJobStatusCallback,
                    mappingContext = mappingContext
                )
            }
            semanticsWireframe?.viewport?.let { clipFrames(wireframes, firstFrame, it) }
            if (lazyViewport && wireframes.size > firstChildFrame) {
                val rect = semanticsNode.boundsInRoot
                val bounds = screenBounds(context.screenOffsetPx, rect.topLeft, rect.size, context.density)
                clipFrames(wireframes, firstChildFrame, bounds)
            }
        }
    }

    private fun getSemanticsNodeMapper(
        semanticsNode: SemanticsNode,
        role: Role?
    ): SemanticsNodeMapper {
        return semanticsNodeMapper[role] ?: when {
            isTextFieldNode(semanticsNode) -> textFieldSemanticsNodeMapper
            isTextNode(semanticsNode) -> textSemanticsNodeMapper
            isSliderNode(semanticsNode) -> sliderSemanticsNodeMapper
            else -> containerSemanticsNodeMapper
        }
    }

    private fun isTextNode(semanticsNode: SemanticsNode): Boolean {
        // Some text semantics nodes don't have an explicit `Role` but the text exists in the config
        return semanticsNode.config.getOrNull(SemanticsProperties.Text)?.isNotEmpty() == true
    }

    private fun isTextFieldNode(semanticsNode: SemanticsNode): Boolean {
        // Disabled fields on newer Compose versions retain EditableText but omit SetText.
        return semanticsNode.config.contains(SemanticsActions.SetText) ||
            semanticsNode.config.contains(SemanticsProperties.EditableText)
    }

    private fun isSliderNode(semanticsNode: SemanticsNode): Boolean {
        return semanticsUtils.getProgressBarRangeInfo(semanticsNode) != null
    }

    private fun logInteropCallbackMissing() {
        if (!hasLoggedInteropMissing) {
            Log.w(LOG_TAG, "Compose AndroidView interop callback is unavailable; skip interop mapping")
            hasLoggedInteropMissing = true
        }
    }

    @UiThread
    private fun updateTouchOverrideAreas(
        semanticsNode: SemanticsNode,
        touchPrivacyManager: TouchPrivacyManager,
        screenOffsetPx: IntOffset
    ) {
        semanticsUtils.getTouchPrivacyOverride(semanticsNode)?.let { touchPrivacy ->
            val rectF = semanticsNode.boundsInRoot.toAndroidRectF()
            val viewArea = Rect(
                rectF.left.toInt(),
                rectF.top.toInt(),
                rectF.right.toInt(),
                rectF.bottom.toInt()
            )
            viewArea.offset(screenOffsetPx.x, screenOffsetPx.y)
            touchPrivacyManager.addTouchOverrideArea(viewArea, touchPrivacy)
        }
    }

    companion object {
        private const val ROOT_NODE_SPAN_NAME = "RootNode"
        private const val LOG_TAG = "FTSRComposeInterop"
    }
}
