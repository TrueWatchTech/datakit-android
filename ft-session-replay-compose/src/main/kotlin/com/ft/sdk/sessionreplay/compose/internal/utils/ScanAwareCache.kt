/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */
package com.ft.sdk.sessionreplay.compose.internal.utils

/**
 * UI-thread cache adapted from Datadog's ScanAwareCache. During a sequential scan, don't
 * evict the entries just read to make space for the tail of an oversized list. The next
 * read of a protected key starts a new scan. A view change can also end a scan explicitly.
 */
internal class ScanAwareCache<K : Any, V : Any>(
    private val maxBytes: Int,
    private val sizeOf: (V) -> Int,
    private val onRemoved: (V) -> Unit,
    private val nanoTime: () -> Long = System::nanoTime
) {
    private class Entry<V>(val value: V, val bytes: Int, var scan: Long, var readAt: Long)

    private val entries = LinkedHashMap<K, Entry<V>>(16, 0.75f, true)
    private var scan = 0L
    private var bytes = 0

    fun isEmpty() = entries.isEmpty()

    fun endScan() {
        scan++
    }

    fun get(key: K): V? {
        val entry = entries[key] ?: return null
        if (entry.scan == scan) endScan()
        entry.scan = scan
        entry.readAt = nanoTime()
        return entry.value
    }

    // A rejected value remains usable by this frame but no longer needs its state observer.
    fun put(key: K, value: V) {
        entries.remove(key)?.let { discard(it) }
        val size = sizeOf(value)
        val now = nanoTime()
        if (size > maxBytes || !canFit(size, now)) {
            onRemoved(value)
            return
        }
        trimToSize(maxBytes - size)
        entries[key] = Entry(value, size, scan, now)
        bytes += size
    }

    // Access order makes protected entries a suffix. Check before evicting anything so
    // a large rejected snapshot cannot displace smaller, reusable images.
    private fun canFit(size: Int, now: Long): Boolean {
        var available = maxBytes - bytes
        if (available >= size) return true
        for (entry in entries.values) {
            if (entry.scan == scan && now - entry.readAt < PROTECTION_NS) return false
            available += entry.bytes
            if (available >= size) return true
        }
        return false
    }

    fun trimToSize(target: Int) {
        if (bytes <= target) return
        val oldest = entries.values.iterator()
        while (bytes > target && oldest.hasNext()) {
            val entry = oldest.next()
            oldest.remove()
            discard(entry)
        }
    }

    private fun discard(entry: Entry<V>) {
        bytes -= entry.bytes
        onRemoved(entry.value)
    }

    private companion object {
        const val PROTECTION_NS = 500_000_000L
    }
}
