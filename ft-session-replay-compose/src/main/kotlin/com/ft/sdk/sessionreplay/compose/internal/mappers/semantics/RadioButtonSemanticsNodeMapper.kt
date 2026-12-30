/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */
package com.ft.sdk.sessionreplay.compose.internal.mappers.semantics
import com.ft.sdk.sessionreplay.model.*

import androidx.annotation.VisibleForTesting
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.ft.sdk.sessionreplay.TextAndInputPrivacy
import com.ft.sdk.sessionreplay.compose.internal.data.SemanticsWireframe
import com.ft.sdk.sessionreplay.compose.internal.data.UiContext
import com.ft.sdk.sessionreplay.compose.internal.reflection.Material3Theme
import com.ft.sdk.sessionreplay.compose.internal.utils.ColorUtils
import com.ft.sdk.sessionreplay.compose.internal.utils.SemanticsUtils
import com.ft.sdk.sessionreplay.compose.internal.utils.SemanticsUtils.Companion.DEFAULT_COLOR_BLACK
import com.ft.sdk.sessionreplay.compose.internal.utils.SemanticsUtils.Companion.DEFAULT_COLOR_WHITE
import com.ft.sdk.sessionreplay.utils.AsyncJobStatusCallback
import com.ft.sdk.sessionreplay.utils.ColorStringFormatter
import com.ft.sdk.sessionreplay.utils.GlobalBounds

internal class RadioButtonSemanticsNodeMapper(
    colorStringFormatter: ColorStringFormatter,
    val semanticsUtils: SemanticsUtils = SemanticsUtils(),
    private val colorUtils: ColorUtils = ColorUtils()
) : AbstractSemanticsNodeMapper(
    colorStringFormatter,
    semanticsUtils
) {
    override fun map(
        semanticsNode: SemanticsNode,
        parentContext: UiContext,
        asyncJobStatusCallback: AsyncJobStatusCallback
    ): SemanticsWireframe {
        val fallbackColor = parentContext.parentContentColor?.takeIf { colorUtils.isDarkColor(it) }?.let {
            DEFAULT_COLOR_WHITE
        } ?: DEFAULT_COLOR_BLACK

        val selected = !isMasked(parentContext) && semanticsNode.config.getOrNull(SemanticsProperties.Selected) == true
        val radioButtonColor = if (isMasked(parentContext)) {
            DEFAULT_COLOR_GRAY
        } else {
            val color = semanticsUtils.resolveRadioButtonColor(semanticsNode)
                ?: if (selected && !semanticsNode.config.contains(SemanticsProperties.Disabled)) {
                    Material3Theme.colors(semanticsNode.layoutInfo)?.primary?.value?.toLong()
                } else null
            color?.let { convertColor(it) } ?: fallbackColor
        }

        val bounds = resolveBounds(semanticsNode, parentContext)
        val globalBounds = if (bounds.width == 24L && bounds.height == 24L) {
            // Material includes 2 dp of padding around the 20 dp ring.
            GlobalBounds(bounds.x + 2, bounds.y + 2, 20, 20)
        } else {
            bounds
        }
        return SemanticsWireframe(
            createRadioWireframes(semanticsNode.id, globalBounds, radioButtonColor, if (selected) DOT_PADDING_DP else null),
            null
        )
    }

    internal fun createRadioWireframes(
        nodeId: Int,
        bounds: GlobalBounds,
        color: String,
        dotPadding: Long?
    ): List<Wireframe> {
        val ring = resolveBoxWireframe(nodeId, bounds, 0, color)
        if (dotPadding == null) return listOf(ring)
        return listOf(ring, resolveDotWireframe(nodeId, bounds, 1, color, dotPadding))
    }

    private fun resolveBoxWireframe(
        nodeId: Int,
        globalBounds: GlobalBounds,
        wireframeIndex: Int,
        color: String
    ): Wireframe {

        return ShapeWireframe(
            wireframeId(nodeId, wireframeIndex),
            globalBounds.x,
            globalBounds.y,
            globalBounds.width,
            globalBounds.height,
            null,
            ShapeStyle(null, null, globalBounds.width / 2),
            ShapeBorder(color, BOX_BORDER_WIDTH)
        )
    }

    private fun resolveDotWireframe(
        nodeId: Int,
        globalBounds: GlobalBounds,
        wireframeIndex: Int,
        color: String,
        padding: Long
    ): Wireframe =
        ShapeWireframe(
            wireframeId(nodeId, wireframeIndex),
            globalBounds.x + padding,
            globalBounds.y + padding,
            globalBounds.width - padding * 2,
            globalBounds.height - padding * 2,
            null,
            ShapeStyle(color, null, (globalBounds.width - padding * 2) / 2),
            null
        )

    private fun isMasked(uiContext: UiContext): Boolean {
        return uiContext.textAndInputPrivacy != TextAndInputPrivacy.MASK_SENSITIVE_INPUTS
    }

    internal companion object {
        private const val DOT_PADDING_DP = 5L

        @VisibleForTesting internal const val DEFAULT_COLOR_GRAY = "#8E8F94"
        private const val BOX_BORDER_WIDTH = 2L
    }
}
