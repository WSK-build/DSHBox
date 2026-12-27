package com.dshbox.browser.runtime

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The shared page-set controller drives both the mounted window and the background session, so
 * these tests pin the tab list, the live-surface budget, the eviction order and the restore path.
 */
class BrowserPageSetControllerTest {
    /** A stand-in surface: the controller only needs identity and a load marker. */
    private class Surface(val name: String) {
        var loadedUrl: String? = null
    }

    private class Fixture(liveCapacity: Int = 4) {
        val manager = BrowserPageManager<Surface>()
        val controller = BrowserPageSetController(manager, BrowserPageProtection(), liveCapacity)
        val released = mutableListOf<String>()
        val activated = mutableListOf<String>()
        /** The restored URL each activation was asked to show, in activation order. */
        val activatedWithUrl = mutableListOf<String?>()
        var activationRefused = false
        var prepareRefused = false
        var creationFails = false
        var installFails = false
        var loadFails = false
        /** Records the order of the activation and load steps. */
        var onActivate: (() -> Unit)? = null
        var onLoad: (() -> Unit)? = null
        var onRelease: (() -> Unit)? = null

        init {
            controller.bindHost(object : BrowserPageSetController.Host<Surface> {
                override fun createSurface(): Surface {
                    if (creationFails) error("no surface")
                    return Surface("surface-${released.size + activated.size + manager.size}")
                }

                override fun installSurface(surface: Surface) {
                    if (installFails) error("install failed")
                }

                override fun prepareSurface(surface: Surface): Boolean {
                    if (prepareRefused) return false
                    return true
                }

                override fun releaseSurface(surface: Surface, pageId: String) {
                    released.add(surface.name)
                    onRelease?.invoke()
                }

                override fun activateTab(pageId: String, restoredUrl: String?): Boolean {
                    if (activationRefused) return false
                    activated.add(pageId)
                    activatedWithUrl.add(restoredUrl)
                    onActivate?.invoke()
                    return true
                }

                override fun loadInitialUrl(surface: Surface, url: String?) {
                    if (loadFails) error("load failed")
                    surface.loadedUrl = url ?: "about:blank"
                    onLoad?.invoke()
                }

                override fun loadRestoredUrl(surface: Surface, url: String) {
                    if (loadFails) error("load failed")
                    surface.loadedUrl = url
                    onLoad?.invoke()
                }
            })
        }

        fun addTab(name: String): BrowserPageManager.Page<Surface> =
            requireNotNull(manager.add(Surface(name), name, "https://$name.test/"))

        /**
         * Evicts a background tab. The active tab is never evicted, so another tab is made active
         * first when the requested tab is the active one.
         */
        fun evictBackground(
            page: BrowserPageManager.Page<Surface>,
            keepActive: BrowserPageManager.Page<Surface>? = null,
        ) {
            if (manager.activePageId == page.id) {
                val other = keepActive ?: manager.all.firstOrNull { it.id != page.id && it.live }
                if (other == null) return
                manager.switchTo(other.id)
            }
            manager.evict(page.id)
        }
    }

    @Test
    fun listReportsEveryTabWithTheSharedCeiling() {
        val fixture = Fixture()
        fixture.addTab("a")
        fixture.addTab("b")

        val data = fixture.controller.listData()

        assertEquals(BrowserPageManager.MAX_PAGES, data.getInt("limit"))
        assertEquals(32, data.getInt("limit"))
        assertEquals(2, data.getJSONArray("pages").length())
        assertEquals(fixture.manager.activePageId, data.getString("activePageId"))
    }

    @Test
    fun theListResultIsSharedByBothCommandPaths() {
        val fixture = Fixture()
        fixture.addTab("a")

        val result = fixture.controller.listResult()

        // The mounted and the background path return this result, so the code, the executed flag
        // and the payload can never drift apart.
        assertEquals("OK", result.code)
        assertEquals(true, result.executed)
        assertEquals(fixture.controller.listData().toString(), result.data.toString())
    }

