package com.dshbox.browser.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * A document-start script that joins while a document is already loaded is not injected into the
 * next plain reload of that document, so such a surface has to navigate instead. The decision
 * follows the document generation: a same-document change keeps the document, a real navigation
 * starts a new one, and a surface without a document keeps the ordinary reload.
 */
class BrowserViewportReloadPolicyTest {
    private val policy = BrowserViewportReloadPolicy<String>()

    @Test
    fun aScriptThatJoinedWhileADocumentWasLoadedNeedsANavigation() {
        policy.onDocumentStarted("surface")
        policy.markAdded("surface")
        assertEquals("https://example.test/page", policy.navigationFor("surface", "https://example.test/page"))
    }

    @Test
    fun aSurfaceWithoutADocumentKeepsThePlainReload() {
        policy.markAdded("surface")
        assertNull(policy.navigationFor("surface", "https://example.test/page"))
    }

    @Test
    fun aRemovedScriptKeepsThePlainReload() {
        policy.onDocumentStarted("surface")
        policy.markAdded("surface")
        policy.markRemoved("surface")
        assertNull(policy.navigationFor("surface", "https://example.test/page"))
    }

    @Test
    fun aSameDocumentUrlChangeKeepsThePendingNavigation() {
        policy.onDocumentStarted("surface")
        policy.markAdded("surface")
        // A history API call changes the URL without starting a new document, so the pending
        // navigation must survive and use the new URL.
        assertEquals("https://example.test/spa", policy.navigationFor("surface", "https://example.test/spa"))
    }

    @Test
    fun aNewDocumentClearsThePendingNavigation() {
        policy.onDocumentStarted("surface")
        policy.markAdded("surface")
        // The new document already runs with the script, so its reload is a plain reload.
        policy.onDocumentStarted("surface")
        assertNull(policy.navigationFor("surface", "https://example.test/page"))
    }

    @Test
    fun anEmptyOrBlankUrlNeedsNoNavigation() {
        policy.onDocumentStarted("surface")
        policy.markAdded("surface")
        assertNull(policy.navigationFor("surface", null))
        assertNull(policy.navigationFor("surface", ""))
        assertNull(policy.navigationFor("surface", "   "))
    }

    @Test
    fun anAboutBlankUrlNeedsNoNavigation() {
        policy.onDocumentStarted("surface")
        policy.markAdded("surface")
        assertNull(policy.navigationFor("surface", "about:blank"))
    }

    @Test
    fun anEmptyUrlKeepsThePendingNavigation() {
        policy.onDocumentStarted("surface")
        policy.markAdded("surface")
        // Nothing to navigate to yet: the pending state stays, so a later reload still forces a
        // navigation instead of silently dropping the script.
        assertNull(policy.navigationFor("surface", ""))
        assertEquals("https://example.test/page", policy.navigationFor("surface", "https://example.test/page"))
    }

    @Test
    fun theForcedNavigationIsOnlyNeededOnce() {
        policy.onDocumentStarted("surface")
        policy.markAdded("surface")
        assertEquals("https://example.test/page", policy.navigationFor("surface", "https://example.test/page"))
        assertNull(policy.navigationFor("surface", "https://example.test/page"))
    }

    @Test
    fun aReleasedSurfaceHasNoPendingNavigation() {
        policy.onDocumentStarted("surface")
        policy.markAdded("surface")
        policy.release("surface")
        assertNull(policy.navigationFor("surface", "https://example.test/page"))
    }

    @Test
    fun aReleasedSurfaceStartsOverWithoutADocument() {
        policy.release("surface")
        // A released surface has no current document, so a script added after release must not
        // force a navigation.
        policy.markAdded("surface")
        assertNull(policy.navigationFor("surface", "https://example.test/page"))
    }

    @Test
    fun theSurfacesAreTrackedByIdentityNotByEquality() {
        policy.onDocumentStarted("surface")
        policy.markAdded("surface")
        // A different surface with an equal URL must not inherit the pending navigation.
        val other = String(charArrayOf('s', 'u', 'r', 'f', 'a', 'c', 'e'))
        assertEquals("surface", other)
        assertNull(policy.navigationFor(other, "https://example.test/page"))
    }

    @Test
    fun theForcedNavigationDropsTheFragment() {
        policy.onDocumentStarted("surface")
        policy.markAdded("surface")
        // A fragment only addresses a place inside the document, so a navigation that keeps it
        // would not create a new document.
        assertEquals(
            "https://example.test/page?q=1",
            policy.navigationFor("surface", "https://example.test/page?q=1#part"),
        )
    }

    @Test
    fun theForcedNavigationKeepsAUrlWithoutAFragment() {
        policy.onDocumentStarted("surface")
        policy.markAdded("surface")
        assertEquals(
            "https://example.test/page?q=1",
            policy.navigationFor("surface", "https://example.test/page?q=1"),
        )
    }
}
