package com.dshbox.browser.runtime

import org.json.JSONArray
import org.json.JSONObject

/**
 * Outcome of one shared page operation.
 *
 * [contextChanged] marks a change of the visible document, so the caller advances the control
 * generation and invalidates the previous AI references.
 */
internal data class BrowserPageOperationResult(
    val code: String,
    val executed: Boolean,
    val contextChanged: Boolean = false,
)

/**
 * Owns the tab set of one browser session: the metadata list, the live-surface budget and the
 * eviction/restore rules. The mounted activity and the background session drive the same
 * controller, so their `page` command semantics cannot drift apart.
 */
internal class BrowserPageSetController<T : Any>(
    val manager: BrowserPageManager<T>,
    private val protection: BrowserPageProtection = BrowserPageProtection(),
    /** The live-surface budget of the device; resolved once, never per eviction step. */
    private val liveCapacity: Int = BrowserPageCapacity.DEFAULT_LIVE_PAGES,
) {
    /**
     * Recomputes the protection signals from the host state. The host installs it so the signals
     * are always current at the moment an eviction decision is taken.
     */
    var refreshProtectionSignals: () -> Unit = {}

    /** Platform seam the controller needs from its host. */
    interface Host<T : Any> {
        /** Creates a new live surface for a tab. */
        fun createSurface(): T

        /** Installs the session and window callbacks plus the action gate on a new surface. */
        fun installSurface(surface: T)

        /** Prepares the foreground reparent of [surface]; false refuses the change. */
        fun prepareSurface(surface: T): Boolean

        /** Releases a surface no longer owned by a tab. */
        fun releaseSurface(surface: T, pageId: String)

        /**
         * Shows the tab in the foreground and synchronizes the window UI. [restoredUrl] carries the
         * last committed URL of a restored tab, so the address bar and the document identity are
         * bound to the real URL instead of the empty URL of a fresh surface.
         */
        fun activateTab(pageId: String, restoredUrl: String?): Boolean

        /** Loads the initial document of a freshly created tab. */
        fun loadInitialUrl(surface: T, url: String?)

        /**
         * Loads the last committed URL of a restored tab. The tab keeps its id, title, url and
         * order; the in-page state (JS, forms, scroll, history) is lost with the old surface.
         */
        fun loadRestoredUrl(surface: T, url: String)
    }

    private lateinit var host: Host<T>

    fun bindHost(host: Host<T>) {
        this.host = host
    }

    /** Page list payload shared by every page command response. */
    fun listData(): JSONObject {
        val pages = JSONArray()
        manager.all.forEach { page ->
            pages.put(JSONObject()
                .put("pageId", page.id)
                .put("title", page.title.take(MAX_PAGE_TITLE_CHARS))
                .put("url", browserSafePageUrl(page.url))
                .put("active", page.id == manager.activePageId))
        }
        return JSONObject()
            .put("pages", pages)
            .put("activePageId", manager.activePageId ?: JSONObject.NULL)
            .put("limit", BrowserPageManager.MAX_PAGES)
    }

    /**
     * The result of a page list. Both the mounted window and the background session return it, so
     * the two command paths report the same code, the same executed flag and the same payload.
     */
    fun listResult(): BrowserPageCommandResult = BrowserPageCommandResult("OK", true, listData())

    /** Creates a tab, reclaims a background surface when the live budget is exhausted. */
    fun new(url: String?): BrowserPageOperationResult {
        if (manager.size >= BrowserPageManager.MAX_PAGES) {
            return BrowserPageOperationResult("PAGE_LIMIT", false)
        }
        if (!makeRoom(keepPageId = null)) {
            return BrowserPageOperationResult(PAGE_CAPACITY_BUSY, false)
        }
        val surface = runCatching { host.createSurface() }.getOrNull()
            ?: return BrowserPageOperationResult("PAGE_CREATE_FAILED", false)
        val previous = manager.active
        val page = manager.add(surface)
        if (page == null) {
            host.releaseSurface(surface, "")
            return BrowserPageOperationResult("PAGE_LIMIT", false)
        }
        if (runCatching { host.installSurface(surface) }.isFailure) {
            manager.close(page.id)
            host.releaseSurface(surface, page.id)
            // The window still shows the previous tab; the active pointer must follow it back.
            restorePrevious(previous)
            return BrowserPageOperationResult("PAGE_CREATE_FAILED", false)
        }
        if (!host.activateTab(page.id, null)) {
            manager.close(page.id)
            host.releaseSurface(surface, page.id)
            restorePrevious(previous)
            return BrowserPageOperationResult("PAGE_CREATE_FAILED", false)
        }
        // The shown tab owns the manager's active pointer.
        manager.switchTo(page.id)
        if (runCatching { host.loadInitialUrl(surface, url) }.isFailure) {
            // A half-initialized tab must never stay visible: roll it back completely.
            manager.close(page.id)
            host.releaseSurface(surface, page.id)
            restorePrevious(previous)
            return BrowserPageOperationResult("PAGE_CREATE_FAILED", false)
        }
        return BrowserPageOperationResult("OK", true, contextChanged = true)
    }

    /** Shows a tab; an evicted tab is restored on its original id first. */
    fun switchTo(pageId: String): BrowserPageOperationResult {
        val page = manager.page(pageId) ?: return BrowserPageOperationResult("PAGE_NOT_FOUND", false)
        if (manager.activePageId == pageId && page.content != null) {
            return BrowserPageOperationResult("OK", true)
        }
        val previousActiveId = manager.activePageId
        if (page.content != null) {
            // A live tab only needs to be shown; it does not consume a new surface slot.
            if (!host.activateTab(pageId, null)) {
                return BrowserPageOperationResult("PAGE_SWITCH_FAILED", false)
            }
            manager.switchTo(pageId)
            // The previous active tab is a background tab now and may give up its surface slot.
            reclaimActiveAfterSwitch(previousActiveId, pageId)
            return BrowserPageOperationResult("OK", true, contextChanged = true)
        }
        // The evicted tab needs a new surface. Reclaim a background one first; when no background
        // tab can be reclaimed the current active tab may give up its slot after the switch.
        if (!makeRoom(keepPageId = pageId)) {
            if (!canReclaimActiveAfterSwitch(previousActiveId, pageId)) {
                return BrowserPageOperationResult(PAGE_CAPACITY_BUSY, false)
            }
        }
        val restored = restoreSurface(page, page.url, previousActiveId)
        if (!restored) return BrowserPageOperationResult("PAGE_SWITCH_FAILED", false)
        // The shown tab owns the manager's active pointer.
        manager.switchTo(pageId)
        // The previous active tab is a background tab now and may give up its surface slot.
        reclaimActiveAfterSwitch(previousActiveId, pageId)
        return BrowserPageOperationResult("OK", true, contextChanged = true)
    }

    /** Closes a tab; closing the active tab restores and shows the successor. */
    fun close(pageId: String): BrowserPageOperationResult {
        if (manager.page(pageId) == null) return BrowserPageOperationResult("PAGE_NOT_FOUND", false)
        if (manager.size <= 1) return BrowserPageOperationResult("LAST_PAGE", false)
        val wasActive = manager.activePageId == pageId
        var successorId: String? = null
        var successorShown = false
        if (wasActive) {
            val successor = manager.lastExcept(pageId)
            if (successor != null) {
                successorId = successor.id
                if (successor.content == null) {
                    // Best effort: reclaim a background surface so the steady state stays within the
                    // budget. The closing tab frees its own slot, so a failure here must not abort
                    // the close: the successor reuses that slot and the momentary excess disappears
                    // when the closing tab is removed.
                    makeRoom(keepPageId = successor.id, releasingPageId = pageId)
                    if (!restoreSurface(successor, successor.url, pageId)) {
                        return BrowserPageOperationResult("PAGE_CLOSE_FAILED", false)
                    }
                    successorShown = true
                } else if (!host.activateTab(successor.id, null)) {
                    // The successor could not be shown (a capture still owns the surface). Nothing
                    // is removed yet: the page set and the window stay on the closing tab.
                    return BrowserPageOperationResult("PAGE_CLOSE_FAILED", false)
                }
            }
        }
        val closed = BrowserPageTransactions.close(manager, pageId, successorId) { host.prepareSurface(it) }
        if (closed == null) {
            // The close was refused. Undo the successor restore so no surface leaks and the live
            // count stays within the budget.
            if (successorShown) {
                rollbackRestore(successorId!!, pageId, shown = true)
                trimToCapacity()
            }
            return BrowserPageOperationResult("PAGE_CLOSE_FAILED", false)
        }
        val removed = closed.result.removed
        removed.content?.let { host.releaseSurface(it, removed.id) }
        protection.clear(removed.id)
        // The successor was shown before the removal, so no activation can fail here.
        // The closing tab freed its slot; bring the background tabs back into the budget.
        trimToCapacity()
        return BrowserPageOperationResult("OK", true, contextChanged = wasActive)
    }

    /**
     * Reclaims background surfaces until one more surface fits into the live budget.
     *
     * [keepPageId] is the tab that is about to be shown and keeps its surface.
     * [releasingPageId] is a tab whose slot is about to be freed (the tab being closed), so it
     * neither occupies the budget nor is a candidate.
     */
    fun makeRoom(keepPageId: String? = null, releasingPageId: String? = null): Boolean {
        while (occupiedLiveCount(releasingPageId) >= liveCapacity) {
            // The protection signals must reflect the live host state at this moment.
            refreshProtectionSignals()
            val candidates = manager.all.map { page ->
                BrowserEvictionCandidate(
                    pageId = page.id,
                    live = page.live,
                    lastUsed = page.lastUsed,
                    protected = page.id == keepPageId || page.id == releasingPageId ||
                        page.id == manager.activePageId ||
                        protection.isProtectedIgnoringActive(page.id),
                )
            }
            val target = BrowserPageEvictionPolicy.selectEvictionTarget(candidates) ?: return false
            val surface = manager.evict(target) ?: return false
            host.releaseSurface(surface, target)
        }
        return true
    }

    /**
     * Recomputes the protection signals from the host state. Called before every eviction decision
     * so a tab that something still references keeps its surface.
     */
    fun refreshProtection(
        pendingDialogPageIds: Set<String>,
        capturePageId: String?,
        probe: BrowserPageProtectionProbe,
    ) {
        refreshBrowserPageProtection(this, manager.all.map { it.id }, pendingDialogPageIds, capturePageId, probe)
    }

    /** True when the tab must keep its surface because something still refers to it. */
    fun isProtected(pageId: String): Boolean =
        protection.isProtectedIgnoringActive(pageId) || pageId == manager.activePageId

    fun updateProtection(pageId: String, signals: BrowserPageProtectionSignals) {
        protection.update(pageId, signals)
    }

    fun clearProtection(pageId: String) {
        protection.clear(pageId)
    }

    fun clearAllProtection() {
        protection.clearAll()
    }

    /**
     * Creates the surface of an evicted tab, shows it and reloads its last committed URL.
     *
     * The tab is activated before the URL is loaded, so the window shows the right address and
     * the document identity belongs to the restored document from the start. A failure at any
     * step rolls the restore back and leaves the page set unchanged.
     */
    private fun restoreSurface(
        page: BrowserPageManager.Page<T>,
        url: String,
        previousActiveId: String?,
    ): Boolean {
        val surface = runCatching { host.createSurface() }.getOrNull() ?: return false
        if (runCatching { host.installSurface(surface) }.isFailure) {
            host.releaseSurface(surface, page.id)
            return false
        }
        if (manager.restore(page.id, surface) == null) {
            host.releaseSurface(surface, page.id)
            return false
        }
        if (!host.activateTab(page.id, url)) {
            rollbackRestore(page.id, previousActiveId, shown = false)
            return false
        }
        // The window already shows the restored tab from here on.
        if (runCatching { host.loadRestoredUrl(surface, url) }.isFailure) {
            rollbackRestore(page.id, previousActiveId, shown = true)
            return false
        }
        return true
    }

    /** The live surfaces that occupy the budget; a released tab does not occupy one. */
    private fun occupiedLiveCount(releasingPageId: String?): Int =
        manager.all.count { it.live && it.id != releasingPageId }

    /**
     * True when the tab that is active now may give up its surface after the switch to
     * [targetPageId]. The active role itself never protects a tab; only a real reference does.
     */
    private fun canReclaimActiveAfterSwitch(previousActiveId: String?, targetPageId: String): Boolean {
        val pageId = previousActiveId ?: return false
        if (pageId == targetPageId) return false
        refreshProtectionSignals()
        return !protection.isProtectedIgnoringActive(pageId)
    }

    /** Reclaims the surface of the tab that was active before the switch. */
    private fun reclaimActiveAfterSwitch(previousActiveId: String?, targetPageId: String) {
        val pageId = previousActiveId ?: return
        if (pageId == targetPageId) return
        if (manager.liveCount <= liveCapacity) return
        refreshProtectionSignals()
        if (protection.isProtectedIgnoringActive(pageId)) return
        val surface = manager.evict(pageId) ?: return
        host.releaseSurface(surface, pageId)
    }

    /** Brings the background tabs back into the budget after a tab released its slot. */
    private fun trimToCapacity() {
        while (manager.liveCount > liveCapacity) {
            refreshProtectionSignals()
            val candidates = manager.all.map { page ->
                BrowserEvictionCandidate(
                    pageId = page.id,
                    live = page.live,
                    lastUsed = page.lastUsed,
                    protected = page.id == manager.activePageId ||
                        protection.isProtectedIgnoringActive(page.id),
                )
            }
            val target = BrowserPageEvictionPolicy.selectEvictionTarget(candidates) ?: return
            val surface = manager.evict(target) ?: return
            host.releaseSurface(surface, target)
        }
    }

    /** Undoes a restore: the tab keeps its metadata but owns no surface again. */
    /**
     * Undoes a restore: the tab keeps its metadata but owns no surface again. When the window
     * already showed the restored tab, the previous tab is shown again before its surface is
     * released, so the UI never keeps a destroyed surface.
     */
    private fun rollbackRestore(pageId: String, previousActiveId: String?, shown: Boolean) {
        if (shown && previousActiveId != null) {
            manager.switchTo(previousActiveId)
            // Show the previous tab again before its own surface is touched.
            runCatching { host.activateTab(previousActiveId, null) }
        }
        val surface = manager.evict(pageId) ?: return
        host.releaseSurface(surface, pageId)
    }

    private fun restorePrevious(previous: BrowserPageManager.Page<T>?) {
        val page = previous ?: return
        if (page.content == null) return
        manager.switchTo(page.id)
        runCatching { host.activateTab(page.id, null) }
    }

    companion object {
        /** The live-surface budget was exhausted and no background tab could be reclaimed. */
        const val PAGE_CAPACITY_BUSY = "PAGE_CAPACITY_BUSY"

        const val MAX_PAGE_TITLE_CHARS = 256
    }
}
