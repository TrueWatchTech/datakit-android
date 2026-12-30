package com.ft.sdk.sessionreplay.compose.internal.mappers.semantics

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.LayoutInfo
import androidx.compose.ui.layout.ModifierInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.LayoutDirection
import com.ft.sdk.sessionreplay.ImagePrivacy
import com.ft.sdk.sessionreplay.TextAndInputPrivacy
import com.ft.sdk.sessionreplay.compose.internal.data.UiContext
import com.ft.sdk.sessionreplay.compose.internal.reflection.Material3Picker
import com.ft.sdk.sessionreplay.compose.internal.reflection.MaterialControlReader
import com.ft.sdk.sessionreplay.compose.internal.utils.SemanticsUtils
import com.ft.sdk.sessionreplay.compose.internal.utils.screenBounds
import com.ft.sdk.sessionreplay.model.*
import com.ft.sdk.sessionreplay.utils.AsyncJobStatusCallback
import com.ft.sdk.sessionreplay.utils.ColorStringFormatter
import com.ft.sdk.sessionreplay.utils.GlobalBounds
import kotlin.math.roundToLong

internal fun rangeBands(
    grid: GlobalBounds,
    range: Material3Picker.Range,
    rtl: Boolean
): List<GlobalBounds> {
    val (start, end) = range
    if (start.x !in 0..6 || end.x !in 0..6 || start.y !in 0..5 || end.y !in start.y..5 ||
        grid.width <= 0 || grid.height < 6) return emptyList()
    val step = grid.width / 7f
    val rowHeight = grid.height / 6f
    // Material paints a 40 dp band inside each 48 dp day target.
    val inset = (rowHeight / 12).roundToLong()
    return (start.y..end.y).mapNotNull { row ->
        val left = if (row == start.y) (step * (start.x + 0.5f) - if (range.first) 0f else rowHeight / 2)
            .roundToLong().coerceAtLeast(0) else 0L
        val right = if (row == end.y) (step * (end.x + 0.5f) + if (range.last) 0f else rowHeight / 2)
            .roundToLong().coerceAtMost(grid.width) else grid.width
        if (right <= left) return@mapNotNull null
        val x = grid.x + if (rtl) grid.width - right else left
        GlobalBounds(x, grid.y + (row * rowHeight).roundToLong() + inset, right - left, rowHeight.roundToLong() - 2 * inset)
    }
}

