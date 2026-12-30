package com.ft.sdk.sessionreplay.compose

import com.ft.sdk.sessionreplay.compose.internal.utils.ScanAwareCache
import org.junit.Assert.*
import org.junit.Test

class ScanAwareCacheTest {
    private var now = 0L
    private val removed = mutableListOf<Int>()
    private val cache = ScanAwareCache<Int, Int>(1024, { it }, { removed.add(it) }, { now })

    private fun scan(keys: IntRange): Int {
        var hits = 0
        for (key in keys) {
            if (cache.get(key) != null) hits++ else cache.put(key, 16)
        }
        now += 100_000_000L
        return hits
    }

    @Test fun oversizedScansKeepTheFirst64EntriesAcrossTenCaptures() {
        for (count in listOf(64, 65, 80)) {
            cache.trimToSize(0)
            assertEquals(0, scan(1..count))
            repeat(10) { assertEquals(64, scan(1..count)) }
        }
    }

    @Test fun viewChangeAdmitsANewPageImmediatelyAndReusesOverlappingKeys() {
        scan(1..64)
        cache.endScan()
        assertEquals(32, scan(33..96))
        assertEquals(64, scan(33..96))
        cache.endScan()
        assertEquals(0, scan(101..164))
        assertEquals(64, scan(101..164))
    }

    @Test fun expiryReleasesUnusedEntriesWithoutAViewSignal() {
        scan(1..64)
        now = 499_999_999L
        cache.put(65, 16)
        assertNull(cache.get(65))
        now = 500_000_000L
        cache.put(65, 16)
        assertEquals(16, cache.get(65))
        assertNull(cache.get(1))
    }

    @Test fun rejectedReplacementAndTrimmingReleaseObserversExactlyOnce() {
        cache.put(1, 300)
        cache.put(2, 700)
        cache.endScan()
        assertEquals(700, cache.get(2))
        cache.put(3, 400) // 300 unprotected bytes alone are insufficient. Don't evict them.
        assertEquals(listOf(400), removed)
        assertEquals(300, cache.get(1))
        cache.put(1, 200)
        cache.put(4, 1025)
        assertEquals(listOf(400, 300, 1025), removed)
        cache.trimToSize(512)
        assertEquals(200, cache.get(1))
        assertNull(cache.get(2))
        cache.trimToSize(0)
        assertTrue(cache.isEmpty())
        assertEquals(listOf(400, 300, 1025, 700, 200), removed)
    }
}
