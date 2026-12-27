package com.dshbox.browser.runtime

import android.content.Context
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.util.IdentityHashMap

/**
 * Shared WebView construction for the session layer and the mounted activity. Extracted from the
 * activity so a background session can build an identically configured page before any window
 * exists. Callbacks that require live UI state are installed by the caller after construction.
 */
internal class BrowserPageFactory(
    private val context: Context,
    private val renderingSettings: () -> BrowserRenderingSettings,
    private val themePolicy: () -> BrowserWebThemePolicy,
) {
    /** Live viewport-normalization script handlers, keyed by the surface they belong to. */
    private val viewportScripts = IdentityHashMap<WebView, ScriptHandler>()

    /**
     * Tracks the document generation of every surface that carries a viewport script.
     *
     * The engine does not inject a document-start script that was registered while a document
     * was already loaded into the next `reload()` of that document, so such a surface needs a
     * new navigation instead of a plain reload. The state follows the document generation, not
     * the URL: a same-document change keeps the document, a real navigation starts a new one.
     */
    private val viewportReload = BrowserViewportReloadPolicy<WebView>()

    fun create(): WebView {
        val view = WebView(context)
        BrowserVisualScript.install(view)
        configureBaseSettings(view)
        applyRendering(view, renderingSettings())
        BrowserWebTheme.apply(view, themePolicy())
        return view
    }

    fun applyRendering(view: WebView, settings: BrowserRenderingSettings) {
        val defaultAgent = WebSettings.getDefaultUserAgent(context)
        view.settings.apply {
            userAgentString = if (settings.userAgentMode == BrowserRenderingSettings.UserAgentMode.DESKTOP) {
                BrowserDesktopUserAgent.from(defaultAgent)
            } else {
                defaultAgent
            }
            useWideViewPort = settings.layoutWidthMode == BrowserRenderingSettings.LayoutWidthMode.WIDE
            loadWithOverviewMode = settings.overviewMode
            textZoom = settings.textScalePercent
        }
        syncViewportScript(view, settings.overviewMode)
    }

    /**
     * Keeps the document-start viewport normalization in step with the whole-page fit.
     *
     * The script is only useful while the overview scale is wanted: it drops the viewport keys
     * that pin the page zoom, so the engine may shrink a wide page to its content width. Without
     * the overview the page keeps its own scale, so the script is removed again and the page
     * preserves the page's authored rendering settings.
     */
    private fun syncViewportScript(view: WebView, overviewMode: Boolean) {
        if (!overviewMode) {
            viewportScripts.remove(view)?.let { handler ->
                runCatching { handler.remove() }
                // A removed script is dropped from the document's script list right away, so the
                // next reload of the document already runs without it.
                viewportReload.markRemoved(view)
            }
            return
        }
        if (viewportScripts.containsKey(view)) return
        val supported = runCatching {
            WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
        }.getOrDefault(false)
        if (!supported) return
        runCatching {
            viewportScripts[view] = WebViewCompat.addDocumentStartJavaScript(
                view,
                VIEWPORT_NORMALIZATION_SCRIPT,
                setOf("*"),
            )
        }.onSuccess {
            // Only a script that joined while a document was already loaded needs the forced
            // navigation: a surface without a document yet runs its first navigation with the
            // script from the start, so its reload must stay a plain reload.
            viewportReload.markAdded(view)
        }
    }

    /**
     * Records that a new document started on the surface. The new document runs with the scripts
     * the currently registered scripts, clearing any pending forced navigation.
     */
    fun onDocumentStarted(view: WebView) {
        viewportReload.onDocumentStarted(view)
    }

    /**
     * Reloads a surface so that the viewport normalization of the current shape applies.
     *
     * A plain reload only re-runs the document with the scripts the engine knew when the
     * document was created, so a script that was registered afterwards would be missing. When
     * that is the case the surface is navigated to its current URL instead, which creates a new
     * document and picks the script up.
     *
     * The forced navigation uses the current page URL without its fragment: a fragment
     * only addresses a place inside the document, so a navigation that keeps it would not
     * create a new document. This one reload loses the POST body and the form resubmission of
     * the reloaded page; every other reload stays a plain reload.
     *
     * Returns true when the surface was navigated, false when the caller should reload it.
     */
    fun reload(view: WebView): Boolean {
        val target = viewportReload.navigationFor(view, view.url) ?: return false
        view.loadUrl(target)
        return true
    }

    /** Drops the viewport script of a surface that is about to be destroyed. */
    fun release(view: WebView) {
        viewportScripts.remove(view)?.let { handler -> runCatching { handler.remove() } }
        viewportReload.release(view)
    }

    private fun configureBaseSettings(view: WebView) {
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            allowFileAccessFromFileURLs = false
            allowUniversalAccessFromFileURLs = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            // Let page media start with sound instead of falling back to muted autoplay.
            mediaPlaybackRequiresUserGesture = false
            // Popups must reach the WebChromeClient handler so a single policy can accept an
            // expected AI window or a real human gesture, else drop it. Auto-open is enabled so a
            // gesture-less window.open reaches onCreateWindow; the handler then rejects anything
            // without an active AI session + one-use expectation or a real user gesture.
            setSupportMultipleWindows(true)
            setJavaScriptCanOpenWindowsAutomatically(true)
        }
    }
}
