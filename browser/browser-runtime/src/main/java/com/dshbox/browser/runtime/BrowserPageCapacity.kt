package com.dshbox.browser.runtime

/**
 * Pure capacity rules for the browser page set. The tab ceiling and the live-surface ceiling are
 * independent: tabs keep their metadata after their surface is reclaimed, so a session may hold
 * far more tabs than live WebViews.
 */
internal object BrowserPageCapacity {
    /** Tab ceiling; the metadata list may never grow beyond this. */
    const val MAX_TABS = BrowserPageManager.MAX_PAGES

    /** Live WebView ceiling when the device memory class is unknown or typical. */
    const val DEFAULT_LIVE_PAGES = 4

    const val MIN_LIVE_PAGES = 3
    const val MAX_LIVE_PAGES = 6

    /**
     * Live-surface ceiling for a device memory class, clamped to [MIN_LIVE_PAGES]..[MAX_LIVE_PAGES].
     * Larger memory classes keep more surfaces alive; small ones keep the minimum.
     */
    fun liveCapacityForMemoryClass(memoryClassMegabytes: Int): Int = when {
        memoryClassMegabytes <= 0 -> DEFAULT_LIVE_PAGES
        memoryClassMegabytes < 64 -> MIN_LIVE_PAGES
        memoryClassMegabytes < 128 -> 4
        memoryClassMegabytes < 256 -> 5
        else -> MAX_LIVE_PAGES
    }.coerceIn(MIN_LIVE_PAGES, MAX_LIVE_PAGES)
}

/**
 * One tab as seen by the eviction policy: its identity, whether it still owns a surface and
 * whether something else still references it.
 */
internal data class BrowserEvictionCandidate(
    val pageId: String,
    val live: Boolean,
    val lastUsed: Long,
    val protected: Boolean,
)

/**
 * Chooses which live background tab may lose its WebView. The active tab, protected tabs and
 * already-evicted tabs are never selected; among the remaining ones the least recently used tab
 * is reclaimed first.
 */
internal object BrowserPageEvictionPolicy {
    /** Returns the page id to reclaim, or null when no tab can be reclaimed. */
    fun selectEvictionTarget(candidates: List<BrowserEvictionCandidate>): String? =
        candidates.filter { it.live && !it.protected }
            .minByOrNull { it.lastUsed }
            ?.pageId
}
