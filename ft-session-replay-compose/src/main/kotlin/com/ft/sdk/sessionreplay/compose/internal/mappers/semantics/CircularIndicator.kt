package com.ft.sdk.sessionreplay.compose.internal.mappers.semantics

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.toArgb
import com.ft.sdk.sessionreplay.ImagePrivacy
import com.ft.sdk.sessionreplay.compose.internal.data.UiContext
import com.ft.sdk.sessionreplay.compose.internal.reflection.MaterialControlReader.Indicator
import com.ft.sdk.sessionreplay.compose.internal.utils.SemanticsUtils
import com.ft.sdk.sessionreplay.model.Wireframe
import com.ft.sdk.sessionreplay.utils.AsyncJobStatusCallback

/** The wireframe protocol has no arc. Draw just the two Material strokes, never the host view. */
internal class CircularIndicator(private val utils: SemanticsUtils) {
    private data class Arc(
        val color: Int,
        val background: Int,
        val fraction: Float,
        val width: Float,
        val round: Boolean,
        val gap: Float?,
        val startAngle: Float
    )

    private class CachedArc(val bitmap: Bitmap, var lastSnapshot: Long)

    // UI thread only. Eight 80 x 80 ARGB bitmaps, at most 200 KiB.
    private val cache = LinkedHashMap<Arc, CachedArc>(CAPACITY, 1f, true)
    private var snapshot = 0L

    fun beginSnapshot() {
        snapshot++
    }

    private fun bitmapFor(arc: Arc): Bitmap? {
        val hit = cache[arc]
        if (hit != null && !hit.bitmap.isRecycled) {
            hit.lastSnapshot = snapshot
            return hit.bitmap
        }
        val bitmap = draw(arc) ?: return null
        if (hit == null && cache.size == CAPACITY) {
            // Access order puts unused entries first. If every slot was used this pass,
            // evicting the first would also evict the first hit of the next traversal.
            val oldest = cache.values.iterator()
            if (oldest.next().lastSnapshot == snapshot) return bitmap
            oldest.remove() // Never recycle pixels still in use by an encoder.
        }
        cache[arc] = CachedArc(bitmap, snapshot)
        return bitmap
    }

    fun map(
        id: Long,
        indicator: Indicator,
        fraction: Float,
        context: UiContext,
        jobs: AsyncJobStatusCallback
    ): Wireframe? {
        val stroke = indicator.stroke ?: return null
        val bounds = indicator.bounds
        if (context.imagePrivacy == ImagePrivacy.MASK_ALL || bounds.width <= 0 || bounds.width != bounds.height) {
            return null
        }
        val width = stroke.width * SIZE / (bounds.width * context.density)
        if (!width.isFinite() || width <= 0f || width >= SIZE) return null
        val arc = Arc(
            Color(indicator.color.toULong()).toArgb(), Color(indicator.background.toULong()).toArgb(),
            fraction, width, stroke.cap == StrokeCap.Round, indicator.gap?.let { it * SIZE / bounds.width },
            indicator.startAngle
        )
        val source = bitmapFor(arc) ?: return null
        val helper = context.imageWireframeHelper
        val bitmap = utils.bitmapForMapping(source, context.imagePrivacy, false, helper) ?: return null
        return helper.createImageWireframeByBitmap(
            id, bounds, bitmap, context.density, false, context.imagePrivacy, jobs, null, null, null
        )
    }

    private fun draw(arc: Arc): Bitmap? = try {
        val bitmap = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = arc.width
            strokeCap = if (arc.round) Paint.Cap.ROUND else Paint.Cap.BUTT
            color = arc.background
        }
        val inset = arc.width / 2
        val sweep = 360f * arc.fraction
        if (arc.gap == null || sweep == 0f) {
            canvas.drawCircle(SIZE / 2f, SIZE / 2f, SIZE / 2f - inset, paint)
        } else {
            val spacing = arc.gap + if (arc.round) arc.width else 0f
            val gap = minOf(sweep, spacing * 360f / (Math.PI.toFloat() * SIZE))
            val remaining = 360f - sweep - 2 * gap
            if (remaining > 0f) {
                canvas.drawArc(inset, inset, SIZE - inset, SIZE - inset, arc.startAngle + sweep + gap, remaining, false, paint)
            }
        }
        paint.color = arc.color
        canvas.drawArc(inset, inset, SIZE - inset, SIZE - inset, arc.startAngle, sweep, false, paint)
        bitmap
    } catch (_: OutOfMemoryError) {
        null
    }

    private companion object {
        const val CAPACITY = 8
        const val SIZE = 80
    }
}
