package com.dshbox.browser.runtime

import android.content.Context
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewFeature
import org.json.JSONObject
import org.json.JSONTokener
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The whole-page fit must survive a page that pins its own zoom.
 *
 * A viewport meta with `initial-scale`, `minimum-scale` or `user-scalable` tells the engine which
 * scale the page keeps, so the overview scale never shrinks a wide page. The document-start
 * normalization drops those keys before the first layout, so the page fits the screen again.
 *
 * The test drives a real WebView through the production factory, so it covers the script, the
 * factory wiring and the switch between the fitted and the unfitted shape.
 */
@RunWith(AndroidJUnit4::class)
class BrowserViewportNormalizationAndroidTest {
    private val context: Context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun aWidePageWithAnInitialScaleIsShrunkToTheViewport() {
        assumeDocumentStartScript()
        val harness = Harness(overview = true)
        try {
            val metrics = harness.load(widePage())
            assertTrue(
                "expected the wide page to fit, scale=${metrics.scale} " +
                    "visualWidth=${metrics.visualWidth} deviceWidth=${deviceCssWidth()}",
                metrics.fits(deviceCssWidth()),
            )
        } finally {
            harness.close()
        }
    }

    @Test
    fun aPageThatAlsoPinsTheMinimumScaleAndBlocksZoomIsShrunkToTheViewport() {
        assumeDocumentStartScript()
        val harness = Harness(overview = true)
        try {
            val metrics = harness.load(
                widePage().replace(
                    VIEWPORT_TAG,
                    "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1, " +
                        "minimum-scale=1, user-scalable=no\">",
                ),
            )
            assertTrue(
                "expected the pinned page to fit, scale=${metrics.scale} visualWidth=${metrics.visualWidth}",
                metrics.fits(deviceCssWidth()),
            )
        } finally {
            harness.close()
        }
    }

    @Test
    fun theMaximumScaleSurvivesTheNormalization() {
        assumeDocumentStartScript()
        val harness = Harness(overview = true)
        try {
            val metrics = harness.load(
                widePage().replace(
                    VIEWPORT_TAG,
                    "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1, maximum-scale=1\">",
                ),
            )
            assertTrue(
                "expected the wide page to fit, scale=${metrics.scale}",
                metrics.fits(deviceCssWidth()),
            )
            assertTrue(
                "expected maximum-scale to survive, meta=${metrics.metaContent}",
                metrics.metaContent.orEmpty().contains("maximum-scale=1"),
            )
            assertTrue(
                "expected initial-scale to be dropped, meta=${metrics.metaContent}",
                !metrics.metaContent.orEmpty().contains("initial-scale"),
            )
        } finally {
            harness.close()
        }
    }

    @Test
    fun withoutTheOverviewThePageKeepsItsOwnScaleAndItsMeta() {
        assumeDocumentStartScript()
        val harness = Harness(overview = false)
        try {
            val metrics = harness.load(widePage())
            assertTrue(
                "expected the page to keep its own scale, scale=${metrics.scale} " +
                    "visualWidth=${metrics.visualWidth} scrollWidth=${metrics.scrollWidth}",
                metrics.keepsItsOwnScale(deviceCssWidth()),
            )
            assertTrue(
                "expected the meta to stay untouched, meta=${metrics.metaContent}",
                metrics.metaContent.orEmpty().contains("initial-scale=1"),
            )
        } finally {
            harness.close()
        }
    }

    @Test
    fun switchingTheOverviewOffAndOnAgainRestoresAndReappliesTheFit() {
        assumeDocumentStartScript()
        val harness = Harness(overview = true)
        try {
            assertTrue(
                "expected the first load to fit",
                harness.load(widePage()).fits(deviceCssWidth()),
            )

            harness.setOverview(false)
            val unfitted = harness.load(widePage())
            assertTrue(
                "expected the unfitted page to keep its own scale, scale=${unfitted.scale}",
                unfitted.keepsItsOwnScale(deviceCssWidth()),
            )
            assertTrue(
                "expected the meta to stay untouched, meta=${unfitted.metaContent}",
                unfitted.metaContent.orEmpty().contains("initial-scale=1"),
            )

            harness.setOverview(true)
            assertTrue(
                "expected the page to fit again",
                harness.load(widePage()).fits(deviceCssWidth()),
            )
        } finally {
            harness.close()
        }
    }

    @Test
    fun aResponsivePageIsNotShrunk() {
        assumeDocumentStartScript()
        val harness = Harness(overview = true)
        try {
            val metrics = harness.load(responsivePage())
            assertTrue(
                "expected the responsive page to keep its own scale, scale=${metrics.scale} " +
                    "visualWidth=${metrics.visualWidth}",
                metrics.notShrunk(deviceCssWidth()),
            )
        } finally {
            harness.close()
        }
    }

