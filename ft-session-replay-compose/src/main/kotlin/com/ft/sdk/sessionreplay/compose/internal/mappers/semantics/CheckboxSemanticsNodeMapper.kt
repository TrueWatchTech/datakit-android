/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */
package com.ft.sdk.sessionreplay.compose.internal.mappers.semantics
import com.ft.sdk.sessionreplay.model.*

import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import com.ft.sdk.sessionreplay.utils.InternalLogger
import com.ft.sdk.sessionreplay.ImagePrivacy
import com.ft.sdk.sessionreplay.TextAndInputPrivacy
import com.ft.sdk.sessionreplay.compose.internal.data.SemanticsWireframe
import com.ft.sdk.sessionreplay.compose.internal.data.UiContext
import com.ft.sdk.sessionreplay.compose.internal.reflection.Material3Theme
import com.ft.sdk.sessionreplay.compose.internal.utils.ColorUtils
import com.ft.sdk.sessionreplay.compose.internal.utils.PathUtils
import com.ft.sdk.sessionreplay.compose.internal.utils.SemanticsUtils
import com.ft.sdk.sessionreplay.compose.internal.utils.SemanticsUtils.Companion.DEFAULT_COLOR_BLACK
import com.ft.sdk.sessionreplay.compose.internal.utils.SemanticsUtils.Companion.DEFAULT_COLOR_WHITE
import com.ft.sdk.sessionreplay.utils.AsyncJobStatusCallback
import com.ft.sdk.sessionreplay.utils.ColorStringFormatter
import com.ft.sdk.sessionreplay.utils.GlobalBounds
import com.ft.sdk.sessionreplay.utils.NoOpInternalLogger

