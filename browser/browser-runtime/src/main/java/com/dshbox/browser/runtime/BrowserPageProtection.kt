package com.dshbox.browser.runtime

/**
 * The visible state that makes one tab ineligible for surface reclamation. Each flag names a live
 * reference that would break if the tab lost its WebView.
 */
internal data class BrowserPageProtectionSignals(
    /** An AI task is bound to or observing this tab. */
    val observed: Boolean = false,
    /** An armed or bound browser event subscription targets this tab. */
    val eventSubscribed: Boolean = false,
    /** A live upload grant, activation or chooser references this tab. */
    val uploadBound: Boolean = false,
    /** A JavaScript dialog is pending on this tab. */
    val dialogPending: Boolean = false,
    /** A file chooser is pending on this tab. */
    val chooserPending: Boolean = false,
    /** A screenshot or background capture currently holds this tab. */
    val captureActive: Boolean = false,
    /** Any other page-level binding still references this tab. */
    val referenced: Boolean = false,
) {
    /** True when the tab must keep its surface, ignoring whether it is the active tab. */
    val protectedIgnoringActive: Boolean
        get() = observed || eventSubscribed || uploadBound || dialogPending ||
            chooserPending || captureActive || referenced
}

/**
 * Aggregates the protection signals of the page set. The gateway and the activity both feed this
 * object, so a tab is reclaimed only when no layer still refers to it.
 */
internal class BrowserPageProtection {
    private val signals = LinkedHashMap<String, BrowserPageProtectionSignals>()

    @Synchronized
    fun update(pageId: String, signals: BrowserPageProtectionSignals) {
        this.signals[pageId] = signals
    }

    @Synchronized
    fun clear(pageId: String) {
        signals.remove(pageId)
    }

    @Synchronized
    fun clearAll() {
        signals.clear()
    }

    /** True when the page id must keep its surface, ignoring the active-tab role. */
    @Synchronized
    fun isProtectedIgnoringActive(pageId: String): Boolean =
        signals[pageId]?.protectedIgnoringActive == true

    /** Every page id that carries at least one protection signal. */
    @Synchronized
    fun protectedPageIds(): Set<String> = signals
        .filterValues { it.protectedIgnoringActive }
        .keys
        .toSet()
}

/** The per-page probes a host answers to compute the protection signals of the page set. */
internal interface BrowserPageProtectionProbe {
    /** True when a browser event subscription still targets the page. */
    fun hasEventSubscription(pageId: String): Boolean

    /** True when a live AI task or observation still refers to the page. */
    fun isObserved(pageId: String): Boolean

    /** True when an upload grant, activation or chooser still references the page. */
    fun hasUploadBinding(pageId: String): Boolean
}

/**
 * Recomputes the protection signals of every tab from the visible host state. The gateway and the
 * activity call this before every eviction decision, so a tab is never reclaimed while something
 * still refers to it.
 */
internal fun refreshBrowserPageProtection(
    controller: BrowserPageSetController<*>,
    pageIds: List<String>,
    pendingDialogPageIds: Set<String>,
    capturePageId: String?,
    probe: BrowserPageProtectionProbe,
) {
    controller.clearAllProtection()
    pageIds.forEach { pageId ->
        controller.updateProtection(pageId, BrowserPageProtectionSignals(
            observed = probe.isObserved(pageId),
            eventSubscribed = probe.hasEventSubscription(pageId),
            uploadBound = probe.hasUploadBinding(pageId),
            dialogPending = pageId in pendingDialogPageIds,
            captureActive = pageId == capturePageId,
        ))
    }
}