    /**
     * The whole user path: the fit is switched off, the page is reloaded, the fit is switched on
     * again and the page is reloaded once more. The engine does not inject a document-start
     * script that joined after the document was created into the next plain reload, so the
     * reload has to become a new navigation for the fit to come back.
     */
    @Test
    fun aReloadAfterSwitchingTheFitOnAppliesTheFitAgain() {
        assumeDocumentStartScript()
        val harness = Harness(overview = true)
        try {
            assertTrue(
                "expected the first load to fit",
                harness.loadOverHttp(widePage()).fits(deviceCssWidth()),
            )

            harness.setOverview(false)
            val unfitted = harness.reload()
            assertTrue(
                "expected the reloaded page to keep its own scale, scale=${unfitted.scale} " +
                    "visualWidth=${unfitted.visualWidth}",
                unfitted.keepsItsOwnScale(deviceCssWidth()),
            )
            assertTrue(
                "expected the meta to stay untouched, meta=${unfitted.metaContent}",
                unfitted.metaContent.orEmpty().contains("initial-scale=1"),
            )

            harness.setOverview(true)
            val fitted = harness.reload()
            assertTrue(
                "expected the reload to become a new navigation, the script joined after the " +
                    "document was created",
                harness.lastReloadNavigated,
            )
            assertTrue(
                "expected the reloaded page to fit again, scale=${fitted.scale} " +
                    "visualWidth=${fitted.visualWidth}",
                fitted.fits(deviceCssWidth()),
            )
        } finally {
            harness.close()
        }
    }

    /**
     * A surface that was created with the fit already on runs its first navigation with the
     * script, so its reload stays a plain reload and the fit keeps working.
     */
    @Test
    fun aPlainReloadOfAPageThatWasLoadedWithTheFitKeepsTheFit() {
        assumeDocumentStartScript()
        val harness = Harness(overview = true)
        try {
            assertTrue(
                "expected the first load to fit",
                harness.loadOverHttp(widePage()).fits(deviceCssWidth()),
            )
            val reloaded = harness.reload()
            assertFalse(
                "expected the reload of a page that was loaded with the fit to stay a plain reload",
                harness.lastReloadNavigated,
            )
            assertTrue(
                "expected the plain reload to keep the fit, scale=${reloaded.scale}",
                reloaded.fits(deviceCssWidth()),
            )
        } finally {
            harness.close()
        }
    }

    /**
     * A same-document URL change (a history API call) does not start a new document, so the
     * script that joined after the document was created still needs the forced navigation.
     */
    @Test
    fun aReloadAfterASameDocumentUrlChangeAppliesTheFitAgain() {
        assumeDocumentStartScript()
        val harness = Harness(overview = true)
        try {
            assertTrue(
                "expected the first load to fit",
                harness.loadOverHttp(sameDocumentPage()).fits(deviceCssWidth()),
            )
            // The page changed its own URL without starting a new document.
            val changed = harness.currentUrl()
            assertTrue(
                "expected the page to change its own URL, url=$changed",
                changed.contains("/assets/spa"),
            )

            harness.setOverview(false)
            assertTrue(
                "expected the reloaded page to keep its own scale",
                harness.reload().keepsItsOwnScale(deviceCssWidth()),
            )

            harness.setOverview(true)
            val fitted = harness.reload()
            assertTrue(
                "expected the reload to become a new navigation",
                harness.lastReloadNavigated,
            )
            assertTrue(
                "expected the reloaded page to fit again, scale=${fitted.scale}",
                fitted.fits(deviceCssWidth()),
            )
        } finally {
            harness.close()
        }
    }

    /**
     * A fragment only addresses a place inside the document, so a navigation that keeps it
     * would not create a new document. The forced navigation drops it.
     */
    @Test
    fun aReloadOfAPageWithAFragmentDropsTheFragmentAndAppliesTheFit() {
        assumeDocumentStartScript()
        val harness = Harness(overview = true)
        try {
            assertTrue(
                "expected the first load to fit",
                harness.loadOverHttp(widePage(), FRAGMENT).fits(deviceCssWidth()),
            )
            harness.setOverview(false)
            assertTrue(
                "expected the reloaded page to keep its own scale",
                harness.reload().keepsItsOwnScale(deviceCssWidth()),
            )

            harness.setOverview(true)
            val fitted = harness.reload()
            assertTrue(
                "expected the reload to become a new navigation",
                harness.lastReloadNavigated,
            )
            assertFalse(
                "expected the forced navigation to drop the fragment, url=${harness.currentUrl()}",
                harness.currentUrl().contains('#'),
            )
            assertTrue(
                "expected the reloaded page to fit again, scale=${fitted.scale}",
                fitted.fits(deviceCssWidth()),
            )
        } finally {
            harness.close()
        }
    }

