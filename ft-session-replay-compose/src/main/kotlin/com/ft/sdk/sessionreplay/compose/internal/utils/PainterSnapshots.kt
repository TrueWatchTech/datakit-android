/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.ft.sdk.sessionreplay.compose.internal.utils

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.annotation.UiThread
import androidx.compose.runtime.snapshots.ObserverHandle
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.snapshots.SnapshotStateObserver
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.VectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.ModifierInfo
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.ft.sdk.sessionreplay.utils.AsyncJobStatusCallback
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.ceil

private const val CACHE_BYTES = 1024 * 1024
private const val MAX_SNAPSHOT_PIXELS = CACHE_BYTES / 4 / 4 // Four ARGB snapshots fit at this limit.

/** Reproduce effects applied at draw time, which are absent from the painter's source bitmap. */
internal class PainterSnapshots {
    private var observer: SnapshotStateObserver? = null
    private var listening = false
    private val rumContextResolver = SnapshotRumContextResolver()
    private var applicationId: String? = null
    private var sessionId: String? = null
    private var viewId: String? = null
    private val cache = ScanAwareCache<Key, Entry>(
        CACHE_BYTES,
        sizeOf = { it.bitmap.allocationByteCount.coerceAtLeast(4096) },
        // Never recycle a snapshot that an asynchronous encoder may still be reading.
        onRemoved = { entry -> entry.dependencies?.let { observer?.clear(it) } }
    )

    @UiThread
    fun beginSnapshot(callback: AsyncJobStatusCallback) {
        val rum = rumContextResolver.resolve(callback) ?: return
        // Several roots and dialogs can share one RUM view. Don't retain the full context.
        if (viewId != null && (viewId != rum.viewId || sessionId != rum.sessionId ||
                applicationId != rum.applicationId)
        ) {
            cache.endScan()
        }
        applicationId = rum.applicationId
        sessionId = rum.sessionId
        viewId = rum.viewId
    }

    @UiThread
    fun registerMemoryCallbacks(context: Context) {
        if (listening || cache.isEmpty()) return
        try {
            val app = context.applicationContext ?: return
            app.registerComponentCallbacks(MemoryCallbacks(app, WeakReference(this)))
            listening = true
        } catch (_: RuntimeException) {
            // A custom context may not support registration. Keep the normal byte limit.
        }
    }

    @Suppress("DEPRECATION")
    private class MemoryCallbacks(
        private val app: Context,
        private val owner: WeakReference<PainterSnapshots>
    ) : ComponentCallbacks2 {
        override fun onConfigurationChanged(newConfig: Configuration) = Unit
        override fun onLowMemory() = onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
        override fun onTrimMemory(level: Int) {
            val snapshots = owner.get()
            if (snapshots == null) {
                app.unregisterComponentCallbacks(this)
                return
            }
            val target = when (level) {
                ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> return
                ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE, ComponentCallbacks2.TRIM_MEMORY_MODERATE ->
                    CACHE_BYTES * 3 / 4
                ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> CACHE_BYTES / 2
                else -> 0
            }
            snapshots.cache.trimToSize(target)
        }
    }

    @UiThread
    fun snapshot(
        source: Bitmap,
        painter: Painter,
        node: SemanticsNode,
        info: ModifierInfo?,
        scale: ContentScale?,
        alpha: Float,
        filter: ColorFilter?
    ): Bitmap? {
        return try {
            val size = info?.coordinates?.takeIf { it.isAttached }?.size ?: node.size
            val bounds = Size(size.width.toFloat(), size.height.toFloat())
            val drawSize = painterDrawSize(painter.intrinsicSize, bounds, scale ?: ContentScale.Fit) ?: return null
            val density = node.layoutInfo.density
            val key = Key(
                System.identityHashCode(painter), System.identityHashCode(source),
                if (painter is VectorPainter) null else source.generationId,
                drawSize, alpha, filter, density.density, density.fontScale, node.layoutInfo.layoutDirection
            )
            cache.get(key)?.takeIf { it.matches(source, painter) }?.bitmap ?: draw(key, source, painter)
        } catch (_: Exception) {
            // Custom ContentScale implementations and painters may fail outside the host's draw pass.
            null
        }
    }

    private fun draw(key: Key, source: Bitmap, painter: Painter): Bitmap {
        val target = Bitmap.createBitmap(
            ceil(key.size.width).toInt(), ceil(key.size.height).toInt(), Bitmap.Config.ARGB_8888
        )
        val dependencies = if (painter is VectorPainter) Dependencies() else null
        try {
            val render = {
                val density = Density(key.density, key.fontScale)
                CanvasDrawScope().draw(density, key.direction, Canvas(target.asImageBitmap()), key.size) {
                    with(painter) { draw(key.size, alpha = key.alpha, colorFilter = key.filter) }
                }
            }
            if (dependencies != null) {
                // A vector can change through Compose state without changing its cached alpha mask.
                val state = observer ?: observeUntilCollected(WeakReference(this)).also { observer = it }
                state.observeReads(dependencies, invalidate, render)
            } else {
                render()
            }
            cache.put(key, Entry(WeakReference(painter), WeakReference(source), target, dependencies))
            return target
        } catch (e: Exception) {
            dependencies?.let { observer?.clear(it) }
            target.recycle()
            throw e
        }
    }

    private class Dependencies {
        @Volatile var changed = false
    }

    private data class Key(
        val painterId: Int,
        val bitmapId: Int,
        val generation: Int?,
        val size: Size,
        val alpha: Float,
        val filter: ColorFilter?,
        val density: Float,
        val fontScale: Float,
        val direction: LayoutDirection
    )

    private class Entry(
        val painter: WeakReference<Painter>,
        val source: WeakReference<Bitmap>,
        val bitmap: Bitmap,
        val dependencies: Dependencies?
    ) {
        fun matches(bitmapSource: Bitmap, imagePainter: Painter) =
            painter.get() === imagePainter && source.get() === bitmapSource &&
                !bitmap.isRecycled && dependencies?.changed != true
    }

    private companion object {
        val invalidate: (Dependencies) -> Unit = { it.changed = true }
    }
}

// The recorder has no disposal callback. Compose retains active observers globally, so the
// registration and its callbacks must not hold the cache or its owning mapper strongly.
private fun observeUntilCollected(owner: WeakReference<PainterSnapshots>): SnapshotStateObserver {
    val observer = SnapshotStateObserver { it() }
    val handle = AtomicReference<ObserverHandle>()
    try {
        observer.start()
        handle.set(Snapshot.registerApplyObserver { _, _ ->
            if (owner.get() == null) {
                observer.stop()
                handle.get()?.dispose()
            }
        })
        return observer
    } catch (e: Exception) {
        observer.stop()
        throw e
    }
}

internal fun painterDrawSize(intrinsic: Size, bounds: Size, scale: ContentScale): Size? {
    if (bounds.width <= 0f || bounds.height <= 0f) return null
    val source = if (intrinsic == Size.Unspecified) bounds else Size(
        intrinsic.width.takeIf { it.isFinite() && it > 0f } ?: bounds.width,
        intrinsic.height.takeIf { it.isFinite() && it > 0f } ?: bounds.height
    )
    val factor = scale.computeScaleFactor(source, bounds)
    val width = source.width * factor.scaleX
    val height = source.height * factor.scaleY
    // Cap a single ARGB snapshot at 256 KiB before allocating on the UI thread.
    return if (width > 0f && height > 0f && ceil(width) * ceil(height) <= MAX_SNAPSHOT_PIXELS) {
        Size(width, height)
    } else null
}
