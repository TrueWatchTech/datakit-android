package com.ft.sdk.sessionreplay.compose.internal.reflection

import androidx.compose.foundation.BorderStroke
import androidx.compose.runtime.State
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.LayoutInfo
import androidx.compose.ui.layout.ModifierInfo
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.ft.sdk.sessionreplay.compose.internal.data.UiContext
import com.ft.sdk.sessionreplay.compose.internal.utils.ReflectionUtils
import com.ft.sdk.sessionreplay.compose.internal.utils.SemanticsUtils
import com.ft.sdk.sessionreplay.utils.GlobalBounds
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.ConcurrentHashMap

/** Read optional Material decorations without linking the SDK against Material 3. */
internal class MaterialControlReader(
    private val utils: SemanticsUtils,
    private val reflection: ReflectionUtils = ReflectionUtils()
) {
    data class Track(val color: Long, val inactive: Long?, val thumb: Long, val hasThumbNode: Boolean = false)
    data class Indicator(
        val bounds: GlobalBounds,
        val color: Long,
        val background: Long,
        val stroke: Stroke?,
        val gap: Float? = null,
        val sweep: Float? = null,
        val startAngle: Float = -90f,
        val bars: List<ClosedFloatingPointRange<Float>>? = null,
        val rounded: Boolean = false,
        val stopColor: Long? = null
    )

    // Collapsing app bars keep both titles placed, but clear semantics and set
    // alpha to zero on the inactive one. Never execute a graphicsLayer block.
    fun transparent(node: SemanticsNode): Boolean = safely {
        isTransparent?.invoke(node) as? Boolean
    } == true

    fun divider(
        layout: LayoutInfo,
        elements: List<ModifierInfo>,
        draw: Any,
        context: UiContext
    ): Pair<GlobalBounds, Long>? {
        val kind = Material3Draw.kind(draw)
        if (kind == null) {
            // Reject unrelated canvases before resolving coordinates or reading fields.
            val last = elements.lastIndex
            if (last < 2 || elements[last - 2].modifier.javaClass.name != "androidx.compose.foundation.layout.FillElement" ||
                elements[last - 1].modifier.javaClass.name != "androidx.compose.foundation.layout.SizeElement"
            ) return null
        } else if (kind != Material3Draw.Kind.DIVIDER) return null
        val area = utils.resolveModifierBounds(elements.last(), context.density, context.screenOffsetPx) ?: return null
        val color = if (kind == null) {
            if (!Material3R8.isDivider(elements, area)) return null
            safely {
                Material3R8.dividerColor(draw) { Material3Theme.colors(layout)?.outlineVariant?.value?.toLong() }
            }
        } else Material3Draw.read(draw, 1) as? Long
        if (color == null) return null
        return area to color
    }

    fun solidFill(node: SemanticsNode, modifiers: List<ModifierInfo>, context: UiContext): Pair<GlobalBounds, Long>? = safely {
        val info = modifiers.lastOrNull() ?: return@safely null
        val draw = onDraw(info) ?: return@safely null
        // A test tag or content description promotes a divider to a semantics node.
        if (Material3Draw.kind(draw) != Material3Draw.Kind.SCRIM) {
            return@safely divider(node.layoutInfo, modifiers, draw, context)
        }
        val packed = Material3Draw.read(draw, 0) as? Long ?: return@safely null
        val opacity = (Material3Draw.read(draw, 1) as? State<*>)?.value as? Float ?: return@safely null
        if (!opacity.isFinite()) return@safely null
        val color = Color(packed.toULong())
        val fill = color.copy(alpha = color.alpha * opacity.coerceIn(0f, 1f))
        utils.resolveInnerBounds(node, context.screenOffsetPx) to fill.value.toLong()
    }

    fun switch(node: SemanticsNode): Track? = safely {
        val parts = children(node.layoutInfo)
        if (parts.size != 2) return@safely null
        val draw = drawing(parts[0], SWITCH) ?: return@safely null
        val track = fields(draw).track?.getSafe(draw).stateColor() ?: return@safely null
        val thumb = background(parts[1]) ?: return@safely null
        Track(track, null, thumb)
    }

    data class SliderTrack(
        val bounds: GlobalBounds,
        val thumbs: List<GlobalBounds>,
        val color: Long,
        val inactive: Long,
        val gap: Float,
        val outerRadius: Float = bounds.height / 2f,
        val innerRadius: Float = outerRadius,
        val stops: Boolean = false,
        val ticks: Ticks? = null
    )

    data class Ticks(val steps: Int, val active: Long, val inactive: Long)

    // The two RangeSlider thumbs are independent semantics nodes. Only the first
    // emits the shared track. Thumb backgrounds are recorded by the normal traversal.
    fun sliderTrack(node: SemanticsNode, context: UiContext): SliderTrack? = safely {
        val layout = node.layoutInfo
        val own = children(layout)
        val parts = if (own.size == 2) own else children(layout.parentInfo)
        val range = parts.size == 3 && (parts[0] === layout || parts[1] === layout)
        if (!range && own.size != 2) return@safely null
        val canvas = children(parts.last()).singleOrNull() as? LayoutInfo ?: return@safely null
        val info = canvas.getModifierInfo().lastOrNull() ?: return@safely null
        val draw = onDraw(info) ?: return@safely null
        val expected = if (range) Material3Draw.Kind.RANGE else Material3Draw.Kind.SLIDER
        val track = utils.resolveModifierBounds(info, context.density, context.screenOffsetPx) ?: return@safely null
        if (track.width <= track.height) return@safely null
        val exact = Material3Draw.kind(draw) == expected
        if (!exact && !isSliderLayout(parts, range)) return@safely null
        if (range && parts[1] === layout) return@safely SliderTrack(track, emptyList(), 0, 0, 0f)
        var thumbColor: Long? = null
        val thumbs = parts.dropLast(1).map {
            val thumb = children(it).singleOrNull() as? LayoutInfo ?: return@safely null
            val background = backgroundInfo(thumb.getModifierInfo()) ?: return@safely null
            if (!exact && thumbColor == null) thumbColor = utils.resolveBackgroundColor(background.modifier)
            utils.resolveModifierBounds(background, context.density, context.screenOffsetPx) ?: return@safely null
        }
        if (!exact) {
            val theme = Material3Theme.colors(layout)
            val active = thumbColor ?: theme?.primary?.value?.toLong() ?: return@safely null
            val inactive = theme?.secondaryContainer?.value?.toLong() ?: faded(active)
            // Only the built-in horizontal track has these defaults. Range thumbs
            // publish subranges, so their individual step counts cannot be combined.
            val standard = track.height == 16L
            val steps = if (standard && !range) utils.getProgressBarRangeInfo(node)?.steps ?: 0 else 0
            return@safely SliderTrack(
                track, thumbs, active, inactive, if (standard) 6f else 0f,
                innerRadius = if (standard) 2f else track.height / 2f,
                stops = standard, ticks = if (steps > 0) Ticks(steps, inactive, active) else null
            )
        }
        val active = Material3Draw.read(draw, 3) as? Long ?: return@safely null
        val inactive = Material3Draw.read(draw, 2) as? Long ?: return@safely null
        val gap = Material3Draw.read(draw, 6) as? Float ?: return@safely null
        if (!gap.isFinite() || gap < 0f) return@safely null
        val outer = (Material3Draw.read(draw, 0) as? Float)?.takeIf { it.isFinite() && it >= 0f }
            ?: (track.height / 2f)
        val inner = (Material3Draw.read(draw, 7) as? Float)?.takeIf { it.isFinite() && it >= 0f } ?: outer
        val stops = Material3Draw.kind(Material3Draw.read(draw, 8)) == Material3Draw.Kind.SLIDER_STOP
        SliderTrack(track, thumbs, active, inactive, gap, outer, inner, stops, Material3Draw.ticks(draw, range))
    }

    fun slider(node: SemanticsNode, knownChildren: List<SemanticsNode>?): Track? = safely {
        val box = children(node.layoutInfo).singleOrNull() ?: return@safely null
        val parts = children(box)
        if (parts.size != 2) return@safely null
        val thumbLayout = children(parts[1]).singleOrNull() as? LayoutInfo ?: return@safely null
        val thumb = background(thumbLayout) ?: return@safely null
        val draw = drawing(parts[0], SLIDER)
        if (draw == null) {
            val track = parts[0] as? LayoutInfo ?: return@safely null
            if (track.getModifierInfo().none { reflection.isDrawBehindElementClass(it.modifier) }) return@safely null
        }
        val active = draw?.let { fields(it).active?.getSafe(it).stateColor() } ?: thumb
        val inactive = draw?.let { fields(it).inactive?.getSafe(it).stateColor() } ?: faded(active)
        Track(active, inactive, thumb, (knownChildren ?: node.children).any { it.layoutInfo === thumbLayout })
    }

    private fun faded(packed: Long): Long {
        val color = Color(packed.toULong())
        return color.copy(alpha = color.alpha * 0.24f).value.toLong()
    }

    private fun isSliderLayout(parts: List<*>, range: Boolean): Boolean {
        val type = Material3Draw.PACKAGE + if (range) "RangeSliderComponents" else "SliderComponents"
        fun matches(index: Int, name: String): Boolean {
            val slot = layoutSlot(parts[index]) as? Enum<*> ?: return false
            return slot.javaClass.name == type && slot.name == name
        }
        return matches(parts.lastIndex, "TRACK") &&
            if (range) matches(0, "STARTTHUMB") && matches(1, "ENDTHUMB") else matches(0, "THUMB")
    }

    fun progressBounds(modifiers: List<ModifierInfo>, context: UiContext): GlobalBounds? = safely {
        val canvas = modifiers.lastOrNull { reflection.isDrawBehindElementClass(it.modifier) }
        utils.resolveModifierBounds(canvas, context.density, context.screenOffsetPx)
    }

    fun indicator(modifiers: List<ModifierInfo>, context: UiContext, range: ProgressBarRangeInfo?): Indicator? = safely {
        for (info in modifiers) {
            val draw = onDraw(info) ?: continue
            val kind = Material3Draw.kind(draw)
            if (kind != null) {
                val bounds = utils.resolveModifierBounds(info, context.density, context.screenOffsetPx) ?: continue
                return@safely Material3Draw.indicator(draw, kind, bounds)
            }
            val name = draw.javaClass.name
            val circular = name == CIRCULAR || name == CIRCULAR + "\$1"
            if (!circular && name != LINEAR) {
                if (info !== modifiers.last() || !Material3R8.isLinear(modifiers, range)) continue
                val bounds = utils.resolveModifierBounds(info, context.density, context.screenOffsetPx) ?: continue
                return@safely Material3R8.linear(draw, bounds)
            }
            // Newer versions expand semantics for accessibility. Measure the canvas itself.
            val bounds = utils.resolveModifierBounds(info, context.density, context.screenOffsetPx) ?: continue
            val fields = fields(draw)
            val color = fields.color?.getSafe(draw) as? Long ?: continue
            val background = fields.background?.getSafe(draw) as? Long ?: continue
            val stroke = if (circular) {
                fields.stroke?.getSafe(draw) as? Stroke ?: continue
            } else null
            return@safely Indicator(bounds, color, background, stroke)
        }
        null
    }

    data class Decoration(
        val background: ModifierInfo?,
        val outline: BorderStroke?,
        val line: BorderStroke?,
        val color: Long? = null,
        val shape: Shape? = null,
        val input: ModifierInfo? = null,
        val trailing: LayoutInfo? = null
    )

    private fun textFieldSize(field: LayoutInfo?) = field?.getModifierInfo()?.firstOrNull {
        it.modifier.javaClass.name == "androidx.compose.foundation.text.TextFieldSizeElement"
    }

    fun textField(node: SemanticsNode, modifiers: List<ModifierInfo>): Decoration? = safely {
        val line = modifiers.firstNotNullOfOrNull { info ->
            val draw = contentDraw?.readFrom(info.modifier) ?: return@firstNotNullOfOrNull null
            indicatorBorder?.readFrom(draw) as? BorderStroke
        }
        // In 1.4 the background is on the field. Newer Material places it inside
        // the decoration box. Only follow the known single-child wrappers.
        val wrapper = children(node.layoutInfo).singleOrNull()
        val inner = children(wrapper).singleOrNull() as? LayoutInfo
        val slots = children(inner)
        val surface = children(slots.firstOrNull()).singleOrNull() as? LayoutInfo
        if (surface != null) {
            val elements = surface.getModifierInfo()
            val focused = node.config.getOrNull(SemanticsProperties.Focused) == true
            val slot = slots.firstOrNull { layoutId(it) == "TextField" }
            val hasFieldSlots = slot != null && layoutId(slots.first()) == "Container"
            val outline = elements.firstOrNull { it.modifier.javaClass.name == BORDER }?.modifier
            val shape = outline?.let { borderShape?.readFrom(it) as? Shape }
            Material3Field.decoration(elements, focused, border(elements), hasFieldSlots, shape)?.let { decoration ->
                // Bound the editable text to its slot, excluding leading/trailing icons.
                val field = children(slot).singleOrNull() as? LayoutInfo
                val dropdown = modifiers.any {
                    it.modifier.javaClass.name == Material3Draw.PACKAGE + "ExposedDropdownMenuAnchorElement"
                }
                val trailing = if (dropdown && isPassive(wrapper) && isPassive(inner)) {
                    val container = slots.firstOrNull { layoutId(it) == "Trailing" }
                    passiveChild(container)?.takeIf { children(it).isEmpty() }
                } else null
                return@safely decoration.copy(input = textFieldSize(field), trailing = trailing)
            }
        }
        val outer = backgroundInfo(modifiers)
        val background = outer ?: inner?.let { backgroundInfo(it.getModifierInfo()) }
        val box = if (outer == null) inner else wrapper
        // BasicTextField has no decoration slots. Its size element is on the inner field itself.
        Decoration(background, if (line == null) outline(box) else null, line, input = textFieldSize(inner))
    }

    private fun outline(box: Any?): BorderStroke? {
        val cutout = children(box).firstOrNull() as? LayoutInfo ?: return null
        val hasCutout = cutout.getModifierInfo().any {
            contentDraw?.readFrom(it.modifier)?.javaClass?.name == OUTLINE_CUTOUT
        }
        if (!hasCutout) return null
        val outline = children(cutout).singleOrNull() as? LayoutInfo ?: return null
        return border(outline.getModifierInfo())
    }

    private fun layoutId(layout: Any?): String? = layoutSlot(layout) as? String

    private fun layoutSlot(layout: Any?): Any? {
        val first = (layout as? LayoutInfo)?.getModifierInfo()?.firstOrNull() ?: return null
        return layoutIdField?.readFrom(first.modifier)
    }

    // The browser may measure a one-line heading slightly wider than Android.
    // Keep the text origin fixed and never extend past the padded title slot.
    fun appBarTitleWidth(node: SemanticsNode, context: UiContext, bounds: GlobalBounds): Long = safely {
        val title = node.layoutInfo.parentInfo ?: return@safely null
        if (title.layoutDirection != LayoutDirection.Ltr || layoutId(title) != "title") return@safely null
        val slots = children(title.parentInfo)
        if (slots.size != 3 || slots[1] !== title || layoutId(slots[0]) != "navigationIcon" ||
            layoutId(slots[2]) != "actionIcons" || children(title).singleOrNull() !== node.layoutInfo
        ) return@safely null
        val padding = title.getModifierInfo().firstOrNull { reflection.isPaddingElement(it.modifier) }
            ?: return@safely null
        val area = utils.resolveModifierBounds(padding, context.density, context.screenOffsetPx) ?: return@safely null
        val extra = area.x + area.width - bounds.x - bounds.width
        val end = reflection.getEndPadding(padding.modifier)
        if (extra > 0 && extra <= end && area.x <= bounds.x) bounds.width + extra else null
    } ?: bounds.width

    // Material's shadow layer immediately precedes the matching opaque surface.
    // Ignore custom graphics blocks, colored shadows and unrelated outer layers.
    fun buttonElevation(modifiers: List<ModifierInfo>, density: Float): Float? = safely {
        if (!Material3Draw.isSurface(modifiers)) return@safely null
        val index = modifiers.indexOfFirst { utils.isBackground(it) }
        val layer = modifiers.getOrNull(index - 1)?.modifier ?: return@safely null
        if (!reflection.isGraphicsLayerElement(layer) ||
            reflection.getClipShape(layer) != utils.resolveBackgroundShape(modifiers[index].modifier)
        ) return@safely null
        val px = shadowElevation?.readFrom(layer) as? Float ?: return@safely null
        if (ambientColor?.readFrom(layer) != Color.Black.value.toLong() ||
            spotColor?.readFrom(layer) != Color.Black.value.toLong()
        ) return@safely null
        (px / density).takeIf { it.isFinite() && it > 0f }
    }

    fun isPassive(layout: Any?): Boolean = safely {
        layout is LayoutInfo && layout.isAttached && layout.isPlaced && semantics != null &&
            semantics?.invoke(layout) == null && transparentLayout?.invoke(layout) == false
    } == true

    private fun passiveChild(layout: Any?): LayoutInfo? {
        if (!isPassive(layout)) return null
        return (children(layout).singleOrNull() as? LayoutInfo)?.takeIf { isPassive(it) }
    }

    // A structural match is sufficient to hide the selection. Only a verified passive
    // row may be used to draw an icon or to change the unmasked rendering.
    class Segment(val passiveRow: LayoutInfo?)

    fun segment(node: SemanticsNode, modifiers: List<ModifierInfo>): Segment? = safely {
        if (!Material3Draw.isSurface(modifiers) ||
            modifiers.none { it.modifier.javaClass.name == "androidx.compose.foundation.layout.LayoutWeightElement" }
        ) return@safely null
        val padding = children(node.layoutInfo).singleOrNull() as? LayoutInfo ?: return@safely null
        val canInspect = semantics != null && transparentLayout != null
        if (canInspect) {
            if (!isPassive(padding)) return@safely null
        } else {
            // Compose 1.6 lacks the passive-layout accessors. Require the exact Material 3
            // padding and intrinsic-height wrappers. Do not inspect a label or icon.
            if (padding.getModifierInfo().singleOrNull()?.modifier?.javaClass?.name !=
                "androidx.compose.foundation.layout.PaddingValuesElement"
            ) return@safely null
        }
        val row = children(padding).singleOrNull() as? LayoutInfo ?: return@safely null
        if (canInspect && !isPassive(row)) return@safely null
        if (row.getModifierInfo().singleOrNull()?.modifier?.javaClass?.name !=
            "androidx.compose.foundation.layout.IntrinsicHeightElement"
        ) return@safely null
        Segment(if (canInspect) row else null)
    }

    fun segmentIcon(
        node: SemanticsNode,
        row: LayoutInfo,
        knownChildren: List<SemanticsNode>?
    ): LayoutInfo? = safely {
        val parts = children(row)
        if (parts.size != 2) return@safely null
        val transition = parts.first() as? LayoutInfo ?: return@safely null
        if (transition.getModifierInfo().lastOrNull()?.modifier?.javaClass?.name !=
            "androidx.compose.animation.EnterExitTransitionElement"
        ) return@safely null
        // AnimatedVisibility publishes an empty semantics configuration. Reject
        // any explicit semantics (including hide, clear and privacy overrides).
        val wrapper = (knownChildren ?: node.children).firstOrNull { it.layoutInfo === transition }
            ?: return@safely null
        if (wrapper.config.isClearingSemantics || wrapper.config.any() ||
            !transition.isAttached || !transition.isPlaced || transparentLayout?.invoke(transition) != false
        ) return@safely null
        val icon = children(transition).singleOrNull() as? LayoutInfo ?: return@safely null
        icon.takeIf { isPassive(it) && children(it).isEmpty() }
    }

    // The active pill is a non-semantic sibling of the icon in NavigationBar and NavigationRail.
    fun navigationIndicator(node: SemanticsNode, context: UiContext): Pair<GlobalBounds, Long>? = safely {
        if (node.config.getOrNull(SemanticsProperties.Selected) != true) return@safely null
        val wrapper = children(node.layoutInfo).singleOrNull() ?: return@safely null
        val parts = children(wrapper)
        if (parts.size !in 3..4 || layoutId(parts[0]) != "indicatorRipple" ||
            layoutId(parts[1]) != "indicator" || layoutId(parts[2]) != "icon") return@safely null
        val pill = parts[1] as? LayoutInfo ?: return@safely null
        val info = backgroundInfo(pill.getModifierInfo()) ?: return@safely null
        val bounds = utils.resolveModifierBounds(info, context.density, context.screenOffsetPx) ?: return@safely null
        val color = utils.resolveBackgroundColor(info.modifier) ?: return@safely null
        bounds to color
    }

    // Dividers are recorded by PassiveControls. Only add a background strip here
    // when it lacks semantics and thus will not be recorded by the normal traversal.
    fun tabStrips(node: SemanticsNode, context: UiContext): List<Pair<GlobalBounds, Long>> = safely {
        val tabs = children(node.layoutInfo.parentInfo)
        if (tabs.size < 3 || tabs[tabs.size - 3] !== node.layoutInfo) return@safely emptyList()
        tabs.takeLast(2).mapNotNull { item ->
            val layout = item as? LayoutInfo ?: return@mapNotNull null
            // Older Compose versions lack getSemanticsConfiguration. Retain the
            // legacy TabRow background path when this information is unavailable.
            if (semantics?.invoke(layout) != null) return@mapNotNull null
            val info = layout.getModifierInfo().lastOrNull() ?: return@mapNotNull null
            if (!utils.isBackground(info)) return@mapNotNull null
            val bounds = utils.resolveModifierBounds(info, context.density, context.screenOffsetPx)
                ?: return@mapNotNull null
            if (bounds.height !in 1L..8L) return@mapNotNull null
            val color = utils.resolveBackgroundColor(info.modifier) ?: return@mapNotNull null
            bounds to color
        }
    }.orEmpty()

    private fun backgroundInfo(modifiers: List<ModifierInfo>) =
        modifiers.firstOrNull { utils.isBackground(it) }

    fun border(modifiers: List<ModifierInfo>): BorderStroke? = safely {
        for (info in modifiers) {
            val element = info.modifier
            val source = when (element.javaClass.name) {
                BORDER -> element
                DRAW_CACHE -> buildCache?.getSafe(element)?.takeIf { it.javaClass.name == OLD_BORDER }
                else -> null
            } ?: continue
            val fields = borders.getOrPut(source.javaClass) { BorderFields(source.javaClass) }
            val brush = fields.brush?.getSafe(source) as? SolidColor ?: continue
            val width = fields.width?.getSafe(source) as? Float ?: continue
            if (width.isFinite() && width >= 0f) return@safely BorderStroke(width.dp, brush)
        }
        null
    }

    private class BorderFields(type: Class<*>) {
        private val prefix = if (type.name == OLD_BORDER) "\$" else ""
        val width = type.getDeclaredFieldSafe(prefix + "width", false)
        val brush = type.getDeclaredFieldSafe(prefix + "brush", false)
    }

    private fun java.lang.reflect.Field.readFrom(source: Any): Any? =
        if (declaringClass.isInstance(source)) getSafe(source) else null

    internal fun children(layout: Any?): List<*> {
        if (layout !is LayoutInfo) return emptyList<Any>()
        return getChildren?.invoke(layout) as? List<*> ?: emptyList<Any>()
    }

    fun drawnContent(info: ModifierInfo): Any? = contentDraw?.readFrom(info.modifier)

    fun clipShape(info: ModifierInfo): Shape? =
        if (reflection.isGraphicsLayerElement(info.modifier)) reflection.getClipShape(info.modifier) else null

    private fun background(layout: Any?): Long? {
        val modifiers = (layout as? LayoutInfo)?.getModifierInfo() ?: return null
        return utils.resolveBackgroundColor(utils.firstBackground(modifiers))
    }

    private fun drawing(layout: Any?, name: String): Any? {
        for (info in (layout as? LayoutInfo)?.getModifierInfo() ?: return null) {
            val draw = onDraw(info) ?: continue
            if (draw.javaClass.name == name || draw.javaClass.name == name + "\$1") return draw
        }
        return null
    }

    internal fun onDraw(info: ModifierInfo): Any? =
        if (reflection.isDrawBehindElementClass(info.modifier)) reflection.getOnDraw(info.modifier) else null

    private fun Any?.stateColor(): Long? = ((this as? State<*>)?.value as? Color)?.value?.toLong()

    // A version or shrinker may change the layout or the optional fields. Never invoke a draw lambda.
    internal inline fun <T> safely(read: () -> T?): T? = try {
        read()
    } catch (_: IllegalAccessException) {
        null
    } catch (_: InvocationTargetException) {
        null
    } catch (_: RuntimeException) {
        null
    } catch (_: LinkageError) {
        null
    }

    // Resolve only the fields for the observed Material drawing class, once per runtime.
    private class Fields(type: Class<*>) {
        val track by lazy { type.getDeclaredFieldSafe("\$trackColor\$delegate", false) }
        val active by lazy { type.getDeclaredFieldSafe("\$activeTrackColor", false) }
        val inactive by lazy { type.getDeclaredFieldSafe("\$inactiveTrackColor", false) }
        val color by lazy { type.getDeclaredFieldSafe("\$color", false) }
        val background by lazy { type.getDeclaredFieldSafe("\$backgroundColor", false) }
        val stroke by lazy { type.getDeclaredFieldSafe("\$stroke", false) }
    }

    private companion object {
        const val OUTLINE_CUTOUT = "androidx.compose.material.OutlinedTextFieldKt\$outlineCutout\$1"
        const val BORDER = "androidx.compose.foundation.BorderModifierNodeElement"
        const val OLD_BORDER = "androidx.compose.foundation.BorderKt\$border\$2\$1"
        const val DRAW_CACHE = "androidx.compose.ui.draw.DrawContentCacheModifier"
        val borders = ConcurrentHashMap<Class<*>, BorderFields>()
        val borderShape by lazy { getClassSafe(BORDER, false)?.getDeclaredFieldSafe("shape", false) }
        val buildCache by lazy { getClassSafe(DRAW_CACHE, false)?.getDeclaredFieldSafe("onBuildDrawCache", false) }
        val contentDraw by lazy {
            getClassSafe("androidx.compose.ui.draw.DrawWithContentElement", false)?.getDeclaredFieldSafe("onDraw", false)
        }
        val indicatorBorder by lazy {
            getClassSafe("androidx.compose.material.TextFieldKt\$drawIndicatorLine\$1", false)
                ?.getDeclaredFieldSafe("\$indicatorBorder", false)
        }
        const val SWITCH = "androidx.compose.material.SwitchKt\$SwitchImpl\$2\$1"
        const val SLIDER = "androidx.compose.material.SliderKt\$Track\$1"
        const val LINEAR = "androidx.compose.material.ProgressIndicatorKt\$LinearProgressIndicator\$1\$1"
        const val CIRCULAR = "androidx.compose.material.ProgressIndicatorKt\$CircularProgressIndicator\$1"
        val shadowElevation by lazy { ComposeReflection.GraphicsLayerElementClass?.getDeclaredFieldSafe("shadowElevation", false) }
        val ambientColor by lazy { ComposeReflection.GraphicsLayerElementClass?.getDeclaredFieldSafe("ambientShadowColor", false) }
        val spotColor by lazy { ComposeReflection.GraphicsLayerElementClass?.getDeclaredFieldSafe("spotShadowColor", false) }
        val transparentLayout by lazy { ComposeReflection.LayoutNodeClass?.getDeclaredMethodSafe("isTransparent", false) }
        val semantics by lazy { ComposeReflection.LayoutNodeClass?.getDeclaredMethodSafe("getSemanticsConfiguration", false) }
        val isTransparent by lazy {
            SemanticsNode::class.java.getDeclaredMethodSafe("isTransparent\$ui", false)
        }
        val layoutIdField by lazy {
            getClassSafe("androidx.compose.ui.layout.LayoutIdElement", false)?.getDeclaredFieldSafe("layoutId", false)
        }
        val getChildren by lazy {
            ComposeReflection.LayoutNodeClass?.getDeclaredMethodSafe("getChildren\$ui_release", false)
                ?: ComposeReflection.LayoutNodeClass?.getDeclaredMethodSafe("getChildren\$ui", false)
        }
        val cache = ConcurrentHashMap<Class<*>, Fields>()
        fun fields(draw: Any) = cache.getOrPut(draw.javaClass) { Fields(draw.javaClass) }
    }
}