internal class PickerWireframes(
    private val formatter: ColorStringFormatter,
    private val utils: SemanticsUtils,
    private val controls: MaterialControlReader
) {
    fun appendRange(
        layout: LayoutInfo,
        info: ModifierInfo,
        context: UiContext,
        frames: MutableList<Wireframe>
    ) {
        if (context.textAndInputPrivacy != TextAndInputPrivacy.MASK_SENSITIVE_INPUTS) return
        controls.safely {
            val draw = controls.drawnContent(info) ?: return@safely
            val range = Material3Picker.range(draw) ?: return@safely
            val color = formatter.formatComposeColor(range.color) ?: return@safely
            val area = utils.resolveModifierBounds(info, context.density, context.screenOffsetPx) ?: return@safely
            val rtl = layout.layoutDirection == LayoutDirection.Rtl
            rangeBands(area, range, rtl).forEachIndexed { index, rect ->
                frames.add(shape(wireframeId(layout.semanticsId, 100 + index), rect, color))
            }
        }
    }

    fun isDay(node: SemanticsNode, modifiers: List<ModifierInfo>): Boolean =
        node.config.contains(SemanticsProperties.Selected) && node.config.contains(SemanticsProperties.Text) &&
            controls.safely { Material3Picker.isDay(modifiers) } == true

    fun day(node: SemanticsNode, context: UiContext): TextWireframe? = controls.safely {
        val description = node.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text ?: return@safely null
        val child = node.children.singleOrNull() ?: return@safely null
        if (!allowed(node) || !allowed(child) || context.textAndInputPrivacy != TextAndInputPrivacy.MASK_SENSITIVE_INPUTS) {
            return@safely null
        }
        val label = Material3Picker.number(child, description, 1..31) ?: return@safely null
        val textColor = formatter.formatComposeColor(label.style.color.value.toLong()) ?: return@safely null
        text(child, label, textColor, context)
    }

    private fun allowed(node: SemanticsNode): Boolean {
        val privacy = utils.getTextAndInputPrivacyOverride(node)
        return (privacy == null || privacy == TextAndInputPrivacy.MASK_SENSITIVE_INPUTS) &&
            !utils.isNodeHidden(node) && node.layoutInfo.isPlaced && !node.boundsInRoot.isEmpty
    }

    private fun text(
        child: SemanticsNode,
        number: Material3Picker.Number,
        color: String,
        context: UiContext
    ): TextWireframe? {
        val size = number.style.fontSize.value * child.layoutInfo.density.fontScale
        if (!size.isFinite() || size <= 0) return null
        // A partially clipped line must not be centered in the remaining sliver.
        // Keep its complete line box and let the scroll viewport clip the glyphs.
        val box = utils.resolveInnerBounds(child, context.screenOffsetPx)
        if (box.width <= 0 || box.height <= 0 || child.boundsInRoot.height < size * context.density / 2) return null
        // Center within the actual label and allow fractional glyph widths after dp conversion.
        return TextWireframe(
            child.id.toLong(), box.x - 2, box.y, box.width + 4, box.height, null, null, null,
            number.value, TextStyle("Roboto, sans-serif", size.roundToLong(), color),
            TextPosition(null, Alignment(Horizontal.CENTER, Vertical.CENTER))
        )
    }

    fun isAnalogClock(children: List<SemanticsNode>): Boolean {
        if (children.count { it.config.getOrNull(SemanticsProperties.Role) == Role.RadioButton } < 2) return false
        return children.any { child ->
            child.layoutInfo.getModifierInfo().any {
                it.modifier.javaClass.name == "androidx.compose.material3.ClockDialModifier"
            }
        }
    }

    fun appendDial(
        node: SemanticsNode,
        info: ModifierInfo,
        context: UiContext,
        jobs: AsyncJobStatusCallback,
        frames: MutableList<Wireframe>
    ) {
        if (context.textAndInputPrivacy != TextAndInputPrivacy.MASK_SENSITIVE_INPUTS) return
        controls.safely {
            val draw = controls.drawnContent(info) ?: return@safely
            val colors = Material3Picker.dial(draw) ?: return@safely
            val area = utils.resolveModifierBounds(info, context.density, context.screenOffsetPx) ?: return@safely
            if (area.width <= 0 || area.height != area.width || !allowed(node)) return@safely
            val selected = formatter.formatComposeColor(colors.selected) ?: return@safely
            val plain = formatter.formatComposeColor(colors.unselected) ?: return@safely
            val dial = node.children.singleOrNull()?.takeIf(::allowed) ?: return@safely
            for (group in dial.children) {
                if (!allowed(group) || !group.config.contains(SemanticsProperties.SelectableGroup)) continue
                for (tick in group.children) {
                    val active = tick.config.getOrNull(SemanticsProperties.Selected) ?: continue
                    val child = tick.children.singleOrNull() ?: continue
                    if (!allowed(tick) || !allowed(child)) continue
                    val description = child.config.getOrNull(SemanticsProperties.ContentDescription)?.singleOrNull()
                        ?: continue
                    val number = Material3Picker.number(child, description, 0..59) ?: continue
                    if (active) appendHand(node.id, area, tick, colors.selector, context, jobs, frames)
                    text(child, number, if (active) selected else plain, context)?.let { frames.add(it) }
                }
            }
        }
    }

    // The protocol has no diagonal line. Cache only the most recent synthetic hand (64 KiB).
    private data class Hand(val x: Float, val y: Float, val color: Long)
    private var cached: Pair<Hand, Bitmap>? = null

    private fun appendHand(
        id: Int,
        area: GlobalBounds,
        tick: SemanticsNode,
        packed: Long,
        context: UiContext,
        jobs: AsyncJobStatusCallback,
        frames: MutableList<Wireframe>
    ) {
        val selector = formatter.formatComposeColor(packed) ?: return
        val center = tick.boundsInRoot.center
        val x = ((center.x + context.screenOffsetPx.x) / context.density).roundToLong()
        val y = ((center.y + context.screenOffsetPx.y) / context.density).roundToLong()
        val radius = (area.width * 24f / 256f).roundToLong()
        if (context.imagePrivacy != ImagePrivacy.MASK_ALL) {
            val hand = Hand((x - area.x) * 128f / area.width, (y - area.y) * 128f / area.height, packed)
            val source = cached?.takeIf { it.first == hand }?.second ?: drawHand(hand).also { cached = hand to it }
            val helper = context.imageWireframeHelper
            val bitmap = utils.bitmapForMapping(source, context.imagePrivacy, false, helper)
            if (bitmap != null) {
                helper.createImageWireframeByBitmap(
                    wireframeId(id, 100), area, bitmap, context.density, false,
                    context.imagePrivacy, jobs, null, null, null
                )?.let { frames.add(it) }
            }
        }
        frames.add(shape(wireframeId(id, 101), GlobalBounds(x - radius, y - radius, 2 * radius, 2 * radius), selector, radius))
        frames.add(shape(wireframeId(id, 102), GlobalBounds(area.x + area.width / 2 - 4, area.y + area.height / 2 - 4, 8, 8), selector, 4))
    }

    private fun drawHand(hand: Hand): Bitmap {
        val bitmap = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color(hand.color.toULong()).toArgb()
            strokeWidth = 1f
        }
        Canvas(bitmap).drawLine(64f, 64f, hand.x, hand.y, paint)
        return bitmap
    }

    private fun shape(id: Long, rect: GlobalBounds, color: String, radius: Long = 0) =
        ShapeWireframe(id, rect.x, rect.y, rect.width, rect.height, null, ShapeStyle(color, null, radius), null)
}
