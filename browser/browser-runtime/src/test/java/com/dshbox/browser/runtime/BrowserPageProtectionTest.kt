package com.dshbox.browser.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserPageProtectionTest {
    @Test
    fun anUnreferencedTabIsNotProtected() {
        assertFalse(BrowserPageProtectionSignals().protectedIgnoringActive)
    }

    @Test
    fun everyReferenceSourceProtectsTheTab() {
        assertTrue(BrowserPageProtectionSignals(observed = true).protectedIgnoringActive)
        assertTrue(BrowserPageProtectionSignals(eventSubscribed = true).protectedIgnoringActive)
        assertTrue(BrowserPageProtectionSignals(uploadBound = true).protectedIgnoringActive)
        assertTrue(BrowserPageProtectionSignals(dialogPending = true).protectedIgnoringActive)
        assertTrue(BrowserPageProtectionSignals(chooserPending = true).protectedIgnoringActive)
        assertTrue(BrowserPageProtectionSignals(captureActive = true).protectedIgnoringActive)
        assertTrue(BrowserPageProtectionSignals(referenced = true).protectedIgnoringActive)
    }

    @Test
    fun theAggregatorTracksAndClearsProtectedTabs() {
        val protection = BrowserPageProtection()
        protection.update("pg-a", BrowserPageProtectionSignals(eventSubscribed = true))
        protection.update("pg-b", BrowserPageProtectionSignals())

        assertTrue(protection.isProtectedIgnoringActive("pg-a"))
        assertFalse(protection.isProtectedIgnoringActive("pg-b"))
        assertEquals(setOf("pg-a"), protection.protectedPageIds())

        protection.clear("pg-a")

        assertFalse(protection.isProtectedIgnoringActive("pg-a"))
        assertTrue(protection.protectedPageIds().isEmpty())
    }

    @Test
    fun theAggregatorClearsEverySignalAtOnce() {
        val protection = BrowserPageProtection()
        protection.update("pg-a", BrowserPageProtectionSignals(observed = true))
        protection.update("pg-b", BrowserPageProtectionSignals(uploadBound = true))

        protection.clearAll()

        assertTrue(protection.protectedPageIds().isEmpty())
    }

    @Test
    fun anObservedTabIsProtectedWithoutAnEventSubscription() {
        val protection = BrowserPageProtection()
        protection.update("pg-observed", BrowserPageProtectionSignals(observed = true))
        protection.update("pg-subscribed", BrowserPageProtectionSignals(eventSubscribed = true))

        assertTrue(protection.isProtectedIgnoringActive("pg-observed"))
        assertTrue(protection.isProtectedIgnoringActive("pg-subscribed"))
        assertEquals(setOf("pg-observed", "pg-subscribed"), protection.protectedPageIds())
    }

    @Test
    fun theRefreshAppliesTheObservedAndEventSignalsIndependently() {
        val controller = BrowserPageSetController(BrowserPageManager<String>())
        val observed = "pg-observed"
        val subscribed = "pg-subscribed"
        val free = "pg-free"

        refreshBrowserPageProtection(
            controller = controller,
            pageIds = listOf(observed, subscribed, free),
            pendingDialogPageIds = emptySet(),
            capturePageId = null,
            probe = object : BrowserPageProtectionProbe {
                override fun hasEventSubscription(pageId: String): Boolean = pageId == subscribed
                override fun isObserved(pageId: String): Boolean = pageId == observed
                override fun hasUploadBinding(pageId: String): Boolean = false
            },
        )

        assertTrue(controller.isProtected(observed))
        assertTrue(controller.isProtected(subscribed))
        assertFalse(controller.isProtected(free))
    }

    @Test
    fun theGatewayAndTheActivityRefreshProduceTheSameProtection() {
        // Both hosts feed the same shared refresh with the same probe answers, so the mounted and
        // the background layer protect exactly the same tabs.
        val pageIds = listOf("pg-observed", "pg-subscribed", "pg-free")
        val probe = object : BrowserPageProtectionProbe {
            override fun hasEventSubscription(pageId: String): Boolean = pageId == "pg-subscribed"
            override fun isObserved(pageId: String): Boolean = pageId == "pg-observed"
            override fun hasUploadBinding(pageId: String): Boolean = false
        }
        val gatewayController = BrowserPageSetController(BrowserPageManager<String>())
        val activityController = BrowserPageSetController(BrowserPageManager<String>())

        refreshBrowserPageProtection(
            controller = gatewayController,
            pageIds = pageIds,
            pendingDialogPageIds = emptySet(),
            capturePageId = null,
            probe = probe,
        )
        refreshBrowserPageProtection(
            controller = activityController,
            pageIds = pageIds,
            pendingDialogPageIds = emptySet(),
            capturePageId = null,
            probe = probe,
        )

        pageIds.forEach { pageId ->
            assertEquals(gatewayController.isProtected(pageId), activityController.isProtected(pageId))
        }
    }
}
