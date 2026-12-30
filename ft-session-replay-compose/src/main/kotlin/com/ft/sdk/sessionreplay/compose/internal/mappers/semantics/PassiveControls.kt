package com.ft.sdk.sessionreplay.compose.internal.mappers.semantics

import androidx.compose.runtime.State
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.LayoutInfo
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.unit.Dp
import com.ft.sdk.sessionreplay.TextAndInputPrivacy
import com.ft.sdk.sessionreplay.compose.internal.data.UiContext
import com.ft.sdk.sessionreplay.compose.internal.reflection.Material3Draw
import com.ft.sdk.sessionreplay.compose.internal.reflection.MaterialControlReader
import com.ft.sdk.sessionreplay.compose.internal.reflection.getClassSafe
import com.ft.sdk.sessionreplay.compose.internal.utils.SemanticsUtils
import com.ft.sdk.sessionreplay.model.ShapeStyle
import com.ft.sdk.sessionreplay.model.ShapeWireframe
import com.ft.sdk.sessionreplay.model.Wireframe
import com.ft.sdk.sessionreplay.utils.AsyncJobStatusCallback
import com.ft.sdk.sessionreplay.utils.ColorStringFormatter
import kotlin.math.roundToLong

/** Dividers and read-only Material choices have no semantics nodes. Inspect each
 * placed layout once, stopping at the next semantics or privacy boundary. */
internal class PassiveControls(
    private val formatter: ColorStringFormatter,
    private val utils: SemanticsUtils,
    private val controls: MaterialControlReader
) {
    private val checkbox by lazy { CheckboxSemanticsNodeMapper(formatter, utils) }
    private val radio by lazy { RadioButtonSemanticsNodeMapper(formatter, utils) }

    fun append(node: SemanticsNode, context: UiContext, jobs: AsyncJobStatusCallback, frames: MutableList<Wireframe>) {
        if (node.config.isClearingSemantics || !material3) return
        controls.safely { visit(controls.children(node.layoutInfo), context, jobs, frames, 0) }
    }

    private fun visit(
        children: List<*>,
        context: UiContext,
        jobs: AsyncJobStatusCallback,
        frames: MutableList<Wireframe>,
        depth: Int
    ) {
        if (depth >= 6) return
        for (child in children) {
            // Leave interactive controls and every privacy boundary to the regular traversal.
            if (child !is LayoutInfo || !controls.isPassive(child)) continue
            val descendants = controls.children(child)
            if (descendants.isNotEmpty()) {
                visit(descendants, context, jobs, frames, depth + 1)
                continue
            }
            val modifiers = child.getModifierInfo()
            val info = modifiers.lastOrNull() ?: continue
            val draw = controls.onDraw(info) ?: continue
            val kind = Material3Draw.kind(draw)
            if (kind == null || kind == Material3Draw.Kind.DIVIDER) {
                val (area, color) = controls.divider(child, modifiers, draw, context) ?: continue
                val hex = formatter.formatComposeColor(color) ?: continue
                frames.add(
                    ShapeWireframe(
                        wireframeId(child.semanticsId, 0), area.x, area.y, area.width, area.height,
                        null, ShapeStyle(hex, null, null), null
                    )
                )
                continue
            }
            if (context.textAndInputPrivacy != TextAndInputPrivacy.MASK_SENSITIVE_INPUTS) continue
            if (kind != Material3Draw.Kind.CHECKBOX && kind != Material3Draw.Kind.RADIO) continue
            val area = utils.resolveModifierBounds(info, context.density, context.screenOffsetPx) ?: continue
            if (area.width <= 0 || area.width != area.height) continue
            val id = child.semanticsId
            if (kind == Material3Draw.Kind.CHECKBOX) {
                val fraction = (Material3Draw.read(draw, 4) as? State<*>)?.value as? Float ?: continue
                if (fraction !in 0f..1f) continue
                frames.addAll(checkbox.createCheckboxWireframes(context, jobs, id, draw, fraction > 0f, area))
            } else {
                val color = (Material3Draw.read(draw, 0) as? State<*>)?.value as? Color ?: continue
                val radius = (Material3Draw.read(draw, 1) as? State<*>)?.value as? Dp ?: continue
                if (radius.value !in 0f..area.width / 2f) continue
                val hex = formatter.formatComposeColor(color.value.toLong()) ?: continue
                val padding = if (radius.value > 0f) (area.width / 2f - radius.value).roundToLong() else null
                frames.addAll(radio.createRadioWireframes(id, area, hex, padding))
            }
        }
    }

    private companion object {
        val material3 by lazy {
            getClassSafe(Material3Draw.PACKAGE + "DividerKt", false) != null ||
                getClassSafe(Material3Draw.PACKAGE + "CheckDrawingCache", false) != null
        }
    }
}
