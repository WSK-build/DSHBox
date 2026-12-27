package com.dshbox.browser.runtime

import java.util.UUID

/**
 * Owns the bounded set of page identities and keeps one stable active page reference.
 *
 * A tab outlives its surface: [Page.content] is null while the tab is evicted, but the id,
 * title, url and insertion order are preserved so the tab can be restored later on the same id.
 */
internal class BrowserPageManager<T : Any>(private val maximumPages: Int = MAX_PAGES) {
    data class Page<T>(
        val id: String,
        var content: T?,
        var title: String = "",
        var url: String = "about:blank",
        var lastUsed: Long = 0L,
    ) {
        /** True while the tab still owns a live surface. */
        val live: Boolean get() = content != null
    }

    data class CloseResult<T>(val removed: Page<T>, val active: Page<T>)

    private val pages = LinkedHashMap<String, Page<T>>()
    private var useSequence = 0L
    var activePageId: String? = null
        private set

    val size: Int get() = pages.size

    /** Number of tabs that still own a live surface. */
    val liveCount: Int get() = pages.values.count { it.live }

    val active: Page<T>? get() = activePageId?.let(pages::get)
    val all: List<Page<T>> get() = pages.values.toList()

    fun add(content: T, title: String = "", url: String = "about:blank", activate: Boolean = true): Page<T>? {
        if (pages.size >= maximumPages) return null
        val id = newPageId()
        return Page(id, content, title, url, nextUse()).also {
            pages[id] = it
            if (activate) activePageId = id
        }
    }

    /** Attaches a live surface to an evicted tab, keeping its id, title, url and order. */
    fun restore(id: String, content: T): Page<T>? {
        val page = pages[id] ?: return null
        if (page.content != null) return page
        page.content = content
        touch(id)
        return page
    }

    /**
     * Detaches the live surface of a tab without losing the tab itself. The active tab is never
     * evicted: it is the page the user sees and it must keep a live surface.
     */
    fun evict(id: String): T? {
        val page = pages[id] ?: return null
        if (id == activePageId) return null
        val content = page.content ?: return null
        page.content = null
        return content
    }

    fun switchTo(id: String): Page<T>? = pages[id]?.also {
        activePageId = it.id
        touch(id)
    }

    /** Marks a tab as recently used without changing the tab order. */
    fun touch(id: String) {
        pages[id]?.lastUsed = nextUse()
    }

    fun page(id: String): Page<T>? = pages[id]

    /**
     * The newest tab except [excludedId]; a tab with a live surface is preferred so closing the
     * active tab never selects a successor that cannot be shown.
     */
    fun lastExcept(excludedId: String): Page<T>? =
        pages.values.lastOrNull { it.id != excludedId && it.live }
            ?: pages.values.lastOrNull { it.id != excludedId }

    /**
     * The tab that takes over when [excludedId] is closed. A live tab is preferred; an evicted tab
     * is only chosen when no live tab is left.
     */
    fun successorOf(excludedId: String): Page<T>? = lastExcept(excludedId)

    fun update(content: T, title: String, url: String) {
        pages.values.firstOrNull { it.content != null && it.content == content }?.apply {
            this.title = title
            this.url = url
        }
    }

    /**
     * Removes a tab. When the removed tab was the active one, [successorId] becomes the new active
     * tab; otherwise the newest live tab takes over.
     */
    fun close(id: String, successorId: String? = null): CloseResult<T>? {
        if (pages.size <= 1) return null
        val removed = pages.remove(id) ?: return null
        if (activePageId == id) {
            val successor = successorId?.let(pages::get)
                ?: pages.values.lastOrNull { it.live }
                ?: pages.values.last()
            activePageId = successor.id
        }
        val current = active ?: return null
        return CloseResult(removed, current)
    }

    fun remove(content: T): CloseResult<T>? {
        val id = pages.values.firstOrNull { it.content != null && it.content == content }?.id ?: return null
        return close(id)
    }

    fun clear(): List<Page<T>> {
        val removed = pages.values.toList()
        pages.clear()
        activePageId = null
        return removed
    }

    private fun newPageId(): String {
        var id: String
        do {
            id = "pg-" + UUID.randomUUID().toString().replace("-", "").take(20)
        } while (pages.containsKey(id))
        return id
    }

    private fun nextUse(): Long = ++useSequence

    companion object {
        /** Tab ceiling; the number of live surfaces is capped separately. */
        const val MAX_PAGES = 32
    }
}

internal data class BrowserPageCommandResult(
    val code: String,
    val executed: Boolean?,
    val data: org.json.JSONObject,
    val contextChanged: Boolean = false,
)
