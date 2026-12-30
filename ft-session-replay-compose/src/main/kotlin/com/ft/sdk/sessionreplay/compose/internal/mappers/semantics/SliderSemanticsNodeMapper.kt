/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */
package com.ft.sdk.sessionreplay.compose.internal.mappers.semantics
import com.ft.sdk.sessionreplay.model.*

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.unit.LayoutDirection
import com.ft.sdk.sessionreplay.compose.internal.data.SemanticsWireframe
import com.ft.sdk.sessionreplay.compose.internal.data.UiContext
import com.ft.sdk.sessionreplay.compose.internal.isAdjustable
import com.ft.sdk.sessionreplay.compose.internal.reflection.Material3Theme
import com.ft.sdk.sessionreplay.compose.internal.reflection.MaterialControlReader
import com.ft.sdk.sessionreplay.compose.internal.utils.ColorUtils
import com.ft.sdk.sessionreplay.compose.internal.utils.SemanticsUtils
import com.ft.sdk.sessionreplay.utils.AsyncJobStatusCallback
import com.ft.sdk.sessionreplay.utils.ColorStringFormatter
import com.ft.sdk.sessionreplay.utils.GlobalBounds
import kotlin.math.roundToLong

internal class SliderSemanticsNodeMapper(
    colorStringFormatter: ColorStringFormatter,
    private val semanticsUtils: SemanticsUtils = SemanticsUtils()
) : AbstractSemanticsNodeMapper(colorStringFormatter, semanticsUtils) {
    private val controls = MaterialControlReader(semanticsUtils)
    private val colorUtils = ColorUtils()
    private val circular = lazy { CircularIndicator(semanticsUtils) }

    fun beginSnapshot() {
        if (circular.isInitialized()) circular.value.beginSnapshot()
    }

    override fun map(
        semanticsNode: SemanticsNode,
        parentContext: UiContext,
        asyncJobStatusCallback: AsyncJobStatusCallback
    ): SemanticsWireframe = mapSlider(semanticsNode, parentContext, asyncJobStatusCallback, null)

    fun mapSlider(
        semanticsNode: SemanticsNode,
        parentContext: UiContext,
        asyncJobStatusCallback: AsyncJobStatusCallback,
        knownChildren: List<SemanticsNode>?
    ): SemanticsWireframe {
        val modifiers = semanticsNode.layoutInfo.getModifierInfo()
        val backgrounds = semanticsUtils.resolveBackgroundInfo(semanticsNode, parentContext.screenOffsetPx, modifiers)
        val frames = resolveModifierWireframes(semanticsNode, backgrounds)
        val range = semanticsUtils.getProgressBarRangeInfo(semanticsNode)
        val adjustable = semanticsNode.config.isAdjustable()
        val indicator = if (adjustable) null else controls.indicator(modifiers, parentContext, range) ?: run {
            val canvas = controls.progressBounds(modifiers, parentContext)
            val area = canvas ?: resolveBounds(semanticsNode, parentContext)
            val theme = Material3Theme.colors(semanticsNode.layoutInfo)
            val color = theme?.primary ?: if (parentContext.parentContentColor?.let(colorUtils::isDarkColor) == true) {
                Color.White
            } else Color.Black
            fallbackProgress(area, canvas != null, parentContext.density, color, theme?.secondaryContainer)
        }
        val fraction = indicator?.sweep ?: range?.let { progressFraction(it) }
        val bounds = indicator?.bounds ?: resolveBounds(semanticsNode, parentContext)
        if (indicator?.stroke != null && fraction != null) {
            val circle = circular.value.map(
                resolveId(semanticsNode, frames.size), indicator, fraction, parentContext, asyncJobStatusCallback
            )
            if (circle != null) {
                frames.add(circle)
                return SemanticsWireframe(frames, null)
            }
        }

        val rtl = semanticsNode.layoutInfo.layoutDirection == LayoutDirection.Rtl
        val track = if (adjustable) controls.sliderTrack(semanticsNode, parentContext) else null
        val segments = when {
            track != null -> sliderSegments(track, rtl)
            indicator?.gap != null && indicator.stroke == null -> progressSegments(indicator, fraction, rtl)
            else -> null
        }
        if (segments != null) {
            fun append(part: TrackSegment, left: Float, right: Float = left) {
                val area = part.bounds
                val shape = ShapeWireframe(
                    resolveId(semanticsNode, frames.size), area.x, area.y, area.width, area.height, null,
                    ShapeStyle(convertColor(part.color), null, left), null
                )
                val split = splitRoundedSides(shape, resolveId(semanticsNode, frames.size + 1), left, right)
                frames.add(split?.first ?: shape)
                if (split != null) frames.add(split.second)
            }
            if (track != null) {
                for (part in segments) {
                    val area = part.bounds
                    val left = if (area.x == track.bounds.x) track.outerRadius else track.innerRadius
                    val right = if (area.x + area.width == track.bounds.x + track.bounds.width) {
                        track.outerRadius
                    } else track.innerRadius
                    append(part, left, right)
                }
                for (dot in sliderMarkers(track, segments)) append(dot, dot.bounds.height / 2f)
            } else if (indicator != null) {
                for (part in segments) append(part, if (indicator.rounded) part.bounds.height / 2f else 0f)
                progressStop(indicator, fraction, rtl)?.let { append(it, if (indicator.rounded) it.bounds.height / 2f else 0f) }
            }
            return SemanticsWireframe(frames, null)
        }
        val slider = if (adjustable) controls.slider(semanticsNode, knownChildren) else null
        val active = (indicator?.color ?: slider?.color)?.let { convertColor(it) }
        val inactive = (indicator?.background ?: slider?.inactive)?.let { convertColor(it) }
        val thumb = slider?.thumb?.let { convertColor(it) }
        val progressOnly = !adjustable || fraction == null
        val diameter = if (progressOnly) 0L else THUMB_DIAMETER_DP.coerceAtMost(bounds.width)
        val left = bounds.x + diameter / 2
        val width = (bounds.width - diameter).coerceAtLeast(0)
        val height = if (indicator != null && indicator.stroke == null) bounds.height else TRACK_HEIGHT_DP
        val top = bounds.y + (bounds.height - height) / 2
        val radius = if (progressOnly) 0L else height / 2
        val fallback = if (inactive == null && parentContext.parentContentColor?.let { colorUtils.isDarkColor(it) } == true) {
            SemanticsUtils.DEFAULT_COLOR_WHITE
        } else {
            SemanticsUtils.DEFAULT_COLOR_BLACK
        }

        fun shape(x: Long, y: Long, w: Long, h: Long, color: String, corner: Long) {
            frames.add(
                ShapeWireframe(
                    resolveId(semanticsNode, frames.size), x, y, w, h, null,
                    ShapeStyle(color, null, corner), null
                )
            )
        }
        shape(left, top, width, height, inactive ?: fallback, radius)
        if (fraction != null) {
            val filled = (fraction * width).roundToLong().coerceIn(0L, width)
            val end = left + if (rtl) width - filled else filled
            if (active != null) {
                shape(if (rtl) end else left, top, filled, height, active, radius)
            }
            if (!progressOnly && slider?.hasThumbNode != true) {
                val y = bounds.y + (bounds.height - diameter) / 2
                shape(end - diameter / 2, y, diameter, diameter, thumb ?: fallback, diameter / 2)
            }
        }
        return SemanticsWireframe(frames, null)
    }

    private companion object {
        const val THUMB_DIAMETER_DP = 20L
        const val TRACK_HEIGHT_DP = 4L
    }
}

