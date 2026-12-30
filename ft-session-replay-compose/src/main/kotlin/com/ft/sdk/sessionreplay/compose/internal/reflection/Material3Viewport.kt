package com.ft.sdk.sessionreplay.compose.internal.reflection

import androidx.compose.runtime.State
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.LayoutInfo
import androidx.compose.ui.layout.ModifierInfo
import androidx.compose.ui.layout.positionInRoot
import com.ft.sdk.sessionreplay.compose.internal.data.UiContext
import com.ft.sdk.sessionreplay.compose.internal.utils.SemanticsUtils
import com.ft.sdk.sessionreplay.compose.internal.utils.screenBounds
import com.ft.sdk.sessionreplay.utils.GlobalBounds

/** A carousel keeps its original item measurements as the visible mask changes. Read the
 * Material mask state directly, without executing a Shape builder or a graphicsLayer block. */
internal class Material3Viewport(private val utils: SemanticsUtils, private val controls: MaterialControlReader) {
    data class Mask(val bounds: GlobalBounds, val radius: Float? = null)

    fun resolve(layout: LayoutInfo, modifiers: List<ModifierInfo>, context: UiContext): Mask? = controls.safely {
        for (info in modifiers) {
            val shape = controls.clipShape(info)
            if (shape?.javaClass?.name == GENERIC_SHAPE) {
                val builder = builderField?.getSafe(shape) ?: continue
                if (Material3Draw.kind(builder) != Material3Draw.Kind.CAROUSEL) continue
                val scope = Material3Draw.read(builder, 0) ?: continue
                val item = itemInfo?.getSafe(scope) ?: continue
                val state = maskState?.getSafe(item) as? State<*> ?: continue
                val rect = state.value as? Rect ?: continue
                if (!rect.isFinite || !info.coordinates.isAttached) continue
                val position = info.coordinates.positionInRoot() + rect.topLeft
                val bounds = screenBounds(context.screenOffsetPx, position, rect.size, context.density)
                val outline = Material3Draw.read(builder, 1) as? Shape
                val radius = outline?.let { utils.resolveCornerRadius(it, bounds, layout.density) }
                return@safely Mask(bounds, radius)
            }
            if (info.modifier.javaClass.name != "androidx.compose.ui.draw.DrawWithContentElement") continue
            if (Material3Draw.kind(controls.drawnContent(info)) != Material3Draw.Kind.REFRESH) continue
            // Material translates an idle indicator just above the top edge of PullToRefreshBox.
            val host = layout.parentInfo?.getModifierInfo()?.firstOrNull {
                it.modifier.javaClass.name == Material3Draw.PACKAGE + "pulltorefresh.PullToRefreshElement"
            } ?: continue
            val bounds = utils.resolveModifierBounds(host, context.density, context.screenOffsetPx) ?: continue
            return@safely Mask(bounds)
        }
        null
    }

    private companion object {
        const val GENERIC_SHAPE = "androidx.compose.foundation.shape.GenericShape"
        const val CAROUSEL = Material3Draw.PACKAGE + "carousel."
        val builderField by lazy { getClassSafe(GENERIC_SHAPE, false)?.getDeclaredFieldSafe("builder", false) }
        val itemInfo by lazy {
            getClassSafe(CAROUSEL + "CarouselItemScopeImpl", false)?.getDeclaredFieldSafe("itemInfo", false)
        }
        val maskState by lazy {
            getClassSafe(CAROUSEL + "CarouselItemDrawInfoImpl", false)
                ?.getDeclaredFieldSafe("maskRectState\$delegate", false)
        }
    }
}
