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
import androidx.compose.ui.unit.LayoutDirection
import com.ft.sdk.sessionreplay.compose.internal.reflection.MaterialControlReader
import com.ft.sdk.sessionreplay.TextAndInputPrivacy
import com.ft.sdk.sessionreplay.compose.internal.data.SemanticsWireframe
import com.ft.sdk.sessionreplay.compose.internal.data.UiContext
import com.ft.sdk.sessionreplay.compose.internal.utils.ColorUtils
import com.ft.sdk.sessionreplay.compose.internal.utils.SemanticsUtils
import com.ft.sdk.sessionreplay.compose.internal.utils.SemanticsUtils.Companion.DEFAULT_COLOR_BLACK
import com.ft.sdk.sessionreplay.compose.internal.utils.SemanticsUtils.Companion.DEFAULT_COLOR_WHITE
import com.ft.sdk.sessionreplay.utils.AsyncJobStatusCallback
import com.ft.sdk.sessionreplay.utils.ColorStringFormatter

internal class SwitchSemanticsNodeMapper(
    colorStringFormatter: ColorStringFormatter,
    semanticsUtils: SemanticsUtils = SemanticsUtils(),
    private val colorUtils: ColorUtils = ColorUtils()
) : AbstractSemanticsNodeMapper(colorStringFormatter, semanticsUtils) {
    private val controls = MaterialControlReader(semanticsUtils)

    override fun map(
        semanticsNode: SemanticsNode,
        parentContext: UiContext,
        asyncJobStatusCallback: AsyncJobStatusCallback
    ): SemanticsWireframe {
        val bounds = resolveBounds(semanticsNode, parentContext)
        val masked = parentContext.textAndInputPrivacy != TextAndInputPrivacy.MASK_SENSITIVE_INPUTS
        val frames = if (masked) mutableListOf<Wireframe>() else resolveModifierWireframes(semanticsNode, parentContext)
        val on = !masked && semanticsNode.config.getOrNull(SemanticsProperties.ToggleableState) == ToggleableState.On
        val colors = if (masked) null else controls.switch(semanticsNode)
        val trackColor = colors?.let { convertColor(it.color) }
        val thumbColor = colors?.let { convertColor(it.thumb) }
        val dark = parentContext.parentContentColor?.let { colorUtils.isDarkColor(it) } == true
        val fallback = if (on != dark) DEFAULT_COLOR_BLACK else DEFAULT_COLOR_WHITE
        val border = if (trackColor == null || thumbColor == null) {
            ShapeBorder(if (dark) DEFAULT_COLOR_WHITE else DEFAULT_COLOR_BLACK, 1L)
        } else {
            null
        }
        val left = bounds.x + (bounds.width - TRACK_WIDTH_DP) / 2
        val centerY = bounds.y + bounds.height / 2
        frames.add(
            ShapeWireframe(
                resolveId(semanticsNode, frames.size),
                left, centerY - TRACK_HEIGHT_DP / 2, TRACK_WIDTH_DP, TRACK_HEIGHT_DP, null,
                ShapeStyle(trackColor ?: fallback, null, TRACK_HEIGHT_DP / 2), border
            )
        )
        if (!masked) {
            val rtl = semanticsNode.layoutInfo.layoutDirection == LayoutDirection.Rtl
            val offset = if (on != rtl) TRACK_WIDTH_DP - THUMB_DIAMETER_DP else 0L
            frames.add(
                ShapeWireframe(
                    resolveId(semanticsNode, frames.size),
                    left + offset, centerY - THUMB_DIAMETER_DP / 2, THUMB_DIAMETER_DP, THUMB_DIAMETER_DP, null,
                    ShapeStyle(thumbColor ?: fallback, null, THUMB_DIAMETER_DP / 2), border
                )
            )
        }
        return SemanticsWireframe(frames, null)
    }

    private companion object {
        const val TRACK_WIDTH_DP = 34L
        const val TRACK_HEIGHT_DP = 14L
        const val THUMB_DIAMETER_DP = 20L
    }
}