/** Accessibility bounds can include touch padding. Only a measured canvas gives stroke dimensions. */
internal fun fallbackProgress(
    bounds: GlobalBounds,
    measured: Boolean,
    density: Float,
    color: Color,
    track: Color?
): MaterialControlReader.Indicator {
    val circle = measured && bounds.width == bounds.height && bounds.width > 0
    val stroke = if (circle) Stroke(bounds.width * density / 10f) else null
    val area = if (measured || bounds.height <= 4) bounds else {
        GlobalBounds(bounds.x, bounds.y + (bounds.height - 4) / 2, bounds.width, 4)
    }
    val inactive = track?.takeUnless { it == color } ?: color.copy(alpha = color.alpha * 0.24f)
    return MaterialControlReader.Indicator(area, color.value.toLong(), inactive.value.toLong(), stroke, gap = 0f)
}

internal fun progressFraction(info: ProgressBarRangeInfo): Float? {
    val length = info.range.endInclusive - info.range.start
    if (!length.isFinite() || length <= 0f) return null
    return ((info.current - info.range.start) / length).takeIf { it.isFinite() }?.coerceIn(0f, 1f)
}

internal data class TrackSegment(val bounds: GlobalBounds, val color: Long, val active: Boolean = false)

internal fun sliderSegments(track: MaterialControlReader.SliderTrack, rtl: Boolean): List<TrackSegment> {
    if (track.thumbs.isEmpty()) return emptyList()
    val area = track.bounds
    val gap = track.gap.roundToLong()
    val parts = mutableListOf<TrackSegment>()
    var left = area.x
    var active = track.thumbs.size == 1 && !rtl
    fun append(right: Long) {
        if (right <= left) return
        val bounds = GlobalBounds(left, area.y, right - left, area.height)
        parts.add(TrackSegment(bounds, if (active) track.color else track.inactive, active))
    }
    val end = area.x + area.width
    for (thumb in track.thumbs.sortedBy { it.x }) {
        append((thumb.x - gap).coerceAtMost(end))
        left = maxOf(left, thumb.x + thumb.width + gap)
        active = !active
    }
    append(end)
    return parts
}

