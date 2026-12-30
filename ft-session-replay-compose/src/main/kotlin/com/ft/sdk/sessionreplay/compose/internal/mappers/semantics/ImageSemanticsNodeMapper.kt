/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */
package com.ft.sdk.sessionreplay.compose.internal.mappers.semantics
import com.ft.sdk.sessionreplay.model.*

import androidx.compose.ui.Alignment
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutInfo
import androidx.compose.ui.semantics.SemanticsNode
import com.ft.sdk.sessionreplay.ImagePrivacy
import com.ft.sdk.sessionreplay.TextAndInputPrivacy
import com.ft.sdk.sessionreplay.compose.internal.data.masksBitmap
import com.ft.sdk.sessionreplay.compose.internal.data.BitmapInfo
import com.ft.sdk.sessionreplay.compose.internal.data.SemanticsWireframe
import com.ft.sdk.sessionreplay.compose.internal.data.UiContext
import com.ft.sdk.sessionreplay.compose.internal.utils.SemanticsUtils
import com.ft.sdk.sessionreplay.utils.AsyncJobStatusCallback
import com.ft.sdk.sessionreplay.utils.ColorStringFormatter
import com.ft.sdk.sessionreplay.utils.GlobalBounds

internal class ImageSemanticsNodeMapper(
    colorStringFormatter: ColorStringFormatter,
    private val semanticsUtils: SemanticsUtils
) : AbstractSemanticsNodeMapper(colorStringFormatter, semanticsUtils) {

    override fun map(
        semanticsNode: SemanticsNode,
        parentContext: UiContext,
        asyncJobStatusCallback: AsyncJobStatusCallback
    ): SemanticsWireframe {
        val modifiers = semanticsNode.layoutInfo.getModifierInfo()
        val painterInfo = semanticsUtils.getPainterInfo(modifiers)
        val containerBounds = semanticsUtils.resolveModifierBounds(
            painterInfo, parentContext.density, parentContext.screenOffsetPx
        ) ?: resolveBounds(semanticsNode, parentContext)
        val imagePrivacy =
            semanticsUtils.getImagePrivacyOverride(semanticsNode) ?: parentContext.imagePrivacy
        val bitmapInfo = semanticsUtils.resolveSemanticsPainter(
            semanticsNode, modifiers, imagePrivacy, parentContext.imageWireframeHelper, painterInfo
        )
        val outerBounds = semanticsUtils.resolveOuterBounds(containerBounds, modifiers)
        val backgrounds = semanticsUtils.resolveBackgroundInfo(
            semanticsNode, parentContext.screenOffsetPx, modifiers, outerBounds
        )
        val containerFrames = resolveModifierWireframes(semanticsNode, backgrounds)
        val imageWireframe = if (bitmapInfo != null) {
            // Images use the first clip at the outer bounds, then the last background radius.
            val radius = semanticsUtils.resolveClipCornerRadius(
                modifiers, outerBounds, semanticsNode.layoutInfo.density
            ) ?: backgrounds.lastOrNull()?.cornerRadius
            // With invalid bounds no background frame is emitted, but the style may still exist.
            val imageShapeStyle = if (radius != null) {
                ShapeStyle(null, null, radius)
            } else {
                val background = semanticsUtils.firstBackground(modifiers)
                semanticsUtils.resolveBackgroundColor(background)?.let { convertColor(it) }
                    ?.let { ShapeStyle(null, null, null) }
            }
            createImage(
                semanticsNode.id.toLong(), containerBounds, bitmapInfo, parentContext,
                imagePrivacy, asyncJobStatusCallback, imageShapeStyle
            )
        } else {
            null
        }

        imageWireframe?.let {
            containerFrames.add(it)
        }
        return SemanticsWireframe(
            wireframes = containerFrames,
            uiContext = null
        )
    }

    // Called only for known non-semantic Material slots. Never use the owner's
    // bounds or treat an arbitrary bitmap or asynchronous painter as an icon.
    fun decoration(
        owner: SemanticsNode,
        icon: LayoutInfo,
        context: UiContext,
        jobs: AsyncJobStatusCallback
    ): Wireframe? {
        val inputPrivacy = semanticsUtils.getTextAndInputPrivacyOverride(owner) ?: context.textAndInputPrivacy
        val privacy = semanticsUtils.getImagePrivacyOverride(owner) ?: context.imagePrivacy
        if (owner.config.isClearingSemantics || inputPrivacy != TextAndInputPrivacy.MASK_SENSITIVE_INPUTS ||
            privacy == ImagePrivacy.MASK_ALL
        ) return null
        val modifiers = icon.getModifierInfo()
        if (modifiers.size != 1 && (modifiers.size != 2 ||
                modifiers[0].modifier.javaClass.name != "androidx.compose.foundation.layout.SizeElement")
        ) return null
        val painter = semanticsUtils.getPainterInfo(modifiers) ?: return null
        if (painter !== modifiers.last() || !semanticsUtils.isVectorPainter(painter)) return null
        val bounds = semanticsUtils.resolveModifierBounds(painter, context.density, context.screenOffsetPx) ?: return null
        val bitmap = semanticsUtils.resolveSemanticsPainter(
            owner, modifiers, privacy, context.imageWireframeHelper, painter
        ) ?: return null
        if (privacy.masksBitmap(bitmap.isContextualImage)) return null
        return createImage(icon.semanticsId.toLong(), bounds, bitmap, context, privacy, jobs, null)
    }

    private fun createImage(
        id: Long,
        bounds: GlobalBounds,
        bitmap: BitmapInfo,
        context: UiContext,
        privacy: ImagePrivacy,
        jobs: AsyncJobStatusCallback,
        shape: ShapeStyle?
    ): Wireframe? {
        val scaled = calculateScaledImageBounds(bounds, bitmap, context.density)
        return context.imageWireframeHelper.createImageWireframeByBitmap(
            id, scaled.bounds, bitmap.bitmap, context.density, bitmap.isContextualImage, privacy,
            jobs, scaled.clipping, shape, null
        )
    }

    internal fun calculateScaledImageBounds(
        containerBounds: GlobalBounds,
        bitmapInfo: BitmapInfo,
        density: Float
    ): ScaledImageInfo {
        val contentScale = bitmapInfo.contentScale
        val alignment = bitmapInfo.alignment ?: Alignment.Center

        val bitmapWidthDp = bitmapInfo.bitmap.width / density
        val bitmapHeightDp = bitmapInfo.bitmap.height / density
        val containerWidthDp = containerBounds.width.toFloat()
        val containerHeightDp = containerBounds.height.toFloat()

        if (hasInvalidDimensions(bitmapWidthDp, bitmapHeightDp, containerWidthDp, containerHeightDp)) {
            return ScaledImageInfo(bounds = containerBounds, clipping = null)
        }

        val scaledSize = calculateScaledSize(
            contentScale = contentScale,
            bitmapWidthDp = bitmapWidthDp,
            bitmapHeightDp = bitmapHeightDp,
            containerWidthDp = containerWidthDp,
            containerHeightDp = containerHeightDp
        )

        val (offsetX, offsetY) = calculateAlignmentOffset(
            alignment = alignment,
            scaledWidth = scaledSize.width,
            scaledHeight = scaledSize.height,
            containerWidth = containerWidthDp,
            containerHeight = containerHeightDp
        )

        val imageBounds = GlobalBounds(
            containerBounds.x + offsetX.toLong(),
            containerBounds.y + offsetY.toLong(),
            scaledSize.width.toLong(),
            scaledSize.height.toLong()
        )

        val clipping = calculateClipping(
            containerBounds = containerBounds,
            imageBounds = imageBounds
        )

        return ScaledImageInfo(bounds = imageBounds, clipping = clipping)
    }

    private fun calculateScaledSize(
        contentScale: ContentScale?,
        bitmapWidthDp: Float,
        bitmapHeightDp: Float,
        containerWidthDp: Float,
        containerHeightDp: Float
    ): ScaledSize {
        val scaleX = containerWidthDp / bitmapWidthDp
        val scaleY = containerHeightDp / bitmapHeightDp

        return when (contentScale) {
            ContentScale.Crop -> {
                val scaleFactor = maxOf(scaleX, scaleY)
                ScaledSize(
                    width = bitmapWidthDp * scaleFactor,
                    height = bitmapHeightDp * scaleFactor
                )
            }
            ContentScale.Fit -> {
                val scaleFactor = minOf(scaleX, scaleY)
                ScaledSize(
                    width = bitmapWidthDp * scaleFactor,
                    height = bitmapHeightDp * scaleFactor
                )
            }
            ContentScale.FillHeight -> {
                ScaledSize(
                    width = bitmapWidthDp * scaleY,
                    height = containerHeightDp
                )
            }
            ContentScale.FillWidth -> {
                ScaledSize(
                    width = containerWidthDp,
                    height = bitmapHeightDp * scaleX
                )
            }
            ContentScale.Inside -> {
                if (bitmapWidthDp <= containerWidthDp && bitmapHeightDp <= containerHeightDp) {
                    ScaledSize(width = bitmapWidthDp, height = bitmapHeightDp)
                } else {
                    val scaleFactor = minOf(scaleX, scaleY)
                    ScaledSize(
                        width = bitmapWidthDp * scaleFactor,
                        height = bitmapHeightDp * scaleFactor
                    )
                }
            }
            ContentScale.None -> {
                ScaledSize(width = bitmapWidthDp, height = bitmapHeightDp)
            }
            ContentScale.FillBounds -> {
                ScaledSize(width = containerWidthDp, height = containerHeightDp)
            }
            else -> {
                val scaleFactor = minOf(scaleX, scaleY)
                ScaledSize(
                    width = bitmapWidthDp * scaleFactor,
                    height = bitmapHeightDp * scaleFactor
                )
            }
        }
    }

    private fun calculateAlignmentOffset(
        alignment: Alignment,
        scaledWidth: Float,
        scaledHeight: Float,
        containerWidth: Float,
        containerHeight: Float
    ): Pair<Float, Float> {
        val horizontalSpace = containerWidth - scaledWidth
        val verticalSpace = containerHeight - scaledHeight

        val offsetX = when (alignment) {
            Alignment.TopStart, Alignment.CenterStart, Alignment.BottomStart -> 0f
            Alignment.TopCenter, Alignment.Center, Alignment.BottomCenter -> horizontalSpace / 2f
            Alignment.TopEnd, Alignment.CenterEnd, Alignment.BottomEnd -> horizontalSpace
            else -> horizontalSpace / 2f
        }

        val offsetY = when (alignment) {
            Alignment.TopStart, Alignment.TopCenter, Alignment.TopEnd -> 0f
            Alignment.CenterStart, Alignment.Center, Alignment.CenterEnd -> verticalSpace / 2f
            Alignment.BottomStart, Alignment.BottomCenter, Alignment.BottomEnd -> verticalSpace
            else -> verticalSpace / 2f
        }

        return Pair(offsetX, offsetY)
    }

    private fun calculateClipping(
        containerBounds: GlobalBounds,
        imageBounds: GlobalBounds
    ): WireframeClip? {
        val left = if (imageBounds.x < containerBounds.x) {
            containerBounds.x - imageBounds.x
        } else {
            0L
        }
        val top = if (imageBounds.y < containerBounds.y) {
            containerBounds.y - imageBounds.y
        } else {
            0L
        }
        val right = if (imageBounds.x + imageBounds.width > containerBounds.x + containerBounds.width) {
            (imageBounds.x + imageBounds.width) - (containerBounds.x + containerBounds.width)
        } else {
            0L
        }
        val bottom = if (imageBounds.y + imageBounds.height > containerBounds.y + containerBounds.height) {
            (imageBounds.y + imageBounds.height) - (containerBounds.y + containerBounds.height)
        } else {
            0L
        }

        val needsClipping = hasClipping(left, top, right, bottom)
        return if (needsClipping) {
            WireframeClip(top, bottom, left, right)
        } else {
            null
        }
    }

    private fun hasInvalidDimensions(
        bitmapWidth: Float,
        bitmapHeight: Float,
        containerWidth: Float,
        containerHeight: Float
    ): Boolean {
        return bitmapWidth <= 0 || bitmapHeight <= 0 || containerWidth <= 0 || containerHeight <= 0
    }

    private fun hasClipping(left: Long, top: Long, right: Long, bottom: Long): Boolean {
        return left > 0 || top > 0 || right > 0 || bottom > 0
    }

    internal data class ScaledSize(val width: Float, val height: Float)

    internal data class ScaledImageInfo(
        val bounds: GlobalBounds,
        val clipping: WireframeClip?
    )
}
