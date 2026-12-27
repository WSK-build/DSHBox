package com.dshbox.browser.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserPageCapacityTest {
    @Test
    fun tabCeilingIsIndependentOfTheLiveSurfaceCeiling() {
        assertEquals(32, BrowserPageCapacity.MAX_TABS)
        assertEquals(32, BrowserPageManager.MAX_PAGES)
        assertEquals(4, BrowserPageCapacity.DEFAULT_LIVE_PAGES)
    }

    @Test
    fun liveCapacityStaysWithinThreeToSixSurfaces() {
        val memoryClasses = listOf(-1, 0, 1, 16, 32, 48, 64, 96, 128, 192, 256, 512, 1024, 4096)
        memoryClasses.forEach { memoryClass ->
            val capacity = BrowserPageCapacity.liveCapacityForMemoryClass(memoryClass)
            assertTrue(
                "memoryClass=$memoryClass capacity=$capacity",
                capacity in BrowserPageCapacity.MIN_LIVE_PAGES..BrowserPageCapacity.MAX_LIVE_PAGES,
            )
        }
    }

    @Test
    fun liveCapacityGrowsWithTheDeviceMemoryClass() {
        assertEquals(3, BrowserPageCapacity.liveCapacityForMemoryClass(32))
        assertEquals(4, BrowserPageCapacity.liveCapacityForMemoryClass(64))
        assertEquals(5, BrowserPageCapacity.liveCapacityForMemoryClass(192))
        assertEquals(6, BrowserPageCapacity.liveCapacityForMemoryClass(512))
        assertEquals(BrowserPageCapacity.DEFAULT_LIVE_PAGES, BrowserPageCapacity.liveCapacityForMemoryClass(0))
    }

    @Test
    fun evictionPrefersTheLeastRecentlyUsedUnprotectedLiveTab() {
        val candidates = listOf(
            BrowserEvictionCandidate("a", live = true, lastUsed = 30, protected = false),
            BrowserEvictionCandidate("b", live = true, lastUsed = 10, protected = false),
            BrowserEvictionCandidate("c", live = true, lastUsed = 20, protected = false),
        )

        assertEquals("b", BrowserPageEvictionPolicy.selectEvictionTarget(candidates))
    }

    @Test
    fun evictionNeverSelectsTheActiveProtectedOrAlreadyEvictedTab() {
        val candidates = listOf(
            BrowserEvictionCandidate("active", live = true, lastUsed = 1, protected = true),
            BrowserEvictionCandidate("observed", live = true, lastUsed = 2, protected = true),
            BrowserEvictionCandidate("evicted", live = false, lastUsed = 0, protected = false),
            BrowserEvictionCandidate("free", live = true, lastUsed = 50, protected = false),
        )

        assertEquals("free", BrowserPageEvictionPolicy.selectEvictionTarget(candidates))
    }

    @Test
    fun evictionFailsWhenEveryLiveTabIsProtected() {
        val candidates = listOf(
            BrowserEvictionCandidate("active", live = true, lastUsed = 1, protected = true),
            BrowserEvictionCandidate("observed", live = true, lastUsed = 2, protected = true),
        )

        assertNull(BrowserPageEvictionPolicy.selectEvictionTarget(candidates))
    }
}
