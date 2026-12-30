@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.ft.sdk.sessionreplay.compose.internal.utils

import android.graphics.Bitmap
import android.text.StaticLayout
import android.view.View
import androidx.compose.runtime.Composition
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.VectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.ModifierInfo
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.text.MultiParagraph
import com.ft.sdk.sessionreplay.compose.internal.reflection.Material3Draw
import com.ft.sdk.sessionreplay.compose.internal.reflection.ComposeReflection
import com.ft.sdk.sessionreplay.compose.internal.reflection.ComposeReflection.AlignmentField
import com.ft.sdk.sessionreplay.compose.internal.reflection.ComposeReflection.BitmapField
import com.ft.sdk.sessionreplay.compose.internal.reflection.ComposeReflection.Coil.AsyncImagePainterClass
import com.ft.sdk.sessionreplay.compose.internal.reflection.ComposeReflection.Coil.ContentPainterElementClass
import com.ft.sdk.sessionreplay.compose.internal.reflection.ComposeReflection.Coil.ContentPainterModifierClass
import com.ft.sdk.sessionreplay.compose.internal.reflection.ComposeReflection.Coil.PainterFieldOfContentPainterElement
import com.ft.sdk.sessionreplay.compose.internal.reflection.ComposeReflection.Coil.PainterFieldOfContentPainterModifier
import com.ft.sdk.sessionreplay.compose.internal.reflection.ComposeReflection.Coil3.ChildFieldOfModifierNode
import com.ft.sdk.sessionreplay.compose.internal.reflection.ComposeReflection.Coil3.HeadFieldOfNodeChain
import com.ft.sdk.sessionreplay.compose.internal.reflection.ComposeReflection.Coil3.NodesFieldOfLayoutNode
import com.ft.sdk.sessionreplay.compose.internal.reflection.ComposeReflection.Coil3.PainterFieldOfPainterNode
import com.ft.sdk.sessionreplay.compose.internal.reflection.ComposeReflection.Coil3.AsyncImagePainter3Class
import com.ft.sdk.sessionreplay.compose.internal.reflection.ComposeReflection.Coil3.PainterNodeClass
import com.ft.sdk.sessionreplay.compose.internal.reflection.ComposeReflection.CompositionField
import com.ft.sdk.sessionreplay.compose.internal.reflection.ComposeReflection.ContentScaleField
import com.ft.sdk.sessionreplay.compose.internal.reflection.ComposeReflection.GetInnerLayerCoordinatorMethod
import com.ft.sdk.sessionreplay.compose.internal.reflection.ComposeReflection.GetInteropViewMethod
import com.ft.sdk.sessionreplay.compose.internal.reflection.ComposeReflection.ImageField
import com.ft.sdk.sessionreplay.compose.internal.reflection.ComposeReflection.LayoutNodeField
import com.ft.sdk.sessionreplay.compose.internal.reflection.ComposeReflection.MultiParagraphText.LayoutField
import com.ft.sdk.sessionreplay.compose.internal.reflection.ComposeReflection.MultiParagraphText.StaticLayoutField
import com.ft.sdk.sessionreplay.compose.internal.reflection.ComposeReflection.PainterElementClass
import com.ft.sdk.sessionreplay.compose.internal.reflection.ComposeReflection.PainterField
import com.ft.sdk.sessionreplay.compose.internal.reflection.getSafe

@Suppress("TooManyFunctions")
internal class ReflectionUtils {

    fun getComposition(view: View): Composition? {
        return CompositionField?.getSafe(view) as? Composition
    }

    fun isBackgroundElement(modifier: Modifier): Boolean {
        return ComposeReflection.BackgroundElementClass?.isInstance(modifier) == true
    }

    fun isPaddingElement(modifier: Modifier): Boolean {
        return ComposeReflection.PaddingElementClass?.isInstance(modifier) == true ||
            ComposeReflection.PaddingValuesModifierClass?.isInstance(modifier) == true
    }

    fun isWrappedCompositionClass(composition: Composition): Boolean {
        return ComposeReflection.WrappedCompositionClass?.isInstance(composition) == true
    }

    fun isAndroidComposeView(any: Any): Boolean {
        return ComposeReflection.AndroidComposeViewClass?.isInstance(any) == true
    }

    fun isDrawBehindElementClass(modifier: Modifier): Boolean {
        return ComposeReflection.Material.DrawBehindElementClass?.isInstance(modifier) == true
    }

