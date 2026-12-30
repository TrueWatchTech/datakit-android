package com.ft.sdk.sessionreplay.compose.internal.mappers.semantics

import com.ft.sdk.sessionreplay.model.ImageWireframe
import com.ft.sdk.sessionreplay.model.PlaceholderWireframe
import com.ft.sdk.sessionreplay.model.ShapeWireframe
import com.ft.sdk.sessionreplay.model.TextWireframe
import com.ft.sdk.sessionreplay.model.Wireframe
import com.ft.sdk.sessionreplay.model.WireframeClip
import com.ft.sdk.sessionreplay.utils.GlobalBounds

/** Retain the measured size and text origin. Compose descendants share a flat Replay node,
 * so the native parent clipping pass cannot infer the boundaries of a scrolling layout. */
internal fun clipFrames(frames: MutableList<Wireframe>, start: Int, viewport: GlobalBounds) {
    var write = start
    for (i in start until frames.size) {
        val frame = frames[i]
        val visible = when (frame) {
            is ShapeWireframe -> frame.clipTo(viewport, frame.x, frame.y, frame.width, frame.height, frame.clip)
            is TextWireframe -> frame.clipTo(viewport, frame.x, frame.y, frame.width, frame.height, frame.clip)
            is ImageWireframe -> frame.clipTo(viewport, frame.x, frame.y, frame.width, frame.height, frame.clip)
            is PlaceholderWireframe -> frame.clipTo(viewport, frame.x, frame.y, frame.width, frame.height, frame.clip)
            else -> frame
        } ?: continue
        if (write != i || frame !== visible) frames[write] = visible
        write++
    }
    if (write < frames.size) frames.subList(write, frames.size).clear()
}

private fun Wireframe.clipTo(
    viewport: GlobalBounds,
    x: Long,
    y: Long,
    width: Long,
    height: Long,
    previous: WireframeClip?
): Wireframe? {
    val top = maxOf(previous?.top ?: 0, viewport.y - y)
    val bottom = maxOf(previous?.bottom ?: 0, y + height - viewport.y - viewport.height)
    val left = maxOf(previous?.left ?: 0, viewport.x - x)
    val right = maxOf(previous?.right ?: 0, x + width - viewport.x - viewport.width)
    if (left + right >= width || top + bottom >= height) return null
    if (top == 0L && bottom == 0L && left == 0L && right == 0L) return this
    if (previous != null && previous.top == top && previous.bottom == bottom &&
        previous.left == left && previous.right == right
    ) return this
    val merged = WireframeClip(top, bottom, left, right)
    // The asynchronous resource callback writes into the original frame, even on cache hits.
    if (this is ImageWireframe) {
        try {
            applyViewportClip(merged)
            return this
        } catch (_: NoSuchMethodError) {
            // A host forcing an older Core still has the original copy-only API.
            return setClip(merged)
        }
    }
    return setClip(merged)
}
