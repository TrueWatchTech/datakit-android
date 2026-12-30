/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */
package com.ft.sdk.sessionreplay.compose.internal.mappers.semantics
import com.ft.sdk.sessionreplay.model.*

import androidx.compose.ui.layout.ModifierInfo
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.text.style.TextAlign
import com.ft.sdk.sessionreplay.TextAndInputPrivacy
import com.ft.sdk.sessionreplay.compose.internal.data.SemanticsWireframe
import com.ft.sdk.sessionreplay.compose.internal.data.UiContext
import com.ft.sdk.sessionreplay.compose.internal.reflection.MaterialControlReader
import com.ft.sdk.sessionreplay.compose.internal.utils.SemanticsUtils
import com.ft.sdk.sessionreplay.compose.internal.utils.transformCapturedText
import com.ft.sdk.sessionreplay.utils.AsyncJobStatusCallback
import com.ft.sdk.sessionreplay.utils.ColorStringFormatter
import com.ft.sdk.sessionreplay.utils.GlobalBounds

internal open class TextSemanticsNodeMapper(
    colorStringFormatter: ColorStringFormatter,
    private val semanticsUtils: SemanticsUtils = SemanticsUtils()
) : AbstractSemanticsNodeMapper(colorStringFormatter, semanticsUtils) {

    private val controls = MaterialControlReader(semanticsUtils)

    override fun map(
        semanticsNode: SemanticsNode,
        parentContext: UiContext,
        asyncJobStatusCallback: AsyncJobStatusCallback
    ): SemanticsWireframe {
        val modifiers = semanticsNode.layoutInfo.getModifierInfo()
        val bounds = resolveBounds(semanticsNode, parentContext)
        val textAndInputPrivacy = semanticsUtils.getTextAndInputPrivacyOverride(semanticsNode)
            ?: parentContext.textAndInputPrivacy
        val textWireframe = resolveTextWireFrame(parentContext, semanticsNode, textAndInputPrivacy, modifiers, bounds)
        val outerBounds = semanticsUtils.resolveOuterBounds(bounds, modifiers)
        val backgrounds = semanticsUtils.resolveBackgroundInfo(
            semanticsNode, parentContext.screenOffsetPx, modifiers, outerBounds
        )
        val wireframes = resolveModifierWireframes(semanticsNode, backgrounds)
        textWireframe?.let {
            wireframes.add(it)
        }
        return SemanticsWireframe(
            wireframes = wireframes,
            parentContext.copy(textAndInputPrivacy = textAndInputPrivacy)
        )
    }

    protected fun resolveTextWireFrame(
        parentContext: UiContext,
        semanticsNode: SemanticsNode,
        textAndInputPrivacy: TextAndInputPrivacy,
        modifiers: List<ModifierInfo>,
        bounds: GlobalBounds
    ): TextWireframe? {
        val textLayoutInfo = semanticsUtils.resolveTextLayoutInfo(semanticsNode, modifiers)
        val capturedText = textLayoutInfo?.text?.let {
            transformCapturedText(it, textAndInputPrivacy)
        }
        return capturedText?.let { text ->
            val leftAligned = when (textLayoutInfo.textAlign) {
                TextAlign.Center, TextAlign.End, TextAlign.Right, TextAlign.Justify -> false
                else -> true
            }
            val width = if (textLayoutInfo.singleLine && leftAligned) {
                controls.appBarTitleWidth(semanticsNode, parentContext, bounds)
            } else bounds.width
            TextWireframe(
                semanticsNode.id.toLong(),
                bounds.x,
                bounds.y,
                width,
                bounds.height,
                null,
                null,
                null,
                text,
                resolveTextStyle(parentContext, textLayoutInfo),
                resolveTextAlign(textLayoutInfo)
            )
        }
    }

    protected fun resolveTextStyle(
        parentContext: UiContext,
        textLayoutInfo: TextLayoutInfo?
    ): TextStyle {
        return textLayoutInfo?.let {
            resolveTextLayoutInfoToTextStyle(parentContext, it)
        } ?: defaultTextStyle
    }
}