internal class CheckboxSemanticsNodeMapper(
    colorStringFormatter: ColorStringFormatter,
    private val semanticsUtils: SemanticsUtils = SemanticsUtils(),
    private val colorUtils: ColorUtils = ColorUtils(),
    private val logger: InternalLogger = NoOpInternalLogger(),
    private val pathUtils: PathUtils = PathUtils(logger)
) : AbstractSemanticsNodeMapper(colorStringFormatter, semanticsUtils) {

    override fun map(
        semanticsNode: SemanticsNode,
        parentContext: UiContext,
        asyncJobStatusCallback: AsyncJobStatusCallback
    ): SemanticsWireframe {
        val bounds = resolveBounds(semanticsNode, parentContext)
        val globalBounds = GlobalBounds(
            bounds.x + (bounds.width - CHECKBOX_SIZE_DP) / 2,
            bounds.y + (bounds.height - CHECKBOX_SIZE_DP) / 2,
            CHECKBOX_SIZE_DP.toLong(), CHECKBOX_SIZE_DP.toLong()
        )

        val checkableWireframes = if (isCheckboxMasked(parentContext)) {
            listOf(
                resolveMaskedCheckable(
                    semanticsNode = semanticsNode,
                    globalBounds = globalBounds
                )
            )
        } else {
            val state = semanticsNode.config.getOrNull(SemanticsProperties.ToggleableState)
            createCheckboxWireframes(
                parentContext = parentContext,
                asyncJobStatusCallback = asyncJobStatusCallback,
                nodeId = semanticsNode.id,
                onDraw = semanticsUtils.resolveOnDrawInstance(semanticsNode),
                showMark = state == ToggleableState.On || state == ToggleableState.Indeterminate,
                globalBounds = globalBounds,
                node = semanticsNode
            )
        }

        return SemanticsWireframe(
            uiContext = null,
            wireframes = checkableWireframes
        )
    }

    private fun isCheckboxMasked(parentContext: UiContext): Boolean =
        parentContext.textAndInputPrivacy != TextAndInputPrivacy.MASK_SENSITIVE_INPUTS

    private fun resolveMaskedCheckable(
        semanticsNode: SemanticsNode,
        globalBounds: GlobalBounds
    ): Wireframe {
        // TODO RUM-5118: Decide how to display masked checkbox, Currently use old unchecked shape wireframe,
        return createUncheckedState(
            nodeId = semanticsNode.id,
            globalBounds = globalBounds,
            backgroundColor = DEFAULT_COLOR_WHITE,
            borderColor = DEFAULT_COLOR_BLACK,
            currentIndex = 0
        )
    }

    @Suppress("LongMethod")
    internal fun createCheckboxWireframes(
        parentContext: UiContext,
        asyncJobStatusCallback: AsyncJobStatusCallback,
        nodeId: Int,
        onDraw: Any?,
        showMark: Boolean,
        globalBounds: GlobalBounds,
        currentIndex: Int = 0,
        node: SemanticsNode? = null
    ): List<Wireframe> {
        val rawFillColor = semanticsUtils.resolveCheckboxFillColor(onDraw)
        val rawCheckmarkColor = semanticsUtils.resolveCheckmarkColor(onDraw)
        val theme = if (rawFillColor == null && node != null &&
            !node.config.contains(SemanticsProperties.Disabled)
        ) Material3Theme.colors(node.layoutInfo) else null
        val primary = theme?.primary?.let { convertColor(it.value.toLong()) }
        val fillColorRgba = rawFillColor?.let { convertColor(it) }
            ?: if (showMark) primary ?: DEFAULT_COLOR_WHITE else "#00000000"
        val fallbackColor = parentContext.parentContentColor?.takeIf { colorUtils.isDarkColor(it) }?.let {
            DEFAULT_COLOR_WHITE
        } ?: DEFAULT_COLOR_BLACK
        val borderColor = semanticsUtils.resolveBorderColor(onDraw)?.let { convertColor(it) }
            ?: if (showMark && primary != null) primary else fallbackColor
        val checkmarkColorRgba = rawCheckmarkColor?.let { convertColor(it) }
            ?: theme?.onPrimary?.let { convertColor(it.value.toLong()) }
            ?: if (colorUtils.isDarkColor(fillColorRgba)) DEFAULT_COLOR_WHITE else DEFAULT_COLOR_BLACK
        val checkmarkColor = if (showMark) {
            colorUtils.parseColorSafe(checkmarkColorRgba)
        } else {
            android.graphics.Color.TRANSPARENT
        }

        val wireframes = mutableListOf<Wireframe>()

        if (checkmarkColor != null) {
            val composePath = semanticsUtils.resolveCheckPath(onDraw)

            val androidPath = composePath?.let { pathUtils.asAndroidPathSafe(it) }
                ?: if (parentContext.imagePrivacy != ImagePrivacy.MASK_ALL) {
                    node?.config?.getOrNull(SemanticsProperties.ToggleableState)?.let { fallbackMark(it) }
                } else null

            if (androidPath != null) {
                parentContext.imageWireframeHelper.createImageWireframeByPath(
                    wireframeId(nodeId, currentIndex),
                    globalBounds,
                    androidPath,
                    checkmarkColor,
                    STROKE_WIDTH_DP.toInt(),
                    CHECKBOX_SIZE_DP,
                    CHECKBOX_SIZE_DP,
                    parentContext.density,
                    false,
                    ImagePrivacy.MASK_NONE,
                    asyncJobStatusCallback,
                    null,
                    ShapeStyle(fillColorRgba, 1f, CHECKBOX_CORNER_RADIUS),
                    // A translucent fill must not be composited twice under an identical border.
                    if (borderColor == fillColorRgba) null else ShapeBorder(borderColor, BOX_BORDER_WIDTH_DP),
                    null
                )?.let { imageWireframe ->
                    wireframes.add(imageWireframe)
                }
            }
        }

        if (wireframes.isNotEmpty()) {
            return wireframes
        }

        if (!showMark) {
            return listOf(createUncheckedState(nodeId, globalBounds, fillColorRgba, borderColor, currentIndex))
        }
        return createManualCheckedWireframes(
            strokeColor = checkmarkColorRgba,
            nodeId = nodeId,
            globalBounds = globalBounds,
            backgroundColor = fillColorRgba,
            borderColor = borderColor
        )
    }

    // Keep the same image wireframe type across toggles, just as with the real
    // Material path. Off uses transparent ink. Masked checkboxes never reach here.
    private fun fallbackMark(state: ToggleableState) = android.graphics.Path().apply {
        moveTo(3f, 10f)
        if (state == ToggleableState.Indeterminate) {
            lineTo(17f, 10f)
        } else {
            lineTo(8f, 15f)
            lineTo(17f, 5f)
        }
    }

    private fun createManualCheckedWireframes(
        strokeColor: String,
        nodeId: Int,
        globalBounds: GlobalBounds,
        backgroundColor: String,
        borderColor: String
    ): List<Wireframe> {
        val wireframes = mutableListOf<Wireframe>()

        val background = createUncheckedState(
            nodeId = nodeId,
            globalBounds = globalBounds,
            backgroundColor = backgroundColor,
            borderColor = borderColor,
            currentIndex = 0
        )

        wireframes.add(background)

        val checkmarkWidth = globalBounds.width * CHECKMARK_SIZE_FACTOR
        val checkmarkHeight = globalBounds.height * CHECKMARK_SIZE_FACTOR
        val xPos = globalBounds.x + ((globalBounds.width / 2) - (checkmarkWidth / 2))
        val yPos = globalBounds.y + ((globalBounds.height / 2) - (checkmarkHeight / 2))
        val foreground = ShapeWireframe(
            wireframeId(nodeId, 1),
            xPos.toLong(),
            yPos.toLong(),
            checkmarkWidth.toLong(),
            checkmarkHeight.toLong(),
            null,
            ShapeStyle(strokeColor, 1f, CHECKBOX_CORNER_RADIUS),
            ShapeBorder(DEFAULT_COLOR_BLACK, BOX_BORDER_WIDTH_DP)
        )

        wireframes.add(foreground)
        return wireframes
    }

    private fun createUncheckedState(
        nodeId: Int,
        globalBounds: GlobalBounds,
        backgroundColor: String,
        borderColor: String,
        currentIndex: Int
    ) = ShapeWireframe(
        wireframeId(nodeId, currentIndex),
        globalBounds.x,
        globalBounds.y,
        CHECKBOX_SIZE_DP.toLong(),
        CHECKBOX_SIZE_DP.toLong(),
        null,
        ShapeStyle(backgroundColor, 1f, CHECKBOX_CORNER_RADIUS),
        ShapeBorder(borderColor, BOX_BORDER_WIDTH_DP)
    )

    internal companion object {
        // when we create the checkmark manually, what % of the checkbox size should it be
        internal const val CHECKMARK_SIZE_FACTOR = 0.5

        // values from Compose Checkbox sourcecode
        internal const val BOX_BORDER_WIDTH_DP = 2L
        internal const val STROKE_WIDTH_DP = 2f
        internal const val CHECKBOX_SIZE_DP = 20
        internal const val CHECKBOX_CORNER_RADIUS = 2f
    }
}