    @Test
    fun listKeepsAnEvictedTabWithItsIdTitleAndUrl() {
        val fixture = Fixture()
        val page = fixture.addTab("a")
        fixture.evictBackground(page)

        val data = fixture.controller.listData()
        val entry = data.getJSONArray("pages").getJSONObject(0)

        assertEquals(page.id, entry.getString("pageId"))
        assertEquals("a", entry.getString("title"))
        assertEquals("https://a.test/", entry.getString("url"))
    }

    @Test
    fun newCreatesActivatesAndLoadsTheTab() {
        val fixture = Fixture()

        val outcome = fixture.controller.new("https://example.test/")

        assertEquals("OK", outcome.code)
        assertTrue(outcome.executed)
        assertTrue(outcome.contextChanged)
        assertEquals(1, fixture.manager.size)
        assertEquals(1, fixture.activated.size)
        assertEquals("https://example.test/", fixture.manager.all.first().content?.loadedUrl)
    }

    @Test
    fun newFailsWhenTheTabCeilingIsReached() {
        val fixture = Fixture()
        repeat(BrowserPageManager.MAX_PAGES) { fixture.manager.add(Surface("s$it")) }

        val outcome = fixture.controller.new(null)

        assertEquals("PAGE_LIMIT", outcome.code)
        assertFalse(outcome.executed)
        assertEquals(BrowserPageManager.MAX_PAGES, fixture.manager.size)
    }

    @Test
    fun newReclaimsTheLeastRecentlyUsedBackgroundSurfaceWhenTheLiveBudgetIsFull() {
        val fixture = Fixture(liveCapacity = 2)
        val first = fixture.addTab("a")
        val second = fixture.addTab("b")
        // The first tab is the least recently used one.
        fixture.manager.switchTo(second.id)

        val outcome = fixture.controller.new(null)

        assertEquals("OK", outcome.code)
        assertEquals(3, fixture.manager.size)
        assertEquals(2, fixture.manager.liveCount)
        assertNull(first.content)
        assertEquals(listOf("a"), fixture.released)
    }

    @Test
    fun newReclaimsABackgroundTabAndNeverTheActiveOne() {
        val fixture = Fixture(liveCapacity = 2)
        val active = fixture.addTab("a")
        val background = fixture.addTab("b")
        fixture.manager.switchTo(active.id)

        val outcome = fixture.controller.new(null)

        assertEquals("OK", outcome.code)
        assertNotNull(active.content)
        assertNull(background.content)
    }

    @Test
    fun newFailsWhenOnlyTheActiveTabIsLeftAndTheBudgetIsFull() {
        val fixture = Fixture(liveCapacity = 1)
        val active = fixture.addTab("a")
        fixture.manager.switchTo(active.id)

        val outcome = fixture.controller.new(null)

        // The active tab is never reclaimed, so there is no room for another surface.
        assertEquals(BrowserPageSetController.PAGE_CAPACITY_BUSY, outcome.code)
        assertNotNull(active.content)
    }

    @Test
    fun newFailsWithACapacityCodeWhenNoBackgroundTabCanBeReclaimed() {
        val fixture = Fixture(liveCapacity = 1)
        val active = fixture.addTab("a")
        fixture.manager.switchTo(active.id)
        // Every other live tab is protected, so nothing can be reclaimed.
        fixture.controller.updateProtection(active.id, BrowserPageProtectionSignals(observed = true))

        val outcome = fixture.controller.new(null)

        assertEquals(BrowserPageSetController.PAGE_CAPACITY_BUSY, outcome.code)
        assertFalse(outcome.executed)
        assertEquals(1, fixture.manager.size)
    }