    fun getOwner(composition: Composition): Any? {
        return ComposeReflection.OwnerField?.getSafe(composition)
    }

    fun getSemanticsOwner(any: Any): SemanticsOwner? {
        return ComposeReflection.SemanticsOwner?.getSafe(any) as? SemanticsOwner
    }

    fun isGraphicsLayerElement(modifier: Modifier): Boolean {
        return ComposeReflection.GraphicsLayerElementClass?.isInstance(modifier) == true
    }

    fun getPlaceable(semanticsNode: SemanticsNode): Placeable? {
        val layoutNode = LayoutNodeField?.getSafe(semanticsNode)
        val innerLayerCoordinator = layoutNode?.let { GetInnerLayerCoordinatorMethod?.invoke(it) }
        return innerLayerCoordinator as? Placeable
    }

    fun getTopPadding(modifier: Modifier): Float {
        return resolvePaddingField(modifier, ComposeReflection.TopField)
    }

    fun getStartPadding(modifier: Modifier): Float {
        return resolvePaddingField(modifier, ComposeReflection.StartField)
    }

    fun getBottomPadding(modifier: Modifier): Float {
        return resolvePaddingField(modifier, ComposeReflection.BottomField)
    }

    fun getEndPadding(modifier: Modifier): Float {
        return resolvePaddingField(modifier, ComposeReflection.EndField)
    }

    fun getColor(modifier: Modifier): Long? {
        // Session Replay currently resolves Compose backgrounds as a single solid color.
        // Brush-based backgrounds (for example linear gradients) are not supported here.
        val colorValue = ComposeReflection.ColorField?.getSafe(modifier)
        return when (colorValue) {
            is Long -> colorValue
            // Older Compose backgrounds use a nullable (boxed) Color.
            is Color -> colorValue.value.toLong()
            else -> null
        }
    }

    fun getShape(modifier: Modifier): Shape? {
        return ComposeReflection.ShapeField?.getSafe(modifier) as? Shape
    }

    fun getClipShape(modifier: Modifier): Shape? {
        return ComposeReflection.ClipShapeField?.getSafe(modifier) as? Shape
    }

    private fun resolvePaddingField(modifier: Modifier, field: java.lang.reflect.Field?): Float {
        val directValue = field?.getSafe(modifier) as? Float
        if (directValue != null) {
            return directValue
        }
        val paddingValues = ComposeReflection.PaddingValuesField?.getSafe(modifier)
        return field?.getSafe(paddingValues) as? Float ?: 0.0f
    }

    fun getBitmapInVectorPainter(vectorPainter: VectorPainter): Bitmap? {
        val vector = ComposeReflection.Vector.VectorField?.getSafe(vectorPainter)
        val cacheDrawScope = ComposeReflection.Vector.CacheDrawScopeField?.getSafe(vector)
        val mCachedImage = ComposeReflection.Vector.CachedImageField?.getSafe(cacheDrawScope)
        return mCachedImage?.let {
            BitmapField?.getSafe(it) as? Bitmap
        }
    }

    fun getBitmapInBitmapPainter(bitmapPainter: BitmapPainter): Bitmap? {
        return ImageField?.getSafe(bitmapPainter)?.let { image ->
            BitmapField?.getSafe(image) as? Bitmap
        }
    }

    fun getCoil3AsyncImagePainter(semanticsNode: SemanticsNode): Painter? {
        // Check if Coil3 ContentPainterNode is present first to optimize the performance
        // by skipping the node chain iteration
        if (PainterNodeClass == null) return null

        val layoutNode = LayoutNodeField?.getSafe(semanticsNode)
        val nodeChain = NodesFieldOfLayoutNode?.getSafe(layoutNode)
        val headNode = HeadFieldOfNodeChain?.getSafe(nodeChain) as? Modifier.Node
        var currentNode = headNode
        var painterNode: Modifier.Node? = null
        // Iterate NodeChain to find Coil3 `ContentPainterNode`
        while (currentNode != null) {
            if (currentNode::class.java == PainterNodeClass) {
                painterNode = currentNode
                break
            }
            currentNode = ChildFieldOfModifierNode?.getSafe(currentNode) as? Modifier.Node
        }
        return ComposeReflection.Coil3.statePainter.resolve(PainterFieldOfPainterNode?.getSafe(painterNode))
    }

    fun getPainterInfo(modifiers: List<ModifierInfo>): ModifierInfo? =
        modifiers.firstOrNull { PainterElementClass?.isInstance(it.modifier) == true }

