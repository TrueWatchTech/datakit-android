/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */
package com.ft.sdk.sessionreplay.compose.internal.mappers.semantics
import com.ft.sdk.sessionreplay.model.*

import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.text.font.GenericFontFamily
import androidx.compose.ui.text.style.TextAlign
import com.ft.sdk.sessionreplay.compose.internal.data.UiContext
import com.ft.sdk.sessionreplay.compose.internal.utils.BackgroundInfo
import com.ft.sdk.sessionreplay.compose.internal.utils.SemanticsUtils
import com.ft.sdk.sessionreplay.utils.ColorStringFormatter
import com.ft.sdk.sessionreplay.utils.GlobalBounds
import kotlin.math.roundToLong

internal abstract class AbstractSemanticsNodeMapper(
    private val colorStringFormatter: ColorStringFormatter,
    private val semanticsUtils: SemanticsUtils = SemanticsUtils()
) : SemanticsNodeMapper {

    protected val defaultTextStyle = TextStyle(
        DEFAULT_FONT_FAMILY,
        DEFAULT_FONT_SIZE,
        DEFAULT_TEXT_COLOR
    )
    protected fun resolveId(semanticsNode: SemanticsNode, currentIndex: Int = 0): Long {
        // Use semantics node intrinsic id as the higher endian of Long type and the index of
        // the wireframe inside the node as the lower endian to generate a unique id.
        return wireframeId(semanticsNode.id, currentIndex)
    }

    protected fun resolveBounds(semanticsNode: SemanticsNode, parentContext: UiContext): GlobalBounds {
        return semanticsUtils.resolveInnerBounds(semanticsNode, parentContext.screenOffsetPx)
    }

    protected fun resolveModifierWireframes(
        semanticsNode: SemanticsNode,
        parentContext: UiContext
    ): MutableList<Wireframe> {
        val backgrounds = semanticsUtils.resolveBackgroundInfo(semanticsNode, parentContext.screenOffsetPx)
        return resolveModifierWireframes(semanticsNode, backgrounds)
    }

    protected fun resolveModifierWireframes(
        semanticsNode: SemanticsNode,
        backgrounds: List<BackgroundInfo>,
        border: ShapeBorder? = null
    ): MutableList<Wireframe> =
        backgrounds.mapIndexedTo(ArrayList(backgrounds.size)) { index, background ->
            val outline = if (index == backgrounds.lastIndex) border else null
            convertBackgroundInfoToWireframes(semanticsNode, background, index, outline)
        }

    private fun convertBackgroundInfoToWireframes(
        semanticsNode: SemanticsNode,
        backgroundInfo: BackgroundInfo,
        index: Int,
        border: ShapeBorder?
    ): Wireframe {
        val shapeStyle = ShapeStyle(
            backgroundInfo.color?.let { convertColor(it) },
            null,
            backgroundInfo.cornerRadius
        )
        return ShapeWireframe(
            resolveId(semanticsNode, index),
            backgroundInfo.globalBounds.x,
            backgroundInfo.globalBounds.y,
            backgroundInfo.globalBounds.width,
            backgroundInfo.globalBounds.height,
            null,
            shapeStyle,
            border
        )
    }

    protected fun resolveTextLayoutInfoToTextStyle(
        parentContext: UiContext,
        textLayoutInfo: TextLayoutInfo
    ): TextStyle {
        return TextStyle(
            when (val value = textLayoutInfo.fontFamily) {
                is GenericFontFamily -> value.name
                else -> DEFAULT_FONT_FAMILY
            },
            textLayoutInfo.fontSize,
            convertColor(textLayoutInfo.color.toLong()) ?: parentContext.parentContentColor
                ?: DEFAULT_TEXT_COLOR
        )
    }

    protected fun resolveTextAlign(textLayoutInfo: TextLayoutInfo): TextPosition {
        val align = when (textLayoutInfo.textAlign) {
            TextAlign.Start,
            TextAlign.Left -> Horizontal.LEFT

            TextAlign.End,
            TextAlign.Right -> Horizontal.RIGHT

            TextAlign.Justify,
            TextAlign.Center -> Horizontal.CENTER

            else -> Horizontal.LEFT
        }
        return TextPosition(
            null,
            Alignment(align, null)
        )
    }

    protected fun resolveBorder(stroke: BorderStroke?): ShapeBorder? {
        val brush = stroke?.brush as? SolidColor ?: return null
        if (!stroke.width.value.isFinite() || stroke.width.value < 0f) return null
        val color = convertColor(brush.value.value.toLong()) ?: return null
        return ShapeBorder(color, stroke.width.value.roundToLong().coerceAtLeast(1L))
    }

    protected fun convertColor(color: Long): String? = colorStringFormatter.formatComposeColor(color)

    companion object {
        private const val DEFAULT_FONT_SIZE = 12L
        private const val DEFAULT_FONT_FAMILY = "Roboto, sans-serif"
        protected const val DEFAULT_TEXT_COLOR = "#000000FF"
    }
}

internal fun wireframeId(semanticsId: Int, index: Int) = (semanticsId.toLong() shl 32) + index

internal fun ColorStringFormatter.formatComposeColor(color: Long): String? {
    // Only sRGB stores ARGB in the high word. Preserve the color space and alpha
    // of wide-gamut colors until Compose converts them to sRGB for the player.
    val value = Color(color.toULong())
    if (value == Color.Unspecified) return null
    return formatColorAsHexString(value.toArgb())
}

// The protocol supports one corner radius. Two complementary clips keep the
// original bounds, border and alpha without painting any pixel twice.
internal fun splitRoundedSides(
    frame: ShapeWireframe,
    secondId: Long,
    leftRadius: Float,
    rightRadius: Float
): Pair<ShapeWireframe, ShapeWireframe>? {
    val style = frame.shapeStyle ?: return null
    if (frame.clip != null || frame.width < 2 || leftRadius == rightRadius) return null
    val middle = frame.width / 2
    fun half(id: Long, radius: Float, left: Long, right: Long) = ShapeWireframe(
        id, frame.x, frame.y, frame.width, frame.height, WireframeClip(0L, 0L, left, right),
        ShapeStyle(style.backgroundColor, style.opacity, radius), frame.border
    )
    return half(frame.id, leftRadius, 0L, frame.width - middle) to
        half(secondId, rightRadius, middle, 0L)
}
