/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */
package com.ft.sdk.sessionreplay.compose.internal.mappers.semantics
import com.ft.sdk.sessionreplay.model.*

import androidx.compose.ui.layout.ModifierInfo
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.ft.sdk.sessionreplay.TextAndInputPrivacy
import com.ft.sdk.sessionreplay.compose.internal.data.SemanticsWireframe
import com.ft.sdk.sessionreplay.compose.internal.data.UiContext
import com.ft.sdk.sessionreplay.compose.internal.reflection.MaterialControlReader
import com.ft.sdk.sessionreplay.compose.internal.utils.SemanticsUtils
import com.ft.sdk.sessionreplay.compose.internal.utils.resolveAnnotatedString
import com.ft.sdk.sessionreplay.compose.internal.utils.transformCapturedText
import com.ft.sdk.sessionreplay.utils.AsyncJobStatusCallback
import com.ft.sdk.sessionreplay.utils.ColorStringFormatter
import com.ft.sdk.sessionreplay.utils.GlobalBounds

internal class TextFieldSemanticsNodeMapper(
    colorStringFormatter: ColorStringFormatter,
    private val semanticsUtils: SemanticsUtils = SemanticsUtils()
) : AbstractSemanticsNodeMapper(colorStringFormatter, semanticsUtils) {
    private val controls = MaterialControlReader(semanticsUtils)
    private val images by lazy { ImageSemanticsNodeMapper(colorStringFormatter, semanticsUtils) }

    override fun map(
        semanticsNode: SemanticsNode,
        parentContext: UiContext,
        asyncJobStatusCallback: AsyncJobStatusCallback
    ): SemanticsWireframe = mapField(semanticsNode, parentContext, asyncJobStatusCallback, null)

    fun mapField(
        semanticsNode: SemanticsNode,
        parentContext: UiContext,
        asyncJobStatusCallback: AsyncJobStatusCallback,
        knownChildren: List<SemanticsNode>?
    ): SemanticsWireframe {
        val privacy = semanticsUtils.getTextAndInputPrivacyOverride(semanticsNode)
            ?: parentContext.textAndInputPrivacy
        val modifiers = semanticsNode.layoutInfo.getModifierInfo()
        val bounds = resolveBounds(semanticsNode, parentContext)
        val decoration = controls.textField(semanticsNode, modifiers)
        val surface = semanticsUtils.resolveModifierBounds(
            decoration?.background, parentContext.density, parentContext.screenOffsetPx
        ) ?: bounds
        val background = decoration?.background?.takeIf { semanticsUtils.isBackground(it) }?.modifier
            ?: semanticsUtils.firstBackground(modifiers)
        val color = (decoration?.color ?: semanticsUtils.resolveBackgroundColor(background))?.let { convertColor(it) }
        val radius = (decoration?.shape ?: semanticsUtils.resolveBackgroundShape(background))?.let {
            semanticsUtils.resolveCornerRadius(it, surface, parentContext.composeDensity)
        }
        val outline = resolveBorder(decoration?.outline)
        val shapeWireframe = ShapeWireframe(
            resolveId(semanticsNode, 0), surface.x, surface.y, surface.width, surface.height,
            null,
            if (color != null || (radius != null && outline != null)) ShapeStyle(color, null, radius) else null,
            outline
        )
        val line = resolveBorder(decoration?.line)?.let {
            ShapeWireframe(
                resolveId(semanticsNode, 2), surface.x, surface.y + surface.height - it.width,
                surface.width, it.width, null, ShapeStyle(it.color, null, null), null
            )
        }
        val inputBounds = semanticsUtils.resolveModifierBounds(
            decoration?.input, parentContext.density, parentContext.screenOffsetPx
        )
        val editTextWireframe = resolveEditTextWireframe(
            parentContext, semanticsNode, privacy, 1, inputBounds ?: bounds, modifiers, inputBounds != null
        )
        // A CSS border has no cutout. Cover just the stroke behind the floating label
        // when its parent has a solid background. Never inspect the input value for this.
        val parent = parentContext.parentContentColor
        val cutout = if (outline != null && parent != null && parent.endsWith("ff", ignoreCase = true)) {
            val children = knownChildren ?: semanticsNode.children
            val wrapper = children.singleOrNull()?.takeUnless { semanticsUtils.isNodeHidden(it) }
            val labels = wrapper?.children?.takeIf { it.isNotEmpty() } ?: children
            labels.firstNotNullOfOrNull { child ->
                if (semanticsUtils.isNodeHidden(child)) return@firstNotNullOfOrNull null
                val label = resolveBounds(child, parentContext)
                if (label.y >= surface.y || label.y + label.height <= surface.y) return@firstNotNullOfOrNull null
                ShapeWireframe(
                    resolveId(semanticsNode, 3), label.x - 4, surface.y, label.width + 8, outline.width,
                    null, ShapeStyle(parent, null, null), null
                )
            }
        } else null
        val arrow = decoration?.trailing?.let {
            images.decoration(semanticsNode, it, parentContext, asyncJobStatusCallback)
        }
        return SemanticsWireframe(
            wireframes = listOfNotNull(shapeWireframe, editTextWireframe, line, cutout, arrow),
            uiContext = parentContext.copy(textAndInputPrivacy = privacy)
        )
    }

    private fun resolveEditTextWireframe(
        parentContext: UiContext,
        semanticsNode: SemanticsNode,
        textAndInputPrivacy: TextAndInputPrivacy,
        index: Int,
        globalBounds: GlobalBounds,
        modifiers: List<ModifierInfo>,
        measuredInput: Boolean
    ): Wireframe? {
        val editText = resolveEditText(semanticsNode.config)?.let {
            transformCapturedText(it, textAndInputPrivacy, true)
        }
        val textLayoutInfo = semanticsUtils.resolveTextLayoutInfo(semanticsNode, modifiers)
        val textStyle = textLayoutInfo?.let {
            resolveTextLayoutInfoToTextStyle(parentContext, it)
        } ?: defaultTextStyle
        return editText?.let {
            TextWireframe(
                resolveId(semanticsNode, index),
                globalBounds.x,
                globalBounds.y,
                globalBounds.width,
                globalBounds.height,
                null,
                null,
                null,
                it,
                textStyle,
                if (measuredInput && textLayoutInfo != null) resolveTextAlign(textLayoutInfo) else TextPosition(
                    Padding(
                        null,
                        null,
                        (EDIT_TEXT_START_PADDING * parentContext.composeDensity.density).toLong(),
                        null
                    ),
                    Alignment(Horizontal.LEFT, Vertical.CENTER)
                )
            )
        }
    }

    private fun resolveEditText(semanticsConfiguration: SemanticsConfiguration): String? {
        return semanticsConfiguration.getOrNull(SemanticsProperties.EditableText)?.let {
            resolveAnnotatedString(it)
        }
    }

    companion object {
        private const val EDIT_TEXT_START_PADDING = 4L
    }
}
