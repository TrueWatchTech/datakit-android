/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.ft.sdk.sessionreplay.compose.internal.mappers.semantics

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.layout.LayoutInfo
import androidx.compose.ui.layout.ModifierInfo
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.ft.sdk.sessionreplay.TextAndInputPrivacy
import com.ft.sdk.sessionreplay.compose.internal.reflection.MaterialControlReader
import com.ft.sdk.sessionreplay.compose.internal.data.SemanticsWireframe
import com.ft.sdk.sessionreplay.compose.internal.data.UiContext
import com.ft.sdk.sessionreplay.compose.internal.utils.SemanticsUtils
import com.ft.sdk.sessionreplay.model.ShapeStyle
import com.ft.sdk.sessionreplay.model.ShapeWireframe
import com.ft.sdk.sessionreplay.utils.AsyncJobStatusCallback
import com.ft.sdk.sessionreplay.utils.ColorStringFormatter
import kotlin.math.roundToLong

internal class ButtonSemanticsNodeMapper(
    colorStringFormatter: ColorStringFormatter,
    private val semanticsUtils: SemanticsUtils = SemanticsUtils()
) : AbstractSemanticsNodeMapper(colorStringFormatter, semanticsUtils) {

    private val controls = MaterialControlReader(semanticsUtils)
    private val images by lazy { ImageSemanticsNodeMapper(colorStringFormatter, semanticsUtils) }
    private val pickers = PickerWireframes(colorStringFormatter, semanticsUtils, controls)

    override fun map(
        semanticsNode: SemanticsNode,
        parentContext: UiContext,
        asyncJobStatusCallback: AsyncJobStatusCallback
    ): SemanticsWireframe = mapButton(semanticsNode, parentContext, asyncJobStatusCallback, null)

    fun mapButton(
        semanticsNode: SemanticsNode,
        parentContext: UiContext,
        asyncJobStatusCallback: AsyncJobStatusCallback,
        knownChildren: List<SemanticsNode>?,
        surfaceModifiers: List<ModifierInfo>? = null,
        segmentChecked: Boolean = false,
        segmentRow: LayoutInfo? = null
    ): SemanticsWireframe {
        val modifiers = surfaceModifiers ?: semanticsNode.layoutInfo.getModifierInfo()
        val day = pickers.isDay(semanticsNode, modifiers)
        if (day) {
            val privacy = semanticsUtils.getTextAndInputPrivacyOverride(semanticsNode) ?: parentContext.textAndInputPrivacy
            // A selected day is itself an input value, even without its label.
            if (privacy != TextAndInputPrivacy.MASK_SENSITIVE_INPUTS) return SemanticsWireframe(emptyList(), parentContext)
        }
        val backgrounds = semanticsUtils.resolveBackgroundInfo(semanticsNode, parentContext.screenOffsetPx, modifiers)
        val frames = resolveModifierWireframes(semanticsNode, backgrounds, resolveBorder(controls.border(modifiers)))
        if (day) pickers.day(semanticsNode, parentContext)?.let { frames.add(it) }
        val role = semanticsNode.config.getOrNull(SemanticsProperties.Role)
        if (role == Role.Button && frames.size == 1) {
            val surface = frames.first() as? ShapeWireframe
            if (surface?.shapeStyle?.hasNonTranslucentColor() == true && surface.shapeStyle.isFullyOpaque) {
                controls.buttonElevation(modifiers, parentContext.density)?.let {
                    frames.addAll(0, buttonShadows(semanticsNode.id, surface, it))
                }
            }
        }
        if (role == Role.RadioButton || role == Role.Checkbox ||
            semanticsNode.config.contains(SemanticsProperties.ToggleableState)
        ) {
            val row = if (segmentChecked) segmentRow else controls.segment(semanticsNode, modifiers)?.passiveRow
            if (row == null) return SemanticsWireframe(frames, parentContext)
            val frame = frames.singleOrNull() as? ShapeWireframe
            val shape = semanticsUtils.resolveBackgroundShape(semanticsUtils.firstBackground(modifiers))
            if (frame != null && shape is RoundedCornerShape) {
                val layout = semanticsNode.layoutInfo
                splitSegment(frame, resolveId(semanticsNode, 1), shape, layout.density, layout.layoutDirection)?.let {
                    frames[0] = it.first
                    frames.add(it.second)
                }
            }
            val selected = semanticsNode.config.getOrNull(SemanticsProperties.Selected) == true ||
                semanticsNode.config.getOrNull(SemanticsProperties.ToggleableState) == ToggleableState.On
            if (selected) controls.segmentIcon(semanticsNode, row, knownChildren)?.let { icon ->
                images.decoration(semanticsNode, icon, parentContext, asyncJobStatusCallback)?.let { frames.add(it) }
            }
        }
        return SemanticsWireframe(frames, parentContext)
    }
}

// Replay has one corner radius per shape. Clip two copies of the *same* outline
// so the join stays square and no border is drawn across the middle of a segment.
internal fun splitSegment(
    frame: ShapeWireframe,
    secondId: Long,
    shape: RoundedCornerShape,
    density: Density,
    direction: LayoutDirection
): Pair<ShapeWireframe, ShapeWireframe>? {
    if (frame.clip != null || frame.width < 2 || frame.height <= 0 ||
        shape.topStart != shape.bottomStart || shape.topEnd != shape.bottomEnd ||
        shape.topStart == shape.topEnd
    ) return null
    val scale = density.density
    val size = Size(frame.width * scale, frame.height * scale)
    val start = shape.topStart.toPx(size, density) / scale
    val end = shape.topEnd.toPx(size, density) / scale
    if (!start.isFinite() || !end.isFinite() || start == end || start < 0 || end < 0) return null
    val rtl = direction == LayoutDirection.Rtl
    return splitRoundedSides(frame, secondId, if (rtl) end else start, if (rtl) start else end)
}

// ShapeWireframe has no blur. Approximate an elevated button with a soft outer
// band and a darker contact edge. Keep the real surface and its id unchanged.
internal fun buttonShadows(id: Int, surface: ShapeWireframe, elevation: Float): List<ShapeWireframe> {
    if (!elevation.isFinite() || elevation <= 0f) return emptyList()
    val radius = surface.shapeStyle?.cornerRadius?.toFloat() ?: 0f
    val spread = (elevation / 3f).roundToLong().coerceIn(0L, 4L)
    val offset = spread.coerceAtLeast(1L)
    fun layer(index: Int, pad: Long, color: String) = ShapeWireframe(
        wireframeId(id, index), surface.x - pad, surface.y + offset - pad,
        surface.width + pad * 2, surface.height + pad * 2, null,
        ShapeStyle(color, null, radius + pad), null
    )
    val contact = layer(1, 0, "#00000014")
    return if (spread == 0L) listOf(contact) else listOf(layer(2, spread, "#00000010"), contact)
}