    @Test
    fun switchRestoresAnEvictedTabOnItsOriginalIdAndLoadsItsLastUrl() {
        val fixture = Fixture()
        val page = fixture.addTab("a")
        val keeper = fixture.addTab("b")
        val pageId = page.id
        val lastUrl = page.url
        fixture.evictBackground(page, keeper)

        val outcome = fixture.controller.switchTo(pageId)

        assertEquals("OK", outcome.code)
        assertTrue(outcome.contextChanged)
        assertEquals(pageId, fixture.manager.activePageId)
        assertNotNull(page.content)
        assertEquals(lastUrl, page.content?.loadedUrl)
        // The restored tab is shown with its last committed URL, not with an empty one.
        assertEquals(lastUrl, fixture.activatedWithUrl.last())
    }

    @Test
    fun switchRefusesAnUnknownTab() {
        val fixture = Fixture()

        val outcome = fixture.controller.switchTo("pg-does-not-exist")

        assertEquals("PAGE_NOT_FOUND", outcome.code)
        assertFalse(outcome.executed)
    }

    @Test
    fun switchRollsBackTheRestoreWhenTheWindowRefusesTheActivation() {
        val fixture = Fixture()
        val page = fixture.addTab("a")
        val keeper = fixture.addTab("b")
        val pageId = page.id
        fixture.evictBackground(page, keeper)
        fixture.activationRefused = true

        val outcome = fixture.controller.switchTo(pageId)

        assertEquals("PAGE_SWITCH_FAILED", outcome.code)
        assertFalse(outcome.executed)
        // The tab keeps its metadata but owns no surface again.
        assertEquals(2, fixture.manager.size)
        assertNull(fixture.manager.page(pageId)?.content)
        assertEquals(1, fixture.released.size)
        // The previously active tab is visible again.
        assertEquals(keeper.id, fixture.manager.activePageId)
    }

    @Test
    fun closeRemovesTheTabAndItsSurface() {
        val fixture = Fixture()
        val page = fixture.addTab("a")
        fixture.addTab("b")

        val outcome = fixture.controller.close(page.id)

        assertEquals("OK", outcome.code)
        assertEquals(1, fixture.manager.size)
        assertEquals(1, fixture.released.size)
    }

    @Test
    fun closeRefusesTheLastTab() {
        val fixture = Fixture()
        val page = fixture.addTab("a")

        val outcome = fixture.controller.close(page.id)

        assertEquals("LAST_PAGE", outcome.code)
        assertFalse(outcome.executed)
        assertEquals(1, fixture.manager.size)
    }

    @Test
    fun closingAnEvictedTabNeedsNoSurfaceDisposal() {
        val fixture = Fixture()
        val page = fixture.addTab("a")
        fixture.addTab("b")
        fixture.evictBackground(page)

        val outcome = fixture.controller.close(page.id)

        assertEquals("OK", outcome.code)
        assertEquals(1, fixture.manager.size)
        assertTrue(fixture.released.isEmpty())
    }

    @Test
    fun closingTheActiveTabRestoresAndShowsTheEvictedSuccessor() {
        val fixture = Fixture()
        val first = fixture.addTab("a")
        val second = fixture.addTab("b")
        fixture.evictBackground(second)
        fixture.manager.switchTo(first.id)

        val outcome = fixture.controller.close(first.id)

        assertEquals("OK", outcome.code)
        assertTrue(outcome.contextChanged)
        assertEquals(second.id, fixture.manager.activePageId)
        assertNotNull(second.content)
    }

    @Test
    fun closeRefusesAnUnknownTab() {
        val fixture = Fixture()
        fixture.addTab("a")

        val outcome = fixture.controller.close("pg-does-not-exist")

        assertEquals("PAGE_NOT_FOUND", outcome.code)
        assertFalse(outcome.executed)
    }

    @Test
    fun aProtectedTabIsNeverReclaimed() {
        val fixture = Fixture(liveCapacity = 1)
        val active = fixture.addTab("a")
        val background = fixture.addTab("b")
        fixture.manager.switchTo(active.id)
        fixture.controller.updateProtection(background.id, BrowserPageProtectionSignals(eventSubscribed = true))

        val outcome = fixture.controller.new(null)

        assertEquals(BrowserPageSetController.PAGE_CAPACITY_BUSY, outcome.code)
        assertNotNull(background.content)
        assertNotNull(active.content)
    }

