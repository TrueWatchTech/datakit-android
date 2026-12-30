package com.ft.sdk.sessionreplay.compose.internal.reflection

import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ModifierInfo
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.unit.dp
import com.ft.sdk.sessionreplay.compose.internal.reflection.MaterialControlReader.Indicator
import com.ft.sdk.sessionreplay.utils.GlobalBounds
import java.lang.reflect.Field
import java.lang.reflect.Modifier.isFinal
import java.lang.reflect.Modifier.isStatic
import java.util.concurrent.ConcurrentHashMap

/** Narrow fallback for Material 3 1.4 draw lambdas whose owners and fields R8 renamed.
 * Check the library's own trailing modifiers before looking at any captures.
 * Never invoke a callback or cache a captured object, color or progress value. */
internal object Material3R8 {
    private const val SEMANTICS = "androidx.compose.ui.semantics.AppendedSemanticsElement"
    private const val MAX_CACHED_CLASSES = 64
    private val linearSize = Modifier.size(240.dp, 4.dp)
    private val verticalPadding = Modifier.padding(vertical = 10.dp)
    private val fullWidth = Modifier.fillMaxWidth()
    private val fullHeight = Modifier.fillMaxHeight()
    private val height = Modifier.height(1.dp)
    private val width = Modifier.width(1.dp)

    fun isLinear(elements: List<ModifierInfo>, range: ProgressBarRangeInfo?): Boolean {
        if (range == null || range.steps != 0 || range.range.start != 0f || range.range.endInclusive != 1f ||
            range.current !in 0f..1f
        ) return false
        // IncreaseVerticalSemanticsBounds, progress semantics, default size, Canvas.
        val last = elements.lastIndex
        return last >= 5 && linearSize == elements[last - 1].modifier &&
            elements[last - 2].modifier.javaClass.name == SEMANTICS &&
            verticalPadding == elements[last - 3].modifier &&
            elements[last - 4].modifier.javaClass.name == SEMANTICS
    }

    fun isDivider(elements: List<ModifierInfo>, area: GlobalBounds): Boolean {
        val last = elements.lastIndex
        if (last < 2) return false
        val fill = elements[last - 2].modifier
        val size = elements[last - 1].modifier
        return (area.height == 1L && area.width > 1 && fullWidth == fill && height == size) ||
            (area.width == 1L && area.height > 1 && fullHeight == fill && width == size)
    }

    inline fun dividerColor(draw: Any, themeColor: () -> Long?): Long? {
        // A custom Canvas can also fill the width and be 1 dp tall. Do not invent a
        // theme-colored line unless the owner or the captures also match.
        val color = dividerCapture(draw)
            ?: return if (draw.javaClass.name.startsWith(Material3Draw.Kind.DIVIDER.prefix)) themeColor() else null
        return if (color.isSrgb()) color else themeColor()
    }

    private fun dividerCapture(draw: Any): Long? {
        val fields = captures(draw) as? Divider ?: return null
        if (fields.thickness.getFloat(draw) != 1f) return null
        return fields.color.getLong(draw)
    }

    fun linear(draw: Any, area: GlobalBounds): Indicator? {
        if (area.height <= 0 || area.width <= area.height) return null
        val fields = captures(draw) as? Linear ?: return null
        val cap = fields.cap.getInt(draw)
        val gap = fields.gap.getFloat(draw)
        if (cap !in 0..2 || !gap.isFinite() || gap < 0f || gap > area.width) return null
        val first = fields.first.getLong(draw)
        val second = fields.second.getLong(draw)
        if (!first.isSrgb() || !second.isSrgb() || first == second) return null
        // The default stop captures the active color. Its int may be a merged R8 class id,
        // so neither that value nor field order can be used to identify the active segment.
        val stop = fields.stop.get(draw) ?: return null
        val marker = captures(stop) as? Stop ?: return null
        val active = marker.color.getLong(stop)
        val track = when (active) {
            first -> second
            second -> first
            else -> return null
        }
        return Indicator(area, active, track, null, gap, rounded = cap == 1, stopColor = active)
    }

    // Packed sRGB uses the high 32 bits. Other color spaces need a known owner.
    private fun Long.isSrgb() = toInt() == 0

    private sealed class Captures
    private object Unknown : Captures()
    private class Divider(val thickness: Field, val color: Field) : Captures()
    private class Stop(val color: Field) : Captures()
    private class Linear(val cap: Field, val gap: Field, val first: Field, val second: Field, val stop: Field) : Captures()

    private val cache = ConcurrentHashMap<Class<*>, Captures>()

    private fun captures(value: Any): Captures {
        val type = value.javaClass
        cache[type]?.let { return it }
        if (cache.size >= MAX_CACHED_CLASSES || !type.isSynthetic || !Function1::class.java.isAssignableFrom(type) ||
            type.name.contains("\$\$ExternalSyntheticLambda")
        ) return Unknown
        return cache.getOrPut(type) {
            try {
                inspect(type)
            } catch (_: SecurityException) {
                Unknown
            } catch (_: LinkageError) {
                Unknown
            }
        }
    }

    private fun inspect(type: Class<*>): Captures {
        val fields = type.declaredFields.filterNot { isStatic(it.modifiers) }
        if (fields.any { !isFinal(it.modifiers) }) return Unknown
        val colors = fields.filter { it.type == Long::class.javaPrimitiveType }
        val cap = fields.singleOrNull { it.type == Int::class.javaPrimitiveType }
        val gap = fields.singleOrNull { it.type == Float::class.javaPrimitiveType }
        if (fields.size == 2 && colors.size == 1) {
            if (gap != null) return Divider(gap.accessible(), colors[0].accessible())
            if (cap != null) return Stop(colors[0].accessible())
        }
        if (fields.size != 6 || colors.size != 2 || cap == null || gap == null ||
            fields.none { it.type == Function0::class.java }
        ) return Unknown
        val stop = fields.singleOrNull { it.type == Function1::class.java } ?: return Unknown
        return Linear(cap.accessible(), gap.accessible(), colors[0].accessible(), colors[1].accessible(), stop.accessible())
    }
}
