package com.dshbox.browser.runtime

/**
 * Page-set mutations that prepare the host reparent BEFORE changing manager state, so a failed
 * reparent (a capture still owns the WebView) leaves the page manager unchanged — never removing a
 * page or moving the active pointer without a mounted surface. Pure and unit-testable.
 */
internal object BrowserPageTransactions {
    /** Activates [targetId], calling [prepare] first; the manager is untouched if prepare is false. */
    fun <T : Any> activate(
        manager: BrowserPageManager<T>,
        targetId: String,
        prepare: (T) -> Boolean,
    ): Boolean {
        val page = manager.all.firstOrNull { it.id == targetId } ?: return false
        if (manager.activePageId == targetId) return true
        // An evicted tab has no surface to reparent; it must be restored before it can be shown.
        val content = page.content ?: return false
        if (!prepare(content)) return false
        return manager.switchTo(targetId) != null
    }

    data class Closed<T>(val result: BrowserPageManager.CloseResult<T>, val wasActive: Boolean)

    /**
     * Closes [pageId]; if it is the active page, reparents to the successor first. Returns null and
     * leaves the manager unchanged when the page can't be closed or the reparent is refused.
     *
     * [successorId] names the tab that takes over; the caller picks it so a restored successor
     * stays the tab the user sees.
     */
    fun <T : Any> close(
        manager: BrowserPageManager<T>,
        pageId: String,
        successorId: String? = null,
        prepare: (T) -> Boolean,
    ): Closed<T>? {
        if (manager.size <= 1) return null
        if (manager.all.none { it.id == pageId }) return null
        val wasActive = manager.activePageId == pageId
        val next = if (wasActive) {
            successorId?.let(manager::page) ?: manager.lastExcept(pageId)
        } else {
            null
        }
        // The successor must own a live surface; an evicted successor cannot be shown.
        val nextContent = next?.content
        if (wasActive && next != null && (nextContent == null || !prepare(nextContent))) return null
        val result = manager.close(pageId, successorId) ?: return null
        return Closed(result, wasActive)
    }
}