    @Test
    fun anObservedTabIsNeverReclaimed() {
        val fixture = Fixture(liveCapacity = 1)
        val active = fixture.addTab("a")
        val background = fixture.addTab("b")
        fixture.manager.switchTo(active.id)
        // An AI task still observes the background tab.
        fixture.controller.updateProtection(background.id, BrowserPageProtectionSignals(observed = true))

        val outcome = fixture.controller.new(null)

        assertEquals(BrowserPageSetController.PAGE_CAPACITY_BUSY, outcome.code)
        assertNotNull(background.content)
        assertNotNull(active.content)
    }

    @Test
    fun theProtectionSignalsAreRefreshedBeforeEveryEvictionDecision() {
        val fixture = Fixture(liveCapacity = 1)
        val active = fixture.addTab("a")
        val background = fixture.addTab("b")
        fixture.manager.switchTo(active.id)
        // The host reports the background tab as protected at eviction time.
        fixture.controller.refreshProtectionSignals = {
            fixture.controller.updateProtection(background.id, BrowserPageProtectionSignals(uploadBound = true))
        }

        val outcome = fixture.controller.new(null)

        assertEquals(BrowserPageSetController.PAGE_CAPACITY_BUSY, outcome.code)
        assertNotNull(background.content)
    }

    @Test
    fun theListPayloadUsesTheSharedSafeUrlHelper() {
        val fixture = Fixture()
        fixture.manager.add(Surface("a"), "A", "https://example.test/path?token=secret")

        val data = fixture.controller.listData()
        val entry = data.getJSONArray("pages").getJSONObject(0)

        assertEquals("https://example.test/", entry.getString("url"))
    }

    @Test
    fun switchingATabKeepsTheListOrderAndMarksExactlyOneActiveTab() {
        val fixture = Fixture()
        val first = fixture.addTab("a")
        val second = fixture.addTab("b")
        val third = fixture.addTab("c")

        fixture.controller.switchTo(first.id)

        val data = fixture.controller.listData()
        val pages = data.getJSONArray("pages")
        // Switching a tab never reorders the list.
        assertEquals(
            listOf(first.id, second.id, third.id),
            (0..2).map { pages.getJSONObject(it).getString("pageId") },
        )
        var activeCount = 0
        (0..2).forEach { if (pages.getJSONObject(it).getBoolean("active")) activeCount++ }
        assertEquals(1, activeCount)
        assertEquals(first.id, data.getString("activePageId"))
    }

    @Test
    fun aRestoredTabStaysAtItsPositionInTheList() {
        val fixture = Fixture()
        val first = fixture.addTab("a")
        val second = fixture.addTab("b")
        fixture.evictBackground(first)

        fixture.controller.switchTo(first.id)

        val pages = fixture.controller.listData().getJSONArray("pages")
        assertEquals(first.id, pages.getJSONObject(0).getString("pageId"))
        assertEquals(second.id, pages.getJSONObject(1).getString("pageId"))
    }

    @Test
    fun closingTheActiveTabReloadsTheRestoredSuccessorUrl() {
        val fixture = Fixture()
        val first = fixture.addTab("a")
        val second = fixture.addTab("b")
        fixture.evictBackground(second)
        fixture.manager.switchTo(first.id)

        val outcome = fixture.controller.close(first.id)

        assertEquals("OK", outcome.code)
        assertTrue(outcome.executed)
        assertNotNull(second.content)
        // The restored successor must not stay on a blank page.
        assertEquals("https://b.test/", second.content?.loadedUrl)
    }

