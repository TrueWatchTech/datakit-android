/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */
package com.ft.sdk.sessionreplay.compose.internal.utils
import com.ft.sdk.sessionreplay.model.*

import android.graphics.Bitmap
import android.view.View
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.VectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.ModifierInfo
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.resolveDefaults
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import com.ft.sdk.sessionreplay.ImagePrivacy
import com.ft.sdk.sessionreplay.RateBasedSampler
import com.ft.sdk.sessionreplay.TextAndInputPrivacy
import com.ft.sdk.sessionreplay.TouchPrivacy
import com.ft.sdk.sessionreplay.compose.ImagePrivacySemanticsPropertyKey
import com.ft.sdk.sessionreplay.compose.SessionReplayHidePropertyKey
import com.ft.sdk.sessionreplay.compose.TextInputSemanticsPropertyKey
import com.ft.sdk.sessionreplay.compose.TouchSemanticsPropertyKey
import com.ft.sdk.sessionreplay.compose.internal.data.BitmapInfo
import com.ft.sdk.sessionreplay.compose.internal.data.isLargeBitmap
import com.ft.sdk.sessionreplay.compose.internal.data.masksBitmap
import com.ft.sdk.sessionreplay.compose.internal.fillsNonScrollableRoot
import com.ft.sdk.sessionreplay.compose.internal.isPositionedAtOrigin
import com.ft.sdk.sessionreplay.compose.internal.replayRole
import com.ft.sdk.sessionreplay.compose.internal.mappers.semantics.TextLayoutInfo
import com.ft.sdk.sessionreplay.compose.internal.reflection.Material3Draw
import com.ft.sdk.sessionreplay.compose.internal.reflection.TextColorReader
import com.ft.sdk.sessionreplay.internal.recorder.resources.DefaultImageWireframeHelper
import com.ft.sdk.sessionreplay.utils.GlobalBounds
import com.ft.sdk.sessionreplay.utils.ImageWireframeHelper

// Combine pixel positions before converting to dp to avoid rounding the two offsets separately.
internal fun screenBounds(origin: IntOffset, position: Offset, size: Size, density: Float) = GlobalBounds(
    ((origin.x + position.x) / density).toLong(),
    ((origin.y + position.y) / density).toLong(),
    (size.width / density).toLong(),
    (size.height / density).toLong()
)

