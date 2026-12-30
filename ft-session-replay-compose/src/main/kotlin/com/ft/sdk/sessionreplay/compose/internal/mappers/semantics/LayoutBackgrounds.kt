package com.ft.sdk.sessionreplay.compose.internal.mappers.semantics

import androidx.compose.ui.layout.LayoutInfo
import androidx.compose.ui.semantics.SemanticsNode
import com.ft.sdk.sessionreplay.compose.internal.data.UiContext
import com.ft.sdk.sessionreplay.compose.internal.utils.SemanticsUtils
import com.ft.sdk.sessionreplay.model.ShapeStyle
import com.ft.sdk.sessionreplay.model.ShapeWireframe
import com.ft.sdk.sessionreplay.model.Wireframe
import com.ft.sdk.sessionreplay.utils.ColorStringFormatter
import java.util.IdentityHashMap

/** A Box with only a background has no semantics. Visit only ancestors of visible nodes,
 * once per snapshot, in paint order. Never descend into a hidden subtree. */
internal class LayoutBackgrounds(
    private val formatter: ColorStringFormatter,
    private val utils: SemanticsUtils,
    private val pickers: PickerWireframes
) {
    private val visited = IdentityHashMap<LayoutInfo, UiContext>()

    fun appendAncestors(
        node: SemanticsNode,
        parent: LayoutInfo?,
        context: UiContext,
        frames: MutableList<Wireframe>
    ): UiContext {
        if (parent == null) return context
        var current = node.layoutInfo.parentInfo
        if (current == null || current === parent) return context
        visited[current]?.let { return it }
        val path = mutableListOf<LayoutInfo>()
        while (current != null && current !== parent && !visited.containsKey(current)) {
            path.add(current)
            current = current.parentInfo
        }
        if (current == null) return context
        var inherited = if (current === parent) context else visited[current] ?: context
        for (i in path.indices.reversed()) {
            val layout = path[i]
            var index = 0
            for (info in layout.getModifierInfo()) {
                if (info.modifier.javaClass.name == "androidx.compose.ui.draw.DrawWithContentElement") {
                    pickers.appendRange(layout, info, inherited, frames)
                }
                if (!utils.isBackground(info)) continue
                val bounds = utils.resolveModifierBounds(info, context.density, context.screenOffsetPx) ?: continue
                val packed = utils.resolveBackgroundColor(info.modifier) ?: continue
                val color = formatter.formatComposeColor(packed) ?: continue
                val radius = utils.resolveBackgroundShape(info.modifier)?.let {
                    utils.resolveCornerRadius(it, bounds, layout.density)
                }
                frames.add(
                    ShapeWireframe(
                        wireframeId(layout.semanticsId, index++), bounds.x, bounds.y, bounds.width, bounds.height,
                        null, ShapeStyle(color, null, radius), null
                    )
                )
                if (!color.endsWith("00")) inherited = inherited.copy(parentContentColor = color)
            }
            visited[layout] = inherited
        }
        return inherited
    }
}