    @Test
    fun closingTheActiveTabSucceedsWhenTheBudgetIsOneAndEveryOtherTabIsProtected() {
        val fixture = Fixture(liveCapacity = 1)
        val active = fixture.addTab("a")
        val successor = fixture.addTab("b")
        // The background tab is protected, but the closing tab frees its own slot.
        fixture.controller.updateProtection(successor.id, BrowserPageProtectionSignals(uploadBound = true))
        fixture.evictBackground(successor)
        fixture.manager.switchTo(active.id)

        val outcome = fixture.controller.close(active.id)

        assertEquals("OK", outcome.code)
        assertTrue(outcome.executed)
        assertEquals(1, fixture.manager.size)
        assertNotNull(successor.content)
        assertEquals("https://b.test/", successor.content?.loadedUrl)
        assertEquals(successor.id, fixture.manager.activePageId)
    }

    @Test
    fun closingTheActiveTabReleasesTheClosedSurfaceEvenWhenTheSuccessorIsRestored() {
        val fixture = Fixture(liveCapacity = 1)
        val active = fixture.addTab("a")
        val successor = fixture.addTab("b")
        fixture.evictBackground(successor)
        fixture.manager.switchTo(active.id)

        val outcome = fixture.controller.close(active.id)

        assertTrue(outcome.executed)
        // The closed surface is released, the restored successor stays alive.
        assertEquals(1, fixture.released.size)
        assertEquals(1, fixture.manager.liveCount)
    }

    @Test
    fun closingTheActiveTabFailsCleanlyWhenTheSuccessorCannotBeRestored() {
        val fixture = Fixture(liveCapacity = 1)
        val active = fixture.addTab("a")
        val successor = fixture.addTab("b")
        fixture.evictBackground(successor)
        fixture.manager.switchTo(active.id)
        fixture.loadFails = true

        val outcome = fixture.controller.close(active.id)

        assertEquals("PAGE_CLOSE_FAILED", outcome.code)
        assertFalse(outcome.executed)
        // The failed close left the page set unchanged and leaked no surface.
        assertEquals(2, fixture.manager.size)
        assertNull(fixture.manager.page(successor.id)?.content)
        assertEquals(active.id, fixture.manager.activePageId)
        assertEquals(1, fixture.released.size)
    }

    @Test
    fun switchingToAnEvictedTabReclaimsTheOldActiveTabWhenTheBudgetIsFull() {
        val fixture = Fixture(liveCapacity = 1)
        val active = fixture.addTab("a")
        val target = fixture.addTab("b")
        fixture.evictBackground(target)
        fixture.manager.switchTo(active.id)

        val outcome = fixture.controller.switchTo(target.id)

        assertEquals("OK", outcome.code)
        assertTrue(outcome.executed)
        assertEquals(target.id, fixture.manager.activePageId)
        assertNotNull(target.content)
        assertEquals("https://b.test/", target.content?.loadedUrl)
        // The old active tab gave up its surface so the budget is respected.
        assertNull(active.content)
        assertEquals(1, fixture.manager.liveCount)
    }

    @Test
    fun switchingToAnEvictedTabFailsWhenTheOldActiveTabIsProtected() {
        val fixture = Fixture(liveCapacity = 1)
        val active = fixture.addTab("a")
        val target = fixture.addTab("b")
        fixture.evictBackground(target)
        fixture.manager.switchTo(active.id)
        fixture.controller.updateProtection(active.id, BrowserPageProtectionSignals(eventSubscribed = true))

        val outcome = fixture.controller.switchTo(target.id)

        assertEquals(BrowserPageSetController.PAGE_CAPACITY_BUSY, outcome.code)
        assertFalse(outcome.executed)
        // The failed switch left the page set untouched.
        assertEquals(active.id, fixture.manager.activePageId)
        assertNotNull(active.content)
        assertNull(target.content)
        assertEquals(1, fixture.manager.liveCount)
    }

    @Test
    fun newFailsAndRollsBackWhenTheSurfaceCannotBeInstalled() {
        val fixture = Fixture()
        fixture.addTab("a")
        fixture.installFails = true

        val outcome = fixture.controller.new(null)

        assertEquals("PAGE_CREATE_FAILED", outcome.code)
        assertFalse(outcome.executed)
        // The half-initialized tab is gone and no surface was leaked.
        assertEquals(1, fixture.manager.size)
        assertEquals(1, fixture.manager.liveCount)
        assertEquals(1, fixture.released.size)
    }