internal fun progressSegments(
    indicator: MaterialControlReader.Indicator,
    fraction: Float?,
    rtl: Boolean
): List<TrackSegment> {
    val area = indicator.bounds
    val parts = mutableListOf<TrackSegment>()
    fun append(start: Long, end: Long, color: Long) {
        if (start >= end) return
        val x = area.x + if (rtl) area.width - end else start
        parts.add(TrackSegment(GlobalBounds(x, area.y, end - start, area.height), color))
    }
    // Determinate Material 3 progress is measured along the stroke centerline.
    // A round cap extends the fill by half the thickness at the moving end.
    if (indicator.bars == null && indicator.rounded && area.width >= area.height) {
        val radius = area.height / 2f
        val end = (fraction ?: 0f).coerceIn(0f, 1f) * area.width
        val start = end + minOf(end, (indicator.gap ?: 0f) + area.height)
        if (start <= area.width) append((start - radius).roundToLong().coerceAtLeast(0), area.width, indicator.background)
        if (end > 0f) append(0, (end + radius).roundToLong().coerceIn(area.height, area.width), indicator.color)
        return parts
    }
    val bars = indicator.bars ?: listOf(0f..(fraction ?: 0f))
    var cursor = 0L
    for (bar in bars) {
        val start = (bar.start * area.width).roundToLong().coerceIn(cursor, area.width)
        val end = (bar.endInclusive * area.width).roundToLong().coerceIn(start, area.width)
        if (start == end) continue
        val gap = minOf(end - start, indicator.gap?.roundToLong() ?: 0L)
        append(cursor, start - gap, indicator.background)
        append(start, end, indicator.color)
        cursor = minOf(end + gap, area.width)
    }
    append(cursor, area.width, indicator.background)
    return parts
}

// Material 3's built-in horizontal ticks and stop indicators are 4 dp across.
private const val MARKER_SIZE = 4L
private const val MAX_TRACK_STEPS = 128

internal fun sliderMarkers(
    track: MaterialControlReader.SliderTrack,
    segments: List<TrackSegment>
): List<TrackSegment> {
    val area = track.bounds
    if (segments.isEmpty() || area.height < MARKER_SIZE || area.width < MARKER_SIZE) return emptyList()
    val inset = track.outerRadius.coerceIn(0f, area.width / 2f)
    val length = area.width - 2f * inset
    // Skip dense custom scales rather than expanding an arbitrary step count
    // into thousands of overlapping Replay nodes on the UI thread.
    val ticks = track.ticks?.takeIf { it.steps in 1..MAX_TRACK_STEPS && length >= (it.steps + 1) * MARKER_SIZE }
    if (!track.stops && ticks == null) return emptyList()
    val intervals = (ticks?.steps ?: 0) + 1
    val result = mutableListOf<TrackSegment>()
    for (i in 0..intervals) {
        val center = inset + length * (i.toFloat() / intervals)
        val x = area.x + (center - MARKER_SIZE / 2f).roundToLong()
        // The measured segments already include the thumb gaps, RTL and both
        // range thumbs. Their colors may be identical, so use the actual state.
        val part = segments.firstOrNull {
            x >= it.bounds.x && x + MARKER_SIZE <= it.bounds.x + it.bounds.width
        } ?: continue
        val endpoint = i == 0 || i == intervals
        val color = when {
            endpoint && track.stops && !part.active -> track.color
            ticks == null -> continue
            part.active -> ticks.active
            else -> ticks.inactive
        }
        val y = area.y + (area.height - MARKER_SIZE) / 2
        result.add(TrackSegment(GlobalBounds(x, y, MARKER_SIZE, MARKER_SIZE), color))
    }
    return result
}

internal fun progressStop(
    indicator: MaterialControlReader.Indicator,
    fraction: Float?,
    rtl: Boolean
): TrackSegment? {
    val color = indicator.stopColor ?: return null
    if (indicator.bars != null || fraction == null || fraction >= 1f) return null
    val area = indicator.bounds
    val size = minOf(area.height, MARKER_SIZE)
    if (size <= 0 || area.width < area.height) return null
    val offset = (area.height - size) / 2
    val x = area.x + if (rtl) offset else area.width - size - offset
    return TrackSegment(GlobalBounds(x, area.y + offset, size, size), color)
}
