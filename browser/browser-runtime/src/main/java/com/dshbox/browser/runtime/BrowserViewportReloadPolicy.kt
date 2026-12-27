package com.dshbox.browser.runtime

import java.util.IdentityHashMap

/**
 * Decides when a reload has to become a new navigation.
 *
 * A document-start script that joins while a document is already loaded is not injected into the
 * next plain reload of that document: the engine re-runs the document with the scripts it knew
 * when the document was created. Such a surface therefore has to navigate to its URL, which
 * creates a new document that does run the script.
 *
 * The decision follows the document generation, never the URL: a same-document change (a history
 * API call, a fragment, a redirect inside the page) keeps the same document, and a real
 * navigation starts a new one. A script that joins before the first navigation of a surface
 * needs no forced navigation, because that navigation already runs the script.
 *
 * A removed script is dropped from the document's script list right away, so the removal never
 * needs a forced navigation.
 */
internal class BrowserViewportReloadPolicy<K : Any> {
    /** Surfaces that have already started a document; a script added later is not in the current document. */
    private val withDocument = java.util.Collections.newSetFromMap(IdentityHashMap<K, Boolean>())

    /** Surfaces whose script joined after their current document was created. */
    private val pending = java.util.Collections.newSetFromMap(IdentityHashMap<K, Boolean>())

    /**
     * Records that a new document started on the surface. The new document runs with the scripts
     * the currently registered scripts, clearing any pending forced navigation.
     */
    fun onDocumentStarted(key: K) {
        withDocument.add(key)
        pending.remove(key)
    }

    /**
     * Records that the script was added. Only a surface that already started a document needs a
     * forced navigation; a surface without a document runs its first navigation with the script
     * from the start, so its reload stays a plain reload.
     */
    fun markAdded(key: K) {
        if (!withDocument.contains(key)) return
        pending.add(key)
    }

    /** Records that the script was removed: the next reload of the document runs without it. */
    fun markRemoved(key: K) {
        pending.remove(key)
    }

    /** Drops the state of a surface that is gone. */
    fun release(key: K) {
        pending.remove(key)
        withDocument.remove(key)
    }

    /**
     * The URL the surface has to navigate to, or null when a plain reload is enough.
     *
     * The current URL is used, never a remembered one: the page may have changed its own URL
     * without starting a new document, and the user must see the page they are looking at. The
     * fragment is dropped, because a navigation that keeps it would not create a new document.
     */
    fun navigationFor(key: K, currentUrl: String?): String? {
        if (!pending.contains(key)) return null
        val current = currentUrl?.takeIf { it.isNotBlank() && it != ABOUT_BLANK } ?: return null
        // The forced navigation is consumed: the new document runs the script from the start.
        pending.remove(key)
        return withoutFragment(current)
    }

    /** Drops the fragment of a URL: a navigation without it creates a new document. */
    private fun withoutFragment(url: String): String {
        val hash = url.indexOf('#')
        return if (hash < 0) url else url.substring(0, hash)
    }

    private companion object {
        const val ABOUT_BLANK = "about:blank"
    }
}
