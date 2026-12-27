package com.dshbox.browser.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserPageManagerTest {
    @Test
    fun newPagesHaveStableUniqueIdsAndRespectTheTabLimit() {
        val manager = BrowserPageManager<String>()
        val pages = (1..BrowserPageManager.MAX_PAGES).mapNotNull { manager.add("page-$it") }

        assertEquals(BrowserPageManager.MAX_PAGES, pages.size)
        assertEquals(BrowserPageManager.MAX_PAGES, 32)
        assertEquals(pages.size, pages.map { it.id }.toSet().size)
        assertSame(pages.last(), manager.active)
        assertNull(manager.add("overflow"))
        assertEquals(pages.map { it.id }, manager.all.map { it.id })
    }

    @Test
    fun switchingAndClosingAnActivePageSelectsAnotherPageWithoutReusingIds() {
        val manager = BrowserPageManager<String>()
        val first = requireNotNull(manager.add("first"))
        val second = requireNotNull(manager.add("second"))
        val third = requireNotNull(manager.add("third"))

        assertSame(first, manager.switchTo(first.id))
        val closed = requireNotNull(manager.close(first.id))
        assertEquals(first.id, closed.removed.id)
        assertSame(third, closed.active)
        assertNotEquals(first.id, closed.active.id)
        assertTrue(manager.all.none { it.id == first.id })
        assertSame(second, manager.switchTo(second.id))
        requireNotNull(manager.close(second.id))
        assertNull(manager.close(third.id))
        assertEquals(1, manager.size)
    }

    @Test
    fun evictedTabKeepsItsIdTitleUrlAndOrder() {
        val manager = BrowserPageManager<String>()
        val first = requireNotNull(manager.add("first", "First", "https://a.test/"))
        val second = requireNotNull(manager.add("second", "Second", "https://b.test/"))

        val evicted = manager.evict(first.id)
        assertEquals("first", evicted)
        assertEquals(2, manager.size)
        assertEquals(1, manager.liveCount)
        assertNull(first.content)
        assertEquals("First", first.title)
        assertEquals("https://a.test/", first.url)
        assertEquals(listOf(first.id, second.id), manager.all.map { it.id })
    }

    @Test
    fun restoringAnEvictedTabReusesTheSameIdAndKeepsTheOrder() {
        val manager = BrowserPageManager<String>()
        val first = requireNotNull(manager.add("first", "First", "https://a.test/"))
        val second = requireNotNull(manager.add("second"))
        manager.switchTo(second.id)
        manager.evict(first.id)

        val restored = manager.restore(first.id, "first-restored")

        assertSame(first, restored)
        assertEquals("first-restored", first.content)
        assertEquals(listOf(first.id, second.id), manager.all.map { it.id })
        assertEquals(2, manager.liveCount)
    }

    @Test
    fun restoreRejectsAnUnknownIdAndKeepsALiveTabUntouched() {
        val manager = BrowserPageManager<String>()
        val page = requireNotNull(manager.add("only"))

        assertNull(manager.restore("does-not-exist", "x"))
        assertSame(page, manager.restore(page.id, "replacement"))
        assertEquals("only", page.content)
    }

    @Test
    fun switchingUpdatesLastUsedWithoutChangingTheTabOrder() {
        val manager = BrowserPageManager<String>()
        val first = requireNotNull(manager.add("first"))
        val second = requireNotNull(manager.add("second"))

        manager.switchTo(first.id)

        assertTrue(first.lastUsed > second.lastUsed)
        assertEquals(listOf(first.id, second.id), manager.all.map { it.id })
    }

    @Test
    fun closingAnActivePagePrefersASuccessorThatStillHasALiveSurface() {
        val manager = BrowserPageManager<String>()
        val first = requireNotNull(manager.add("first"))
        val second = requireNotNull(manager.add("second"))
        val third = requireNotNull(manager.add("third"))
        manager.switchTo(second.id)
        manager.evict(third.id)

        val closed = requireNotNull(manager.close(second.id))

        assertEquals(second.id, closed.removed.id)
        assertSame(first, closed.active)
    }

    @Test
    fun updateOnlyTouchesTheTabThatOwnsTheSurface() {
        val manager = BrowserPageManager<String>()
        requireNotNull(manager.add("first"))
        val second = requireNotNull(manager.add("second"))

        manager.update("second", "Title", "https://c.test/")

        assertEquals("Title", second.title)
        assertEquals("https://c.test/", second.url)
    }

    @Test
    fun evictRefusesTheActiveTabAndKeepsItsSurface() {
        val manager = BrowserPageManager<String>()
        val first = requireNotNull(manager.add("first"))
        val active = requireNotNull(manager.add("active"))
        manager.switchTo(active.id)

        assertNull(manager.evict(active.id))

        assertNotNull(active.content)
        assertEquals(2, manager.liveCount)
        assertNotNull(first.content)
    }

    @Test
    fun evictRefusesTheActiveTabEvenWhenItIsTheOnlyLiveTab() {
        val manager = BrowserPageManager<String>()
        val active = requireNotNull(manager.add("active"))
        val background = requireNotNull(manager.add("background"))
        manager.switchTo(active.id)
        manager.evict(background.id)

        assertNull(manager.evict(active.id))

        assertNotNull(active.content)
        assertEquals(1, manager.liveCount)
    }

    @Test
    fun evictStillReclaimsABackgroundTabAfterTheActiveTabChanged() {
        val manager = BrowserPageManager<String>()
        val first = requireNotNull(manager.add("first"))
        val second = requireNotNull(manager.add("second"))
        manager.switchTo(second.id)

        assertEquals("first", manager.evict(first.id))

        assertNull(first.content)
        assertNotNull(second.content)
    }
}