    fun getPainterAlpha(modifier: Modifier?): Float =
        ComposeReflection.PainterAlphaField?.getSafe(modifier) as? Float ?: 1f

    fun getPainterColorFilter(modifier: Modifier?): ColorFilter? =
        ComposeReflection.PainterColorFilterField?.getSafe(modifier) as? ColorFilter

    fun getLocalImagePainter(modifier: Modifier?): Painter? =
        PainterField?.getSafe(modifier) as? Painter

    fun getContentScale(modifier: Modifier?): ContentScale? =
        ContentScaleField?.getSafe(modifier) as? ContentScale

    fun getAlignment(modifier: Modifier?): Alignment? =
        AlignmentField?.getSafe(modifier) as? Alignment

    fun getAsyncImagePainter(modifiers: List<ModifierInfo>): Painter? {
        if (AsyncImagePainterClass == null) return null

        val asyncPainter = modifiers.firstNotNullOfOrNull {
            if (ContentPainterModifierClass?.isInstance(it.modifier) == true) {
                PainterFieldOfContentPainterModifier?.getSafe(it.modifier)
            } else if (ContentPainterElementClass?.isInstance(it.modifier) == true) {
                PainterFieldOfContentPainterElement?.getSafe(it.modifier)
            } else {
                null
            }
        }
        return ComposeReflection.Coil.statePainter.resolve(asyncPainter)
    }

    fun unwrapAsyncPainter(painter: Painter): Painter? = when {
        painter is BitmapPainter || painter is VectorPainter -> painter
        AsyncImagePainterClass?.isInstance(painter) == true -> ComposeReflection.Coil.statePainter.resolve(painter)
        AsyncImagePainter3Class?.isInstance(painter) == true -> ComposeReflection.Coil3.statePainter.resolve(painter)
        else -> painter
    }

    fun getMultiParagraphCapturedText(multiParagraph: MultiParagraph): String? {
        val infoList = ComposeReflection.MultiParagraphText.ParagraphInfoListField?.getSafe(multiParagraph) as? List<*>
        val paragraphInfo = infoList?.firstOrNull()
        val paragraph = ComposeReflection.MultiParagraphText.ParagraphField?.getSafe(paragraphInfo)
        val layout = LayoutField?.getSafe(paragraph)
        val staticLayout = StaticLayoutField?.getSafe(layout) as? StaticLayout
        return staticLayout?.text?.toString()
    }

    fun getInteropView(semanticsNode: SemanticsNode): View? {
        return GetInteropViewMethod?.invoke(semanticsNode.layoutInfo) as? View
    }

    fun getOnDraw(modifier: Modifier): Any? {
        return ComposeReflection.Material.OnDrawField?.getSafe(modifier)
    }

    fun getBoxColor(onDrawInstance: Any): State<*>? {
        if (Material3Draw.kind(onDrawInstance) == Material3Draw.Kind.CHECKBOX) {
            return Material3Draw.read(onDrawInstance, 0) as? State<*>
        }
        return ComposeReflection.Material.BoxColorField?.getSafe(onDrawInstance) as? State<*>
    }

    fun getRadioColor(onDrawInstance: Any): State<*>? {
        if (Material3Draw.kind(onDrawInstance) == Material3Draw.Kind.RADIO) {
            return Material3Draw.read(onDrawInstance, 0) as? State<*>
        }
        return ComposeReflection.Material.RadioColorField?.getSafe(onDrawInstance) as? State<*>
    }

    fun getCheckColor(onDrawInstance: Any): State<*>? {
        if (Material3Draw.kind(onDrawInstance) == Material3Draw.Kind.CHECKBOX) {
            return Material3Draw.read(onDrawInstance, 3) as? State<*>
        }
        return ComposeReflection.Material.CheckColorField?.getSafe(onDrawInstance) as? State<*>
    }

    fun getBorderColor(onDrawInstance: Any): State<*>? {
        if (Material3Draw.kind(onDrawInstance) == Material3Draw.Kind.CHECKBOX) {
            return Material3Draw.read(onDrawInstance, 1) as? State<*>
        }
        return ComposeReflection.Material.BorderColorField?.getSafe(onDrawInstance) as? State<*>
    }

    fun getCheckCache(onDrawInstance: Any): Any? {
        return ComposeReflection.Material.CheckCacheField?.getSafe(onDrawInstance)
    }

    fun getCheckPath(checkCache: Any): Path? {
        return ComposeReflection.Material.CheckPathField?.getSafe(checkCache) as? Path
    }
}