    @Test
    fun aFailedInstallKeepsThePreviousTabActiveAndAlive() {
        val fixture = Fixture()
        val previous = fixture.addTab("a")
        fixture.addTab("b")
        fixture.manager.switchTo(previous.id)
        fixture.installFails = true

        val outcome = fixture.controller.new(null)

        assertEquals("PAGE_CREATE_FAILED", outcome.code)
        assertFalse(outcome.executed)
        // The window still shows the previous tab, so the active pointer must follow it back.
        assertEquals(previous.id, fixture.manager.activePageId)
        assertNotNull(previous.content)
        assertEquals(2, fixture.manager.size)
        assertEquals(2, fixture.manager.liveCount)
    }

    @Test
    fun newFailsAndRollsBackWhenTheInitialUrlCannotBeLoaded() {
        val fixture = Fixture()
        fixture.addTab("a")
        fixture.loadFails = true

        val outcome = fixture.controller.new(null)

        assertEquals("PAGE_CREATE_FAILED", outcome.code)
        assertFalse(outcome.executed)
        assertEquals(1, fixture.manager.size)
        assertEquals(1, fixture.manager.liveCount)
        assertEquals(1, fixture.released.size)
        // The previous tab is visible again.
        assertEquals(fixture.manager.all.first().id, fixture.manager.activePageId)
    }

    @Test
    fun switchingToAnEvictedTabFailsAndRollsBackWhenTheUrlCannotBeLoaded() {
        val fixture = Fixture()
        val active = fixture.addTab("a")
        val target = fixture.addTab("b")
        fixture.evictBackground(target)
        fixture.manager.switchTo(active.id)
        fixture.loadFails = true

        val outcome = fixture.controller.switchTo(target.id)

        assertEquals("PAGE_SWITCH_FAILED", outcome.code)
        assertFalse(outcome.executed)
        assertNull(target.content)
        assertEquals(active.id, fixture.manager.activePageId)
    }

    @Test
    fun switchingToAnEvictedTabFailsAndRollsBackWhenTheSurfaceCannotBeInstalled() {
        val fixture = Fixture()
        val active = fixture.addTab("a")
        val target = fixture.addTab("b")
        fixture.evictBackground(target)
        fixture.manager.switchTo(active.id)
        fixture.installFails = true

        val outcome = fixture.controller.switchTo(target.id)

        assertEquals("PAGE_SWITCH_FAILED", outcome.code)
        assertFalse(outcome.executed)
        assertNull(target.content)
        assertEquals(active.id, fixture.manager.activePageId)
    }

    @Test
    fun closingTheActiveTabKeepsEverythingWhenTheSuccessorCannotBeShown() {
        val fixture = Fixture()
        val active = fixture.addTab("a")
        val successor = fixture.addTab("b")
        fixture.manager.switchTo(active.id)
        fixture.activationRefused = true

        val outcome = fixture.controller.close(active.id)

        assertEquals("PAGE_CLOSE_FAILED", outcome.code)
        assertFalse(outcome.executed)
        // The tab is still there, the active pointer and the content are unchanged, and no surface
        // was released.
        assertEquals(2, fixture.manager.size)
        assertEquals(active.id, fixture.manager.activePageId)
        assertNotNull(active.content)
        assertNotNull(successor.content)
        assertEquals(2, fixture.manager.liveCount)
        assertTrue(fixture.released.isEmpty())
    }

    @Test
    fun closingTheActiveTabShowsTheLiveSuccessorBeforeTheOldTabIsRemoved() {
        val fixture = Fixture()
        val active = fixture.addTab("a")
        val successor = fixture.addTab("b")
        fixture.manager.switchTo(active.id)
        val order = mutableListOf<String>()
        fixture.onActivate = { order.add("activate") }
        fixture.onRelease = { order.add("release") }

        val outcome = fixture.controller.close(active.id)

        assertEquals("OK", outcome.code)
        assertTrue(outcome.executed)
        // The successor is shown first; the old tab is released afterwards.
        assertEquals(listOf("activate", "release"), order)
        assertEquals(successor.id, fixture.manager.activePageId)
        assertEquals(1, fixture.manager.size)
    }