    /** The feature is optional: a WebView without it keeps the old behavior. */
    private fun assumeDocumentStartScript() {
        assumeTrue(
            "this WebView does not support document start scripts",
            runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) }
                .getOrDefault(false),
        )
    }

    private fun deviceCssWidth(): Int {
        val metrics = context.resources.displayMetrics
        return (metrics.widthPixels / metrics.density).toInt().coerceAtLeast(1)
    }

    /** A page whose content is far wider than the screen, so a fit has to shrink it. */
    private fun widePage(): String {
        val contentWidth = maxOf(1200, deviceCssWidth() * 3)
        return """
            <!doctype html>
            <html><head>
            <meta name="viewport" content="width=device-width, initial-scale=1">
            <style>body{margin:0}#wide{width:${contentWidth}px;height:300px;background:#ccc}</style>
            </head><body><div id="wide"></div></body></html>
        """.trimIndent()
    }

    /** A page whose content follows the screen width, so it never has to be shrunk. */
    private fun responsivePage(): String = """
        <!doctype html>
        <html><head>
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <style>body{margin:0}#fit{width:100%;height:300px;background:#ccc}</style>
        </head><body><div id="fit"></div></body></html>
    """.trimIndent()

    /** A page that changes its own URL without starting a new document. */
    private fun sameDocumentPage(): String = widePage().replace(
        "</body>",
        "<script>history.pushState({}, '', '/assets/spa')</script></body>",
    )

    /** A factory-bound WebView that loads a page and reports the resulting viewport. */
    private inner class Harness(overview: Boolean) {
        private var settings = BrowserRenderingSettings(
            userAgentMode = BrowserRenderingSettings.UserAgentMode.DESKTOP,
            layoutWidthMode = BrowserRenderingSettings.LayoutWidthMode.WIDE,
            overviewMode = overview,
            textScalePercent = 100,
        )
        private val factory = BrowserPageFactory(
            context = context,
            renderingSettings = { settings },
            themePolicy = { BrowserWebThemePolicy(false, 0xFFFFFFFF.toInt()) },
        )
        private var view: WebView? = null
        private var assetLoader: WebViewAssetLoader? = null
        private var finished = CountDownLatch(1)

        /** True when the last reload had to become a new navigation to apply the script. */
        var lastReloadNavigated: Boolean = false
            private set

        fun setOverview(enabled: Boolean) {
            settings = settings.copy(overviewMode = enabled)
            val current = view ?: return
            onMain { factory.applyRendering(current, settings) }
        }

        /** Current page URL. */
        fun currentUrl(): String = onMain { view?.url.orEmpty() }

        /** Loads the page from an in-memory document, without any navigation. */
        fun load(html: String): Metrics {
            val target = requireView()
            layout(target)
            return navigate(target) { it.loadDataWithBaseURL(BASE_URL, html, "text/html", "utf-8", null) }
        }

        /**
         * Loads the page from a local asset URL, so the page can be reloaded the way the user
         * reloads it: the engine re-runs the document from its URL.
         */
        fun loadOverHttp(html: String, fragment: String = ""): Metrics {
            val target = requireView()
            assetLoader = WebViewAssetLoader.Builder()
                .addPathHandler(ASSET_PREFIX, WebViewAssetLoader.PathHandler { path ->
                    WebResourceResponse(
                        "text/html",
                        "utf-8",
                        ByteArrayInputStream(html.toByteArray(Charsets.UTF_8)),
                    )
                })
                .build()
            layout(target)
            return navigate(target) { it.loadUrl(ASSET_URL + fragment) }
        }

        /** Reloads the page the way the toolbar and the settings panel do it. */
        fun reload(): Metrics {
            val target = requireView()
            layout(target)
            finished = CountDownLatch(1)
            // The factory decides: a script that joined after the document was created needs a
            // new navigation, every other reload stays a plain reload.
            val navigated = onMain { factory.reload(target) }
            lastReloadNavigated = navigated
            if (!navigated) onMain { target.reload() }
            assertTrue("the reloaded page did not finish loading", finished.await(30, TimeUnit.SECONDS))
            return awaitStableMetrics(target)
        }

        fun close() {
            val current = view ?: return
            view = null
            onMain {
                factory.release(current)
                current.destroy()
            }
        }

        private fun requireView(): WebView {
            val existing = view
            if (existing != null) return existing
            val fresh = onMain { factory.create() }
            view = fresh
            installClient(fresh)
            return fresh
        }

        private fun installClient(target: WebView) {
            onMain {
                target.webViewClient = object : WebViewClient() {
                    override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                        // The production clients report every document start to the factory.
                        factory.onDocumentStarted(view)
                    }

                    override fun onPageFinished(view: WebView, url: String?) {
                        finished.countDown()
                    }

                    override fun shouldInterceptRequest(
                        view: WebView,
                        request: WebResourceRequest,
                    ): WebResourceResponse? = assetLoader?.shouldInterceptRequest(request.url)
                }
            }
        }

        private fun navigate(target: WebView, action: (WebView) -> Unit): Metrics {
            finished = CountDownLatch(1)
            onMain { action(target) }
            assertTrue("the page did not finish loading", finished.await(30, TimeUnit.SECONDS))
            return awaitStableMetrics(target)
        }

        /** Gives the WebView the screen size the session host uses for its surface. */
        private fun layout(target: WebView) {
            val metrics = context.resources.displayMetrics
            val width = metrics.widthPixels.coerceAtLeast(1)
            val height = metrics.heightPixels.coerceAtLeast(1)
            onMain {
                target.measure(
                    android.view.View.MeasureSpec.makeMeasureSpec(width, android.view.View.MeasureSpec.EXACTLY),
                    android.view.View.MeasureSpec.makeMeasureSpec(height, android.view.View.MeasureSpec.EXACTLY),
                )
                target.layout(0, 0, width, height)
            }
        }

        /** Reads the viewport until two consecutive readings agree, so the layout can settle. */
        private fun awaitStableMetrics(target: WebView): Metrics {
            var previous = readMetrics(target) ?: return Metrics(1.0, 0, 0, null)
            repeat(STABILITY_READS) {
                Thread.sleep(STABILITY_PAUSE_MILLIS)
                val current = readMetrics(target) ?: return previous
                if (current.scale == previous.scale && current.visualWidth == previous.visualWidth &&
                    current.scrollWidth == previous.scrollWidth
                ) {
                    return current
                }
                previous = current
            }
            return previous
        }

        private fun readMetrics(target: WebView): Metrics? {
            var raw: String? = null
            val done = CountDownLatch(1)
            onMain {
                target.evaluateJavascript(METRICS_SCRIPT) { result ->
                    raw = result
                    done.countDown()
                }
            }
            assertTrue("the viewport probe did not answer", done.await(10, TimeUnit.SECONDS))
            val text = raw ?: return null
            val decoded = (JSONTokener(text).nextValue() as? String) ?: return null
            val json = JSONObject(decoded)
            return Metrics(
                scale = json.optDouble("scale", 1.0),
                visualWidth = json.optInt("visualWidth", 0),
                scrollWidth = json.optInt("scrollWidth", 0),
                metaContent = json.optString("metaContent").takeIf { it.isNotEmpty() },
            )
        }
    }

    /** The viewport reading of one loaded page. */
    private data class Metrics(
        val scale: Double,
        val visualWidth: Int,
        val scrollWidth: Int,
        val metaContent: String?,
    ) {
        /**
         * A page fits when the engine shrank it below its own scale and the content that is
         * wider than the screen is fully visible.
         */
        fun fits(deviceCssWidth: Int): Boolean =
            scale < 0.5 &&
                (visualWidth > deviceCssWidth * 1.5 || scrollWidth > deviceCssWidth + 1)

        /** A page keeps its own scale when it was not shrunk and its content still overflows. */
        fun keepsItsOwnScale(deviceCssWidth: Int): Boolean =
            scale > 0.9 &&
                visualWidth <= deviceCssWidth * 1.5 &&
                scrollWidth > deviceCssWidth + 1

        /** A page was not shrunk when it kept its own scale and its content fits the screen. */
        fun notShrunk(deviceCssWidth: Int): Boolean =
            scale > 0.9 && visualWidth <= deviceCssWidth * 1.5
    }

    private fun <T> onMain(block: () -> T): T {
        var result: T? = null
        var failure: Throwable? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            try {
                result = block()
            } catch (error: Throwable) {
                failure = error
            }
        }
        failure?.let { throw it }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    private companion object {
        const val BASE_URL = "https://example.test/"
        const val ASSET_PREFIX = "/assets/"
        const val ASSET_URL = "https://appassets.androidplatform.net/assets/wide.html"
        const val FRAGMENT = "#part"
        const val VIEWPORT_TAG = "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">"
        const val STABILITY_READS = 20
        const val STABILITY_PAUSE_MILLIS = 250L

        const val METRICS_SCRIPT = """
            (()=>{try{
              const vv=window.visualViewport;
              const root=document.documentElement;
              const body=document.body;
              const meta=document.querySelector('meta[name=viewport]');
              return JSON.stringify({
                scale:vv&&typeof vv.scale==='number'?vv.scale:1,
                visualWidth:vv&&typeof vv.width==='number'?vv.width:0,
                scrollWidth:Math.max(root?root.scrollWidth:0,body?body.scrollWidth:0),
                metaContent:meta?meta.getAttribute('content')||'':'',
              });
            }catch(_){return '{}'}})()
        """
    }
}
