package com.dshbox.browser.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The document-start viewport normalization is the only thing that lets the whole-page fit
 * shrink a page that pins its own zoom. Its contract is therefore pinned here: it may only drop
 * the zoom-pinning viewport keys, it may only run in the top-level document, and it must not
 * reach out of the page.
 */
class BrowserViewportNormalizationScriptTest {
    @Test
    fun theScriptDropsExactlyTheZoomPinningViewportKeys() {
        assertEquals(
            listOf("initial-scale", "minimum-scale", "user-scalable"),
            droppedViewportKeys(),
        )
    }

    @Test
    fun theScriptKeepsTheKeysThatTheEngineNeeds() {
        val dropped = droppedViewportKeys()
        // These keys decide the layout width and the maximum zoom, so they must survive.
        assertFalse("the script must not drop width", dropped.contains("width"))
        assertFalse("the script must not drop maximum-scale", dropped.contains("maximum-scale"))
    }

    @Test
    fun theScriptOnlyRunsInTheTopLevelDocument() {
        assertTrue(VIEWPORT_NORMALIZATION_SCRIPT.contains("if(window.top!==window)return"))
    }

    @Test
    fun theScriptStaysInsideTheDocumentAndCreatesNoGlobalState() {
        val script = VIEWPORT_NORMALIZATION_SCRIPT
        // No network, no storage: the page must not notice the script.
        listOf("fetch(", "XMLHttpRequest", "localStorage", "sessionStorage", "navigator.sendBeacon")
            .forEach { forbidden -> assertFalse(script.contains(forbidden)) }
        assertFalse("the script must not write into the document", script.contains("document.write"))
        // No global write: the script only reads the window and writes the meta content.
        val globalWrite = Regex("""(window|globalThis|self)\.[A-Za-z_$][\w$]*\s*=[^=]""")
        assertFalse(
            "the script must not write global state",
            globalWrite.containsMatchIn(script),
        )
    }

    @Test
    fun theScriptNormalizesOnlyViewportMetaElements() {
        val script = VIEWPORT_NORMALIZATION_SCRIPT
        assertTrue(script.contains("==='viewport'"))
        assertTrue(script.contains("querySelectorAll('meta')"))
        assertTrue(script.contains("setAttribute('content'"))
        // Nothing but the viewport content may be written.
        assertFalse(script.contains("setAttribute('name'"))
        assertFalse(script.contains("removeAttribute"))
        assertFalse(script.contains("textContent"))
        assertFalse(script.contains("innerHTML"))
    }

    @Test
    fun theScriptStopsObservingAfterThePageLoaded() {
        val script = VIEWPORT_NORMALIZATION_SCRIPT
        assertTrue(script.contains("window.addEventListener('load',stop"))
        assertTrue(script.contains("if(doc.readyState==='complete'){stop()}"))
        assertTrue(script.contains("observer.disconnect()"))
    }

    @Test
    fun theScriptWatchesTheMetaContentAndNameAttributes() {
        val script = VIEWPORT_NORMALIZATION_SCRIPT
        assertTrue(script.contains("attributeFilter:['content','name']"))
        assertTrue(script.contains("childList:true,subtree:true"))
        assertTrue(script.contains("if(record.type==='attributes'){normalize(record.target);continue}"))
        assertTrue(script.contains("for(let i=0;i<added.length;i++)scan(added[i])"))
    }

    /** Reads the viewport keys the script drops straight out of its source. */
    private fun droppedViewportKeys(): List<String> {
        val marker = "const dropped=["
        val start = VIEWPORT_NORMALIZATION_SCRIPT.indexOf(marker)
        assertTrue("the script must declare the dropped viewport keys", start >= 0)
        val open = start + marker.length
        val close = VIEWPORT_NORMALIZATION_SCRIPT.indexOf(']', open)
        assertTrue("the dropped viewport keys must be a closed list", close > open)
        return VIEWPORT_NORMALIZATION_SCRIPT.substring(open, close)
            .split(',')
            .map { it.trim().trim('\'', '"') }
            .filter { it.isNotEmpty() }
    }
}