@Suppress("TooManyFunctions")
internal class SemanticsUtils(
    private val reflectionUtils: ReflectionUtils = ReflectionUtils(),
    private val sampler: RateBasedSampler = RateBasedSampler(BITMAP_TELEMETRY_SAMPLE_RATE)
) {

    internal val painterSnapshots by lazy(LazyThreadSafetyMode.NONE) { PainterSnapshots() }

    internal fun findRootSemanticsNode(view: View): SemanticsNode? {
        reflectionUtils.apply {
            getComposition(view)?.takeIf { isWrappedCompositionClass(it) }?.let { composition ->
                getOwner(composition)?.takeIf { isAndroidComposeView(it) }?.let { owner ->
                    val semanticsOwner = reflectionUtils.getSemanticsOwner(owner)
                    return semanticsOwner?.unmergedRootSemanticsNode
                }
            }
        }
        return null
    }

    internal fun resolveOuterBounds(innerBounds: GlobalBounds, modifiers: List<ModifierInfo>): GlobalBounds {
        var currentBounds = innerBounds
        for (info in modifiers) {
            val modifier = info.modifier
            if (!reflectionUtils.isPaddingElement(modifier)) continue
            val top = reflectionUtils.getTopPadding(modifier)
            val start = reflectionUtils.getStartPadding(modifier)
            val end = reflectionUtils.getEndPadding(modifier)
            val bottom = reflectionUtils.getBottomPadding(modifier)
            currentBounds = GlobalBounds(
                currentBounds.x - start.toLong(),
                currentBounds.y - top.toLong(),
                currentBounds.width + (end + start).toLong(),
                currentBounds.height + (bottom + top).toLong()
            )
        }
        return currentBounds
    }

    internal fun resolveBackgroundInfo(
        node: SemanticsNode,
        screenOffsetPx: IntOffset,
        modifiers: List<ModifierInfo> = node.layoutInfo.getModifierInfo(),
        outerBounds: GlobalBounds = resolveOuterBounds(resolveInnerBounds(node, screenOffsetPx), modifiers)
    ): List<BackgroundInfo> {
        if (!isGlobalBoundsValid(outerBounds)) return emptyList()

        val backgrounds = mutableListOf<BackgroundInfo>()
        val density = node.layoutInfo.density
        var bounds = outerBounds
        var radius = 0f
        // A clip applies to the next background in modifier order, at the bounds of the clip.
        for (info in modifiers) {
            val modifier = info.modifier
            when {
                reflectionUtils.isBackgroundElement(modifier) -> {
                    // A scroll container's semantics may already include its padding. Prefer the
                    // background's own measured bounds so it cannot expand into a native header.
                    val measured = resolveModifierBounds(info, density.density, screenOffsetPx)
                    val area = measured ?: bounds
                    val shape = reflectionUtils.getShape(modifier)
                    val corner = if (shape is RoundedCornerShape) resolveCornerRadius(shape, area, density) else 0f
                    backgrounds.add(BackgroundInfo(area, reflectionUtils.getColor(modifier), maxOf(radius, corner)))
                    radius = 0f
                }
                reflectionUtils.isPaddingElement(modifier) -> bounds = shrinkInnerBounds(modifier, bounds)
                reflectionUtils.isGraphicsLayerElement(modifier) ->
                    radius = resolveClipShape(modifier, bounds, density) ?: 0f
            }
        }
        return backgrounds
    }

    internal fun isBackground(info: ModifierInfo): Boolean = reflectionUtils.isBackgroundElement(info.modifier)

    internal fun firstBackground(modifiers: List<ModifierInfo>): Modifier? =
        modifiers.firstOrNull { isBackground(it) }?.modifier

    internal fun resolveBackgroundColor(background: Modifier?): Long? =
        background?.let { reflectionUtils.getColor(it) }

    internal fun resolveBackgroundShape(background: Modifier?): Shape? =
        background?.let { reflectionUtils.getShape(it) }

    internal fun resolveClipCornerRadius(
        modifiers: List<ModifierInfo>,
        outerBounds: GlobalBounds,
        density: Density
    ): Float? {
        if (!isGlobalBoundsValid(outerBounds)) return null
        val clip = modifiers.firstOrNull { reflectionUtils.isGraphicsLayerElement(it.modifier) } ?: return null
        return resolveClipShape(clip.modifier, outerBounds, density)
    }

    internal fun resolveCheckPath(onDraw: Any?): Path? {
        if (onDraw == null) return null
        if (Material3Draw.kind(onDraw) == Material3Draw.Kind.CHECKBOX) return Material3Draw.checkPath(onDraw)
        return reflectionUtils.getCheckCache(onDraw)?.let { reflectionUtils.getCheckPath(it) }
    }

    internal fun resolveCheckboxFillColor(onDraw: Any?): Long? =
        resolveOnDrawProperty(onDraw, OnDrawFieldType.FILL_COLOR)

    internal fun resolveCheckmarkColor(onDraw: Any?): Long? =
        resolveOnDrawProperty(onDraw, OnDrawFieldType.CHECKMARK_COLOR)

    internal fun resolveRadioButtonColor(semanticsNode: SemanticsNode): Long? =
        resolveOnDrawProperty(resolveOnDrawInstance(semanticsNode), OnDrawFieldType.RADIO_BUTTON_COLOR)

    internal fun resolveBorderColor(onDraw: Any?): Long? =
        resolveOnDrawProperty(onDraw, OnDrawFieldType.BORDER_COLOR)

    private fun shrinkInnerBounds(
        modifier: Modifier,
        currentBounds: GlobalBounds
    ): GlobalBounds {
        val top = reflectionUtils.getTopPadding(modifier)
        val start = reflectionUtils.getStartPadding(modifier)
        val end = reflectionUtils.getEndPadding(modifier)
        val bottom = reflectionUtils.getBottomPadding(modifier)
        return GlobalBounds(
            currentBounds.x + start.toLong(),
            currentBounds.y + top.toLong(),
            currentBounds.width - (end + start).toLong(),
            currentBounds.height - (bottom + top).toLong()
        )
    }

    private fun isGlobalBoundsValid(globalBounds: GlobalBounds): Boolean {
        return (globalBounds.width > 0 && globalBounds.height > 0)
    }

    internal fun resolveInnerBounds(semanticsNode: SemanticsNode, screenOffsetPx: IntOffset): GlobalBounds {
        val offset = semanticsNode.positionInRoot
        // Resolve the measured size.
        // Some semantics node doesn't have InnerLayerCoordinator, so use boundsInRoot as a fallback.
        val size = resolveInnerSize(semanticsNode) ?: semanticsNode.boundsInRoot.size
        val density = semanticsNode.layoutInfo.density.density
        return screenBounds(screenOffsetPx, offset, size, density)
    }

    private fun resolveInnerSize(semanticsNode: SemanticsNode): Size? {
        val placeable = reflectionUtils.getPlaceable(semanticsNode)
        val height = placeable?.height
        val width = placeable?.width
        return if (height != null && width != null) {
            Size(width = width.toFloat(), height = height.toFloat())
        } else {
            null
        }
    }

    private fun resolveClipShape(
        modifier: Modifier,
        currentBounds: GlobalBounds,
        density: Density
    ): Float? {
        return reflectionUtils.getClipShape(modifier)?.let { shape ->
            resolveCornerRadius(shape, currentBounds, density)
        }
    }

    internal fun resolveCornerRadius(
        shape: Shape,
        currentBounds: GlobalBounds,
        density: Density
    ): Float {
        val size = Size(
            currentBounds.width.toFloat() * density.density,
            currentBounds.height.toFloat() * density.density
        )
        // We only have a single value for corner radius, so we default to using the
        // top left (i.e.: topStart) corner's value and apply it to all corners
        // it.topStart.toPx(size, density) / density.density
        return if (shape is RoundedCornerShape) {
            shape.topStart.toPx(size, density) / density.density
        } else {
            0f
        }
    }

    internal fun resolveTextLayoutInfo(
        semanticsNode: SemanticsNode,
        modifiers: List<ModifierInfo>
    ): TextLayoutInfo? {
        val textLayoutResults = mutableListOf<TextLayoutResult>()
        semanticsNode.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(
            textLayoutResults
        )
        return textLayoutResults.firstOrNull()?.let { textLayoutResult ->
            val multiParagraphCapturedText = if (textLayoutResult.didOverflowHeight) {
                reflectionUtils.getMultiParagraphCapturedText(textLayoutResult.multiParagraph)
            } else {
                null
            }
            convertTextLayoutInfo(textLayoutResult, multiParagraphCapturedText, TextColorReader.resolve(modifiers))
        }
    }

    internal fun isVectorPainter(info: ModifierInfo): Boolean =
        reflectionUtils.getLocalImagePainter(info.modifier) is VectorPainter

    internal fun getPainterInfo(modifiers: List<ModifierInfo>): ModifierInfo? =
        reflectionUtils.getPainterInfo(modifiers)

    // A parent can clip boundsInRoot while a background or painter still uses its full layout size.
    internal fun resolveModifierBounds(
        info: ModifierInfo?,
        density: Float,
        screenOffsetPx: IntOffset
    ): GlobalBounds? {
        val coordinates = info?.coordinates ?: return null
        if (!coordinates.isAttached || density <= 0f) return null
        return try {
            val size = coordinates.size
            val offset = coordinates.positionInRoot()
            if (size.width <= 0 || size.height <= 0 || !offset.x.isFinite() || !offset.y.isFinite()) return null
            screenBounds(screenOffsetPx, offset, Size(size.width.toFloat(), size.height.toFloat()), density)
        } catch (_: IllegalStateException) {
            // The layout may have detached before reading its position.
            null
        }
    }

    internal fun resolveSemanticsPainter(
        semanticsNode: SemanticsNode,
        modifiers: List<ModifierInfo>,
        imagePrivacy: ImagePrivacy,
        helper: ImageWireframeHelper,
        painterInfo: ModifierInfo? = getPainterInfo(modifiers)
    ): BitmapInfo? {
        val painterModifier = painterInfo?.modifier
        val painter = resolvePainter(semanticsNode, modifiers, painterModifier) ?: return null
        val source = resolveBitmapFromPainter(painter) ?: return null
        if (source.isRecycled) return null
        val isContextualImage = isLargeBitmap(source.width, source.height, semanticsNode.layoutInfo.density.density)
        sendBitmapInfoTelemetry(source, isContextualImage)
        val contentScale = reflectionUtils.getContentScale(painterModifier)
        // Match the helper's privacy decision before inspecting effects or drawing any pixels.
        val rendered = if (imagePrivacy.masksBitmap(isContextualImage)) {
            source
        } else {
            snapshotIfNeeded(source, painter, semanticsNode, painterInfo, contentScale) ?: source
        }
        val bitmap = bitmapForMapping(rendered, imagePrivacy, isContextualImage, helper) ?: return null
        return BitmapInfo(
            bitmap = bitmap,
            isContextualImage = isContextualImage,
            contentScale = contentScale,
            alignment = reflectionUtils.getAlignment(painterModifier)
        )
    }

    private fun snapshotIfNeeded(
        source: Bitmap,
        painter: Painter,
        node: SemanticsNode,
        info: ModifierInfo?,
        scale: ContentScale?
    ): Bitmap? {
        val config = source.config
        if (config != Bitmap.Config.ALPHA_8 && config != Bitmap.Config.ARGB_8888) return null
        val alpha = reflectionUtils.getPainterAlpha(info?.modifier)
        val filter = reflectionUtils.getPainterColorFilter(info?.modifier)
        // VectorPainter can apply an intrinsic tint and RTL mirroring without a modifier filter.
        if (config == Bitmap.Config.ARGB_8888 && painter !is VectorPainter && alpha == 1f && filter == null) {
            return null
        }
        return painterSnapshots.snapshot(source, painter, node, info, scale, alpha, filter)
    }

    internal fun bitmapForMapping(
        source: Bitmap,
        privacy: ImagePrivacy,
        contextual: Boolean,
        helper: ImageWireframeHelper
    ): Bitmap? {
        if (source.isRecycled) return null
        // Only the exact built-in helper can borrow pixels for the duration of this main-thread call.
        // Older cores synchronously mask, but retain allowed pixels on a background worker.
        if (helper.javaClass == DefaultImageWireframeHelper::class.java &&
            (privacy.masksBitmap(contextual) || BitmapSupport.capturesBeforeReturn)
        ) {
            return source
        }
        // ALPHA_8 is converted separately downstream. Hardware and mutable images need a software copy.
        return try {
            if (source.config == Bitmap.Config.ALPHA_8) source else source.copy(Bitmap.Config.ARGB_8888, false)
        } catch (_: IllegalStateException) {
            // The owner may recycle the bitmap between our check and copy. Keep the background.
            null
        }
    }

    private object BitmapSupport {
        val capturesBeforeReturn = runCatching {
            DefaultImageWireframeHelper::class.java.getDeclaredField("CAPTURES_BITMAP_BEFORE_RETURN")
        }.isSuccess
    }

    private fun resolvePainter(
        semanticsNode: SemanticsNode,
        modifiers: List<ModifierInfo>,
        painterModifier: Modifier?
    ): Painter? {
        val painter = reflectionUtils.getLocalImagePainter(painterModifier)
            ?: reflectionUtils.getAsyncImagePainter(modifiers)
        return painter?.let { reflectionUtils.unwrapAsyncPainter(it) }
            ?: reflectionUtils.getCoil3AsyncImagePainter(semanticsNode)
    }

    private fun resolveBitmapFromPainter(painter: Painter): Bitmap? {
        return when (painter) {
            is BitmapPainter -> reflectionUtils.getBitmapInBitmapPainter(painter)
            is VectorPainter -> reflectionUtils.getBitmapInVectorPainter(painter)
            else -> {
                logUnsupportedPainter(painter)
                null
            }
        }
    }

    private fun sendBitmapInfoTelemetry(bitmap: Bitmap, isContextual: Boolean) {
        sampler.sample()
    }

    private fun logUnsupportedPainter(painter: Painter?) = Unit

    private fun resolveTextOverflow(overflow: TextOverflow): TruncationMode? {
        return when (overflow) {
            TextOverflow.Clip -> TruncationMode.CLIP
            TextOverflow.Ellipsis -> TruncationMode.TAIL
            TextOverflow.Visible -> null
            // Start and middle ellipsis are only available in newer Compose versions.
            else -> when (extractTextOverflowValue(overflow)) {
                TEXT_OVERFLOW_ELLIPSIS_START -> TruncationMode.HEAD
                TEXT_OVERFLOW_ELLIPSIS_MIDDLE -> TruncationMode.MIDDLE
                else -> null
            }
        }
    }

    private fun extractTextOverflowValue(overflowValue: Any): Int? {
        return try {
            // Suppressed: All exceptions (NoSuchFieldException, SecurityException, NullPointerException)
            // are handled by the catch blocks below
            @Suppress("UnsafeThirdPartyFunctionCall")
            val valueField = overflowValue.javaClass.getDeclaredField("value")
            valueField.isAccessible = true
            // Suppressed: All exceptions (IllegalAccessException, IllegalArgumentException, NullPointerException,
            // ExceptionInInitializerError) are handled by the catch blocks below
            @Suppress("UnsafeThirdPartyFunctionCall")
            valueField.get(overflowValue) as? Int
        } catch (e: ReflectiveOperationException) {
            logReflectionExtractionFailure(overflowValue, e)
            null
        } catch (@Suppress("TooGenericExceptionCaught") e: RuntimeException) {
            logReflectionExtractionFailure(overflowValue, e)
            null
        }
    }

    private fun logReflectionExtractionFailure(overflowValue: Any, e: Throwable) = Unit

    private fun convertTextLayoutInfo(
        result: TextLayoutResult,
        multiParagraphCapturedText: String?,
        modifierColor: Color?
    ): TextLayoutInfo {
        val layoutInput = result.layoutInput
        val style = layoutInput.style
        // Unspecified is NaN. Use the same default as Compose's text layout instead
        // of serializing zero and leaving the player to pick its own font size.
        val size = if (style.fontSize.value.isNaN()) {
            resolveDefaults(style, layoutInput.layoutDirection).fontSize
        } else style.fontSize
        return TextLayoutInfo(
            // didOverflowWidth can be true for subpixel rounding on an otherwise
            // complete heading. Do not widen a clipped or ellipsized line.
            singleLine = result.lineCount == 1 && !result.didOverflowHeight && !result.isLineEllipsized(0) &&
                (!result.didOverflowWidth || (result.getLineEnd(0) == layoutInput.text.length &&
                    result.getLineRight(0) <= result.size.width + 1f)),
            text = multiParagraphCapturedText ?: resolveAnnotatedString(layoutInput.text),
            color = modifierColor?.value ?: layoutInput.style.color.value,
            textAlign = layoutInput.style.textAlign,
            fontSize = size.value.toLong(),
            fontFamily = layoutInput.style.fontFamily,
            textOverflow = resolveTextOverflow(layoutInput.overflow)
        )
    }

    internal fun getImagePrivacyOverride(semanticsNode: SemanticsNode): ImagePrivacy? {
        return semanticsNode.config.getOrNull(ImagePrivacySemanticsPropertyKey)
    }

    internal fun getTextAndInputPrivacyOverride(semanticsNode: SemanticsNode): TextAndInputPrivacy? {
        return semanticsNode.config.getOrNull(TextInputSemanticsPropertyKey)
    }

    internal fun getTouchPrivacyOverride(semanticsNode: SemanticsNode): TouchPrivacy? {
        return semanticsNode.config.getOrNull(TouchSemanticsPropertyKey)
    }

    internal fun isNodeHidden(semanticsNode: SemanticsNode): Boolean {
        return semanticsNode.config.getOrNull(SessionReplayHidePropertyKey) ?: false
    }

    internal fun isNodePositionUnavailable(semanticsNode: SemanticsNode, isLeaf: Boolean): Boolean {
        if (!isLeaf || !semanticsNode.isPositionedAtOrigin()) return false
        if (!semanticsNode.fillsNonScrollableRoot()) return true
        val role = semanticsNode.config.replayRole()
        if (role == Role.Image) return false
        // Only let full-screen backdrops through the origin guard, not text or inputs.
        if (role != null || semanticsNode.config.contains(SemanticsProperties.Text) ||
            semanticsNode.config.contains(SemanticsProperties.EditableText)) return true
        return semanticsNode.layoutInfo.getModifierInfo().none { info ->
            isBackground(info) || (reflectionUtils.isDrawBehindElementClass(info.modifier) &&
                Material3Draw.kind(reflectionUtils.getOnDraw(info.modifier)) == Material3Draw.Kind.SCRIM)
        }
    }

    internal fun getInteropView(semanticsNode: SemanticsNode): View? {
        return reflectionUtils.getInteropView(semanticsNode)
    }

    internal fun resolveOnDrawInstance(semanticsNode: SemanticsNode): Any? {
        val drawBehindElement =
            semanticsNode.layoutInfo.getModifierInfo().firstOrNull { modifierInfo ->
                reflectionUtils.isDrawBehindElementClass(modifierInfo.modifier)
            }?.modifier

        return drawBehindElement?.let {
            reflectionUtils.getOnDraw(it)
        }
    }

    private fun resolveOnDrawProperty(onDrawInstance: Any?, fieldType: OnDrawFieldType): Long? {
        val color = onDrawInstance?.let {
            when (fieldType) {
                OnDrawFieldType.FILL_COLOR -> {
                    reflectionUtils.getBoxColor(onDrawInstance)
                }
                OnDrawFieldType.CHECKMARK_COLOR -> {
                    reflectionUtils.getCheckColor(onDrawInstance)
                }
                OnDrawFieldType.BORDER_COLOR -> {
                    reflectionUtils.getBorderColor(onDrawInstance)
                }
                OnDrawFieldType.RADIO_BUTTON_COLOR -> {
                    reflectionUtils.getRadioColor(onDrawInstance)
                }
            }
        }

        // A custom Material color provider may use a derived State that fails outside draw.
        return try {
            (color?.value as? Color)?.value?.toLong()
        } catch (_: RuntimeException) {
            null
        }
    }

    internal fun getProgressBarRangeInfo(semanticsNode: SemanticsNode): ProgressBarRangeInfo? {
        return semanticsNode.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo)
    }

    internal companion object {
        internal enum class OnDrawFieldType {
            FILL_COLOR,
            CHECKMARK_COLOR,
            BORDER_COLOR,
            RADIO_BUTTON_COLOR
        }
        internal const val DEFAULT_COLOR_BLACK = "#000000FF"
        internal const val DEFAULT_COLOR_WHITE = "#FFFFFFFF"
        private const val BITMAP_TELEMETRY_SAMPLE_RATE = 1f

        private const val COMPONENT_NAME = "SemanticsUtils"
        private const val COMPONENT_KEY = "component"
        private const val UNKNOWN_VALUE = "unknown"
        private const val OVERFLOW_TYPE_KEY = "overflow.type"
        private const val ERROR_TYPE_KEY = "error.type"

        internal const val TEXT_OVERFLOW_ELLIPSIS_START = 4
        internal const val TEXT_OVERFLOW_ELLIPSIS_MIDDLE = 5
    }
}
