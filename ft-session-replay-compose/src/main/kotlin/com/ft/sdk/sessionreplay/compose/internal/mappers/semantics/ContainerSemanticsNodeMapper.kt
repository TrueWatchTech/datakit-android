/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.ft.sdk.sessionreplay.compose.internal.mappers.semantics

import androidx.compose.ui.semantics.SemanticsNode
import com.ft.sdk.sessionreplay.compose.internal.data.SemanticsWireframe
import com.ft.sdk.sessionreplay.compose.internal.data.UiContext
import com.ft.sdk.sessionreplay.compose.internal.reflection.MaterialControlReader
import com.ft.sdk.sessionreplay.compose.internal.reflection.Material3Viewport
import com.ft.sdk.sessionreplay.compose.internal.utils.SemanticsUtils
import com.ft.sdk.sessionreplay.model.ShapeStyle
import com.ft.sdk.sessionreplay.model.ShapeWireframe
import com.ft.sdk.sessionreplay.utils.AsyncJobStatusCallback
import com.ft.sdk.sessionreplay.utils.ColorStringFormatter

internal class ContainerSemanticsNodeMapper(
    colorStringFormatter: ColorStringFormatter,
    private val semanticsUtils: SemanticsUtils = SemanticsUtils()
) : AbstractSemanticsNodeMapper(colorStringFormatter, semanticsUtils) {
    private val controls = MaterialControlReader(semanticsUtils)
    private val pickers = PickerWireframes(colorStringFormatter, semanticsUtils, controls)

    private val viewport = Material3Viewport(semanticsUtils, controls)

    override fun map(
        semanticsNode: SemanticsNode,
        parentContext: UiContext,
        asyncJobStatusCallback: AsyncJobStatusCallback
    ): SemanticsWireframe {
        val modifiers = semanticsNode.layoutInfo.getModifierInfo()
        val original = semanticsUtils.resolveBackgroundInfo(semanticsNode, parentContext.screenOffsetPx, modifiers)
        val mask = if (original.isEmpty()) null else viewport.resolve(semanticsNode.layoutInfo, modifiers, parentContext)
        val backgrounds = if (mask?.radius == null) original else original.map {
            it.copy(globalBounds = mask.bounds, cornerRadius = mask.radius)
        }
        val border = if (backgrounds.isEmpty()) null else resolveBorder(controls.border(modifiers))
        val wireframes = resolveModifierWireframes(semanticsNode, backgrounds, border)
        // ModalBottomSheet draws its own scrim on a Canvas instead of dimming the window.
        if (backgrounds.isEmpty()) {
            controls.solidFill(semanticsNode, modifiers, parentContext)?.let { (area, color) ->
                wireframes.add(
                    ShapeWireframe(
                        resolveId(semanticsNode), area.x, area.y, area.width, area.height, null,
                        ShapeStyle(convertColor(color), null, null), null
                    )
                )
            }
        }
        // Even when invalid bounds suppress the wireframe, children inherit the first color.
        val backgroundColor = if (backgrounds.isEmpty()) {
            semanticsUtils.resolveBackgroundColor(semanticsUtils.firstBackground(modifiers))
        } else {
            backgrounds.first().color
        }?.let { convertColor(it) }
        val textAndInputPrivacy = semanticsUtils.getTextAndInputPrivacyOverride(semanticsNode)
            ?: parentContext.textAndInputPrivacy
        val imagePrivacy = semanticsUtils.getImagePrivacyOverride(semanticsNode)
            ?: parentContext.imagePrivacy
        val context = parentContext.copy(
            parentContentColor = backgroundColor ?: parentContext.parentContentColor,
            imagePrivacy = imagePrivacy,
            textAndInputPrivacy = textAndInputPrivacy
        )
        val draw = modifiers.lastOrNull()
        if (draw?.modifier?.javaClass?.name == "androidx.compose.ui.draw.DrawWithContentElement") {
            pickers.appendDial(semanticsNode, draw, context, asyncJobStatusCallback, wireframes)
        }
        return SemanticsWireframe(
            wireframes = wireframes,
            viewport = mask?.bounds,
            uiContext = context
        )
    }
}