    @Test
    fun closingTheActiveTabRollsBackTheRestoredSuccessorWhenTheCloseIsRefused() {
        val fixture = Fixture(liveCapacity = 1)
        val active = fixture.addTab("a")
        val successor = fixture.addTab("b")
        fixture.evictBackground(successor)
        fixture.manager.switchTo(active.id)
        fixture.prepareRefused = true

        val outcome = fixture.controller.close(active.id)

        assertEquals("PAGE_CLOSE_FAILED", outcome.code)
        assertFalse(outcome.executed)
        // No surface leaked: the restored successor was undone again.
        assertNull(fixture.manager.page(successor.id)?.content)
        assertEquals(2, fixture.manager.size)
        assertEquals(1, fixture.manager.liveCount)
    }

    @Test
    fun aFailedRestoreShowsThePreviousTabAgainBeforeItsSurfaceIsReleased() {
        val fixture = Fixture()
        val active = fixture.addTab("a")
        val target = fixture.addTab("b")
        fixture.evictBackground(target)
        fixture.manager.switchTo(active.id)
        // The restore succeeds, but the reload of the restored URL fails.
        fixture.loadFails = true
        val order = mutableListOf<String>()
        fixture.onActivate = { order.add("activate") }
        fixture.onRelease = { order.add("release") }

        val outcome = fixture.controller.switchTo(target.id)

        assertEquals("PAGE_SWITCH_FAILED", outcome.code)
        assertFalse(outcome.executed)
        // The previous tab is shown again before the failed tab's surface is released, so the
        // window never keeps a destroyed surface.
        assertEquals(listOf("activate", "activate", "release"), order)
        assertEquals(active.id, fixture.manager.activePageId)
        assertNotNull(active.content)
        assertNull(target.content)
    }

    @Test
    fun switchingToALiveTabReclaimsTheOldActiveTabWhenTheBudgetIsExceeded() {
        val fixture = Fixture(liveCapacity = 1)
        val first = fixture.addTab("a")
        val second = fixture.addTab("b")
        fixture.manager.switchTo(first.id)

        val outcome = fixture.controller.switchTo(second.id)

        assertEquals("OK", outcome.code)
        assertTrue(outcome.executed)
        assertEquals(second.id, fixture.manager.activePageId)
        assertNotNull(second.content)
        // The old active tab became a background tab and gave up its surface slot.
        assertNull(first.content)
        assertEquals(1, fixture.manager.liveCount)
    }

    @Test
    fun aRestoredTabIsActivatedBeforeItsUrlIsLoaded() {
        val fixture = Fixture()
        val page = fixture.addTab("a")
        val keeper = fixture.addTab("b")
        fixture.evictBackground(page, keeper)
        val order = mutableListOf<String>()
        fixture.onActivate = { order.add("activate") }
        fixture.onLoad = { order.add("load") }

        fixture.controller.switchTo(page.id)

        // The window must show the tab before the load starts, so the onPageStarted callback of
        // the restored document already runs on the active page.
        assertEquals(listOf("activate", "load"), order)
    }

    @Test
    fun closingTheActiveTabActivatesTheSuccessorBeforeItsUrlIsLoaded() {
        val fixture = Fixture()
        val active = fixture.addTab("a")
        val successor = fixture.addTab("b")
        fixture.evictBackground(successor)
        fixture.manager.switchTo(active.id)
        val order = mutableListOf<String>()
        fixture.onActivate = { order.add("activate") }
        fixture.onLoad = { order.add("load") }

        fixture.controller.close(active.id)

        assertEquals(listOf("activate", "load"), order)
    }
}
