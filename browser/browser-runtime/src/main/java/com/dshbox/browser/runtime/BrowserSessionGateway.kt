package com.dshbox.browser.runtime

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import com.dshbox.browser.api.BrowserCloseReason
import com.dshbox.browser.api.BrowserLifecycleController
import com.dshbox.browser.api.BrowserOperationToken
import com.dshbox.browser.api.BrowserOwner
import com.dshbox.browser.api.BrowserSnapshot
import com.dshbox.browser.api.BrowserTaskPageIdentity
import org.json.JSONObject
import java.io.File

/**
 * Session-scoped command gateway. Owns the single execution layer (lifecycle, page set, page state,
 * action gate, selection, upload grants, advanced controller) so a background session can serve
 * command execution without an activity, and an activity can adopt the same instances on mount
 * instead of creating a second lifecycle or page manager.
 */
internal class BrowserSessionGateway(
    private val context: Context,
    val host: BrowserSessionHost,
    private val pageFactory: BrowserPageFactory,
    private val renderingPolicy: BrowserSessionRenderingPolicy,
) : BrowserCommandGateway {
    private val appContext: Context = context.applicationContext ?: context
    private val mainHandler = Handler(Looper.getMainLooper())
    private val actionGate = BrowserActionGate(android.os.SystemClock::elapsedRealtime)
    private val pageManager = BrowserPageManager<WebView>()
    private val pageProtection = BrowserPageProtection()
    // The memory class is constant for the process, so the live-surface budget is resolved once.
    private val pageController = BrowserPageSetController(
        pageManager,
        pageProtection,
        BrowserLiveCapacity.forContext(appContext),
    )
    private val pageStateTracker = BrowserPageStateTracker<WebView>()
    private val selectionStore = BrowserSelectionStore(
        appContext.filesDir,
        File(appContext.filesDir, "browser-tools/out/selection"),
    )
    private val taskFeedbackStore = BrowserTaskFeedbackStore(appContext)
    private val statusPublisher by lazy {
        BrowserStatusPublisher(appContext, File(appContext.filesDir, "browser-tools/run"))
    }
    private val uploadGrantStore = BrowserUploadGrantStore()
    private val uploadStager = BrowserUploadStager(appContext.filesDir.canonicalFile)
    private val uploadApprovalNotice = BrowserUploadApprovalNotice(appContext)
    private val ioExecutor = java.util.concurrent.ThreadPoolExecutor(
        1, 1, 0L, java.util.concurrent.TimeUnit.MILLISECONDS,
        java.util.concurrent.ArrayBlockingQueue(8),
        { runnable -> Thread(runnable, "browser-session-io").apply { isDaemon = true } },
        java.util.concurrent.ThreadPoolExecutor.AbortPolicy(),
    )
    private var advancedController: BrowserAdvancedController? = null
    private var captureCoordinator: BrowserScreenshotCaptureCoordinator<android.graphics.Bitmap>? = null
    private var executor: BrowserCommandExecutor? = null
    private val pendingDialogDismissals = java.util.IdentityHashMap<WebView, MutableSet<() -> Unit>>()
    private val idleRunnable = Runnable { onIdleTick() }
    @Volatile private var uiHost: BrowserSessionUiHost? = null
    /** Actual window visibility; a fresh session starts background (false). */
    private var sessionVisible = false

    /** Bumped on open/close so stale callbacks can be ignored. */
    @Volatile private var generation = 0L

    private val statusQueries = BrowserStatusQueryResponder(appContext) {
        publishStatus(host.lifecycleController.snapshot())
    }.also { it.start() }

    init {
        bindPageHost()
    }

    val lifecycleController: BrowserLifecycleController get() = host.lifecycleController

    /** Constructs (once) and returns the shared executor so an adopting activity reuses it. */
    fun ensureExecutor(): BrowserCommandExecutor = assertMainThen { executor() }

    fun executorOrNull(): BrowserCommandExecutor? = executor

    fun pageManagerOrNull(): BrowserPageManager<WebView> = pageManager

    /** The shared page-set controller: tab list, live-surface budget, eviction and restore. */
    fun pageControllerOrNull(): BrowserPageSetController<WebView> = pageController

    /** The shared protection aggregator: a protected tab never loses its surface. */
    fun pageProtectionOrNull(): BrowserPageProtection = pageProtection

    /** Shared upload grant state; an adopting activity must use this instance, not a new one. */
    fun uploadGrantStoreOrNull(): BrowserUploadGrantStore = uploadGrantStore

    /** Shared selection store used for `selectionSequence` continuity. */
    fun selectionStoreOrNull(): BrowserSelectionStore = selectionStore

    /** Shared task feedback store so selection/task receipts keep one state across UI and session. */
    fun taskFeedbackStoreOrNull(): BrowserTaskFeedbackStore = taskFeedbackStore

    /** Shared page-state tracker so UI callbacks and session execution read one document state. */
    fun pageStateTrackerOrNull(): BrowserPageStateTracker<WebView> = pageStateTracker

    /**
     * Creates a new page surface from the session's application-context factory. An adopting
     * activity must use this for pages it adds so no WebView captures an activity-wrapped context.
     */
    fun createPageSurface(): WebView {
        assertMainThread()
        return pageFactory.create()
    }

    fun advancedControllerOrNull(): BrowserAdvancedController? { executor(); return advancedController }

    /**
     * Releases the page-level resources of a surface the window destroys itself. A surface that
     * belongs to this session was created by this session's factory, so the window must not keep
     * its script handlers alive after the WebView is gone.
     */
    fun releasePageSurface(view: WebView) {
        pageFactory.release(view)
    }

    /** The rendering settings that currently apply to this session's pages. */
    fun effectiveRenderingSettings(): BrowserRenderingSettings = renderingPolicy.effective()

    /** True while the session keeps its own rendering override on top of the user baseline. */
    fun hasRenderingOverride(): Boolean = renderingPolicy.hasOverride()

    /**
     * Applies the AI desktop preset (desktop user agent, wide layout, whole-page fit) to this
     * session. The user switch decides whether an AI session starts with the preset at all, and
     * that decision is taken once per session: switching the switch later never changes the
     * shape of the session that is already running. An override the AI already customized is
     * never reset, and the user's own settings stay untouched. Safe to call before the first
     * surface exists.
     */
    fun enterAiDesktopRenderingPreset() {
        if (renderingPolicy.isAiPresetEvaluated()) return
        val enabled = BrowserRenderingPreferences.readAiDesktopDefault(
            BrowserRuntimeSettings.preferences(appContext))
        val applied = renderingPolicy.evaluateAiDesktopPreset(enabled) ?: return
        applyRenderingToAllPages(applied)
    }

    /**
     * Applies one rendering snapshot to every live page of this session. An evicted tab owns no
     * surface; the page factory applies the effective settings again when it is restored.
     */
    fun applyRenderingSettings(settings: BrowserRenderingSettings) {
        assertMainThread()
        val applied = mutableSetOf<WebView>()
        pageManager.all.forEach { page ->
            page.content?.let { surface ->
                applied += surface
                runCatching { pageFactory.applyRendering(surface, settings) }
            }
        }
        // The session's own surface is covered by the page set, but it may not be listed there
        // before the session was opened for the first time.
        host.surfaceOrNull()?.takeIf { it !in applied }?.let { surface ->
            runCatching { pageFactory.applyRendering(surface, settings) }
        }
        executor?.onRenderingSettingsChanged()
        uiHost?.onRenderingPolicyChanged()
    }

    private fun applyRenderingToAllPages(settings: BrowserRenderingSettings) =
        applyRenderingSettings(settings)

    /**
     * Applies a rendering snapshot to one surface of this session. The window uses it so a
     * session-owned page keeps the session factory as its single rendering owner.
     */
    fun applyRenderingToSurface(view: WebView, settings: BrowserRenderingSettings) {
        assertMainThread()
        runCatching { pageFactory.applyRendering(view, settings) }
    }

    /**
     * Reloads a surface of this session so that the viewport normalization of the current shape
     * applies. Returns true when the surface was navigated, false when it still needs a reload.
     */
    fun reloadSurface(view: WebView): Boolean {
        assertMainThread()
        return pageFactory.reload(view)
    }

    /**
     * Records that a new document started on a session surface so the session factory clears
     * any pending forced navigation for that surface.
     */
    fun onDocumentStarted(view: WebView) {
        pageFactory.onDocumentStarted(view)
    }

    /**
     * Runs a rendering command against this session's policy. The AI writes the session policy
     * only; the user's long-term settings are never changed by a tool call.
     */
    fun executeRenderingCommand(args: JSONObject, authorized: () -> Boolean): JSONObject =
        BrowserRenderingCommand(
            read = { renderingPolicy.effective() },
            write = { renderingPolicy.writeAi(it) },
            apply = { applyRenderingToAllPages(it) },
        ).execute(args, authorized)

    /**
     * Stores a rendering snapshot the user changed while this session is running. The session
     * override keeps the whole effective snapshot, so the AI's other fields survive the change.
     */
    fun writeUserRenderingSettings(settings: BrowserRenderingSettings): Boolean {
        assertMainThread()
        return renderingPolicy.writeAi(settings)
    }

    internal fun controlApprovalHost(): BrowserControlApprovalCoordinator.Host =
        object : BrowserControlApprovalCoordinator.Host {
            override fun identity() = executor?.currentUploadPageIdentity()
            override val aiEnabled get() = BrowserRuntimeSettings.preferences(appContext)
                .getBoolean(BrowserRuntimeSettings.KEY_AI_ENABLED, BrowserRuntimeSettings.DEFAULT_AI_ENABLED)
            override val owner get() = lifecycleController.snapshot().owner
            override val lifecycle get() = lifecycleController.snapshot().lifecycle
            override val controlTransferPending get() = uiHost?.controlTransferPending == true
            override fun presentationContext() = appContext
            override fun showForeground(summary: String, onDecision: (Boolean) -> Unit) = false
            override fun grantAfterVerifiedApproval(): Boolean {
                assertMainThread()
                if (lifecycle != com.dshbox.browser.api.BrowserLifecycle.ACTIVE || owner != BrowserOwner.HUMAN ||
                    identity() == null || controlTransferPending) return false
                val preferences = BrowserRuntimeSettings.preferences(appContext)
                val wasEnabled = aiEnabled
                if (!preferences.edit().putBoolean(BrowserRuntimeSettings.KEY_AI_ENABLED, true).commit()) {
                    preferences.edit().putBoolean(BrowserRuntimeSettings.KEY_AI_ENABLED, wasEnabled).apply()
                    return false
                }
                if (!aiEnabled) return false
                executor?.invalidateBrowserEvents()
                val snapshot = lifecycleController.handToAi()
                publishStatus(snapshot)
                scheduleIdle(snapshot)
                return snapshot.owner == BrowserOwner.AI
            }
        }

    private inline fun <T> assertMainThen(block: () -> T): T {
        assertMainThread()
        return block()
    }

    fun setUiHost(host: BrowserSessionUiHost?) {
        uiHost = host
    }

    /**
     * Binds the session-side page host. The mounted window activates tabs through the UI host, so
     * the background session and the window share one page set and one capacity budget.
     */
    private fun bindPageHost() {
        pageController.refreshProtectionSignals = { refreshPageProtection() }
        pageController.bindHost(object : BrowserPageSetController.Host<WebView> {
            override fun createSurface(): WebView = pageFactory.create()

            override fun installSurface(surface: WebView) {
                // A mounted window owns the page-level chrome and dialog handling; the session
                // owns them while no window is mounted.
                val mounted = uiHost
                if (mounted != null) {
                    mounted.installMountedCallbacks(surface)
                } else {
                    installSessionCallbacks(surface)
                }
                executor?.attachActionGate(surface)
            }

            override fun prepareSurface(surface: WebView): Boolean = host.setActiveSurface(surface)

            override fun releaseSurface(surface: WebView, pageId: String) {
                // Drop every page-level binding of the reclaimed surface, but never end the
                // session: the tab keeps its metadata and can be restored later.
                pageStateTracker.remove(surface)
                dismissPendingDialogs(surface, pageId.takeIf { it.isNotBlank() })
                if (pageId.isNotBlank()) {
                    executor?.invalidatePageBrowserEvents(pageId)
                    pageProtection.clear(pageId)
                }
                BrowserVisualScript.remove(surface)
                pageFactory.release(surface)
                runCatching { surface.stopLoading() }
                runCatching { surface.webChromeClient = null }
                runCatching { surface.webViewClient = android.webkit.WebViewClient() }
                uiHost?.releasePageSurface(surface, pageId)
                runCatching { (surface.parent as? android.view.ViewGroup)?.removeView(surface) }
                runCatching { surface.destroy() }
            }

            override fun activateTab(pageId: String, restoredUrl: String?): Boolean {
                val mounted = uiHost?.activatePage(pageId, restoredUrl) ?: false
                if (mounted) {
                    // The window already performed the full activation, including the identity
                    // refresh; only the manager's active pointer still has to follow.
                    pageManager.switchTo(pageId)
                    return true
                }
                // Without a mounted window the session tracks the active tab itself.
                val page = pageManager.page(pageId) ?: return false
                val surface = page.content ?: return false
                if (!host.setActiveSurface(surface)) return false
                pageManager.switchTo(pageId)
                refreshActivePageIdentity(surface, restoredUrl)
                return true
            }

            override fun loadInitialUrl(surface: WebView, url: String?) {
                pageStateTracker.begin(surface, url ?: "about:blank")
                if (url != null) surface.loadUrl(url) else surface.loadUrl("about:blank")
            }

            override fun loadRestoredUrl(surface: WebView, url: String) {
                // A restored tab is a fresh document: the old identity and node references are
                // invalid, so the document generation advances before the reload.
                pageStateTracker.begin(surface, url)
                executor?.onDocumentStarted()
                advancedController?.onPageChanged(url)
                surface.loadUrl(url)
            }
        })
    }

    /** Reports a page-set failure to the user through the mounted window. */
    private fun reportPageFailure(failure: BrowserPageFailure) {
        val res = when (failure) {
            BrowserPageFailure.PAGE_LIMIT -> R.string.browser_pages_limit
            BrowserPageFailure.CAPACITY_BUSY -> R.string.browser_pages_busy
            BrowserPageFailure.PAGE_ERROR -> R.string.browser_page_error
        }
        uiHost?.onPageFailure(res)
    }

    /**
     * Recomputes the protection signals before an eviction decision. A tab with a pending
     * dialog, an upload grant, an event subscription or an active capture keeps its surface.
     */
    fun refreshPageProtection() {
        val dialogPageIds = pendingDialogDismissals.keys.mapNotNull { view ->
            pageManager.all.firstOrNull { it.content === view }?.id
        }.toSet()
        val capturePageId = host.surfaceOrNull()?.let { view ->
            pageManager.all.firstOrNull { it.content === view }?.id
        }
        // Every live event subscription protects its page, over all event kinds.
        val subscribedPageIds = runCatching { executor?.eventSubscribedPageIds() }.getOrNull().orEmpty()
        val observedPageIds = runCatching { executor?.observedPageIds() }.getOrNull().orEmpty()
        pageController.refreshProtection(
            pendingDialogPageIds = dialogPageIds,
            capturePageId = capturePageId,
            probe = object : BrowserPageProtectionProbe {
                override fun hasEventSubscription(pageId: String): Boolean = pageId in subscribedPageIds

                override fun isObserved(pageId: String): Boolean = pageId in observedPageIds

                override fun hasUploadBinding(pageId: String): Boolean =
                    uploadGrantStore.grantsForPage(pageId).isNotEmpty()
            },
        )
    }

    /** Opens the session on the main thread and creates the initial page in the shared page set. */
    fun open(owner: BrowserOwner): BrowserSnapshot {
        assertMainThread()
        // Reparent must first cancel/complete any in-flight capture on the same surface.
        host.beforeReparent = { prepareReparent() }
        generation += 1
        val wasActive = host.lifecycleController.snapshot().lifecycle ==
            com.dshbox.browser.api.BrowserLifecycle.ACTIVE
        val snapshot = host.open(owner)
        val view = host.surface()
        if (pageManager.all.none { it.content === view }) {
            pageManager.add(view)
            pageStateTracker.begin(view, "about:blank")
            installSessionCallbacks(view)
        }
        executor().attachActionGate(view)
        // A background session (no mounted window) is not visible; this enables idle release and
        // prevents a false visible/running status. An adopting window later sets visible true.
        // Preserve the tracked visibility for an already-active session; only a fresh session is
        // forced background. Never derive visibility from mount state: a mounted-but-stopped window
        // is still background.
        val settled = host.lifecycleController.setVisible(if (wasActive) sessionVisible else false)
        sessionVisible = settled.visible
        publishStatus(settled)
        scheduleIdle(settled)
        return settled
    }

    /** Updates session visibility (window mount/unmount) and reschedules idle release. */
    fun setVisible(visible: Boolean): BrowserSnapshot {
        assertMainThread()
        sessionVisible = visible
        val snapshot = host.lifecycleController.setVisible(visible)
        publishStatus(snapshot)
        scheduleIdle(snapshot)
        return snapshot
    }

    /**
     * Keeps page state, URL and the advanced controller's document identity current while the
     * session runs without an activity, so background CDP targets the right document. When an
     * activity adopts the surface it may replace these clients; the shared controller still
     * receives URL/identity from the session's own callbacks until then.
     */
    private fun installSessionCallbacks(view: WebView) {
        view.setDownloadListener(android.webkit.DownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            val scheme = runCatching { android.net.Uri.parse(url).scheme }.getOrNull()?.lowercase(java.util.Locale.ROOT)
            if (scheme != "http" && scheme != "https") return@DownloadListener
            val snapshot = host.lifecycleController.snapshot()
            val aiEnabled = BrowserRuntimeSettings.preferences(appContext)
                .getBoolean(BrowserRuntimeSettings.KEY_AI_ENABLED, BrowserRuntimeSettings.DEFAULT_AI_ENABLED)
            // Never loosen website-triggered downloads: only an authorized AI session with an
            // expected download event may start one (same claim path as the mounted activity).
            if (!aiEnabled || snapshot.lifecycle != com.dshbox.browser.api.BrowserLifecycle.ACTIVE ||
                snapshot.owner != com.dshbox.browser.api.BrowserOwner.AI
            ) return@DownloadListener
            val pageId = pageManager.all.firstOrNull { it.content === view }?.id ?: return@DownloadListener
            val claim = executor?.claimBrowserEventExpectation(pageId, "download") ?: return@DownloadListener
            val cookie = runCatching { android.webkit.CookieManager.getInstance().getCookie(url) }.getOrNull()
            val name = android.webkit.URLUtil.guessFileName(url, contentDisposition, mimeType)
            val request = BrowserDownloadRequest(url, name, cookie, userAgent = userAgent?.take(1024))
            try {
                ioExecutor.execute {
                    val started = runCatching {
                        claim.executeIfValid { BrowserDownloadsManager.getInstance(appContext).start(request) }
                    }.getOrNull()
                    // Report any real side effect (even a failed start) with the sanitized URL, so
                    // the AI is not left unaware of a download that actually began.
                    if (started != null) {
                        val safe = BrowserPageStateTracker.publicUrl(url)
                        mainHandler.post {
                            executor?.publishBrowserEvent("download", pageId, JSONObject()
                                .put("url", safe.value ?: JSONObject.NULL).put("downloadId", started.id)
                                .put("state", started.state.name.lowercase(java.util.Locale.ROOT)))
                        }
                    }
                }
            } catch (_: java.util.concurrent.RejectedExecutionException) { }
        })
        view.webChromeClient = object : android.webkit.WebChromeClient() {
            override fun onJsAlert(target: WebView?, url: String?, message: String?, result: android.webkit.JsResult?): Boolean {
                return handleSessionDialog(target, "alert", message, null, result, null)
            }

            override fun onJsConfirm(target: WebView?, url: String?, message: String?, result: android.webkit.JsResult?): Boolean {
                return handleSessionDialog(target, "confirm", message, null, result, null)
            }

            override fun onJsPrompt(
                target: WebView?, url: String?, message: String?, defaultValue: String?,
                result: android.webkit.JsPromptResult?,
            ): Boolean {
                return handleSessionDialog(target, "prompt", message, defaultValue, result, result)
            }

            override fun onJsBeforeUnload(
                target: WebView?, url: String?, message: String?, result: android.webkit.JsResult?,
            ): Boolean {
                return handleSessionDialog(target, "beforeunload", message, null, result, null)
            }

            override fun onCreateWindow(
                target: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: android.os.Message?,
            ): Boolean = handleCreateWindow(target, isUserGesture, resultMsg)

            override fun onShowFileChooser(
                target: WebView?,
                filePathCallback: android.webkit.ValueCallback<Array<android.net.Uri>>?,
                fileChooserParams: android.webkit.WebChromeClient.FileChooserParams?,
            ): Boolean {
                // Native chooser requires a visible window; the session never fakes a selection.
                filePathCallback?.onReceiveValue(null)
                return true
            }
        }
        view.webViewClient = object : android.webkit.WebViewClient() {
            override fun onRenderProcessGone(
                target: WebView,
                detail: android.webkit.RenderProcessGoneDetail,
            ): Boolean = handleSessionRendererGone(target)

            override fun onPageStarted(target: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                // A new document invalidates any pending JS dialog so page JS cannot stay blocked.
                dismissPendingDialogs(target)
                pageStateTracker.pageStarted(target, url, target.url)
                // The new document starts with the currently registered scripts, so a viewport
                // script that joined after the previous document needs no forced navigation.
                pageFactory.onDocumentStarted(target)
                // Only the active page may advance the global executor document generation or the
                // shared CDP/advanced identity; a background page finishing navigation must not
                // invalidate the active page's references or action gate.
                if (host.surfaceOrNull() === target) {
                    executor?.onDocumentStarted()
                    advancedController?.onDocumentStarted(url)
                }
            }

            override fun onPageFinished(target: WebView, url: String?) {
                pageStateTracker.pageFinished(target, url, target.url, "complete")
                pageManager.update(target, target.title.orEmpty(), target.url.orEmpty())
                if (host.surfaceOrNull() === target) advancedController?.updatePageUrl(url)
            }

            override fun onReceivedError(
                target: WebView,
                request: android.webkit.WebResourceRequest,
                error: android.webkit.WebResourceError,
            ) {
                if (request.isForMainFrame) {
                    pageStateTracker.mainFrameError(target, request.url.toString(), target.url, error.errorCode)
                }
            }

            override fun onReceivedHttpError(
                target: WebView,
                request: android.webkit.WebResourceRequest,
                errorResponse: android.webkit.WebResourceResponse,
            ) {
                if (request.isForMainFrame) {
                    pageStateTracker.mainFrameHttpStatus(
                        target, request.url.toString(), target.url, errorResponse.statusCode,
                    )
                }
            }
        }
    }

    /**
     * Restores session-owned page callbacks after an adopting activity tears down its window,
     * clearing activity-bound Chrome/download/touch listeners so no destroyed activity is retained.
     */
    fun restoreSessionCallbacks() {
        assertMainThread()
        // Every page that a window may have touched carries activity-bound listeners; restore all
        // of them to session-owned callbacks (including a real download listener, never null).
        pageManager.all.forEach { page ->
            // An evicted tab owns no surface; its callbacks are installed again on restore.
            val view = page.content ?: return@forEach
            runCatching { view.webChromeClient = null }
            runCatching { view.setOnTouchListener(null) }
            installSessionCallbacks(view)
            executor?.attachActionGate(view)
        }
    }

    /** Disposes the affected surface without treating unrelated pages as renderer failures. */
    private fun handleSessionRendererGone(target: WebView): Boolean {
        assertMainThread()
        val page = pageManager.all.firstOrNull { it.content === target }
        if (page == null) {
            runCatching { (target.parent as? android.view.ViewGroup)?.removeView(target) }
            pageFactory.release(target)
            runCatching { target.destroy() }
            return true
        }
        if (pageManager.size > 1) {
            // The controller removes the dead tab and restores an evicted successor when the
            // dead tab was the active one.
            val outcome = pageController.close(page.id)
            if (outcome.executed) {
                uiHost?.onPagesChanged()
                publishStatus(host.lifecycleController.snapshot())
                return true
            }
        }
        close(BrowserCloseReason.RENDERER_GONE)
        return true
    }

    /**
     * Settles a JS dialog through the executor's one-use `javascript_dialog` event expectation.
     * Only the active page under AI ownership with a matching expectation publishes; anything else
     * (closed/background/no expectation/no UI publish) cancels immediately so page JS never blocks
     * and the AI never auto-accepts an unexpected dialog.
     */
    private fun handleSessionDialog(
        view: WebView?,
        dialogType: String,
        message: String?,
        defaultValue: String?,
        result: android.webkit.JsResult?,
        promptResult: android.webkit.JsPromptResult?,
    ): Boolean {
        val target = view ?: return false
        val jsResult = result ?: return false
        val pageId = pageManager.all.firstOrNull { it.content === target }?.id
        val aiOwned = host.lifecycleController.snapshot().owner == com.dshbox.browser.api.BrowserOwner.AI
        val expected = pageId != null && executor?.hasBrowserEventExpectation(pageId, "javascript_dialog") == true
        if (!aiOwned || host.surfaceOrNull() !== target || pageId == null || !expected) {
            runCatching { jsResult.cancel() }
            return true
        }
        val settled = java.util.concurrent.atomic.AtomicBoolean(false)
        lateinit var dismissPending: () -> Unit
        val resolver: (String, String?) -> Boolean = { decision, promptText ->
            if (!settled.compareAndSet(false, true)) {
                false
            } else {
                pendingDialogDismissals[target]?.remove(dismissPending)
                runCatching {
                    if (promptResult != null) {
                        if (decision == "prompt") promptResult.confirm(promptText.orEmpty()) else promptResult.cancel()
                    } else if (decision == "accept") {
                        jsResult.confirm()
                    } else {
                        jsResult.cancel()
                    }
                }.isSuccess
            }
        }
        dismissPending = {
            if (settled.compareAndSet(false, true)) {
                runCatching { jsResult.cancel() }
                pendingDialogDismissals[target]?.remove(dismissPending)
            }
        }
        pendingDialogDismissals.getOrPut(target) { linkedSetOf() }.add(dismissPending)
        val payload = JSONObject().put("dialog", JSONObject()
            .put("dialogType", dialogType)
            .put("message", message.orEmpty().take(512))
            .apply { if (dialogType == "prompt") put("promptDefault", defaultValue.orEmpty().take(512)) })
        if (executor?.publishBrowserDialog(pageId, payload, resolver) == null) dismissPending()
        return true
    }

    /**
     * Cancels pending session JS dialog resolvers so page JS is not left blocked. A non-null
     * [target] dismisses only that view's dialogs (ordinary navigation); null dismisses all
     * (page switch, control revoke, session close) so other pages' resolvers are not disturbed.
     */
    /**
     * Shared new-window handler for both the session chrome client and the mounted activity chrome.
     *
     * A human-owned window with a real user gesture opens a real new tab and shows it right away.
     * An expected AI window stays in the background: the parent page keeps the foreground and the
     * manager's active pointer, so the AI never loses the page it is working on.
     *
     * JS auto-open is enabled in BrowserPageFactory so a gesture-less `window.open()` reaches this
     * callback; it is still strictly rejected unless it matches an active AI session with a one-use
     * expectation or a visible, human-owned real user gesture.
     */
    fun handleCreateWindow(
        target: WebView?,
        isUserGesture: Boolean,
        resultMsg: android.os.Message?,
    ): Boolean {
        assertMainThread()
        val parent = target ?: return false
        val message = resultMsg ?: return false
        if (pageManager.size >= BrowserPageManager.MAX_PAGES) {
            reportPageFailure(BrowserPageFailure.PAGE_LIMIT)
            return false
        }
        val parentPage = pageManager.all.firstOrNull { it.content === parent } ?: return false
        val snapshot = host.lifecycleController.snapshot()
        if (snapshot.lifecycle != com.dshbox.browser.api.BrowserLifecycle.ACTIVE) return false
        val parentActive = host.surfaceOrNull() === parent
        val automationEnabled = BrowserRuntimeSettings.preferences(appContext)
            .getBoolean(BrowserRuntimeSettings.KEY_AI_ENABLED, BrowserRuntimeSettings.DEFAULT_AI_ENABLED)
        val claim = if (snapshot.owner == com.dshbox.browser.api.BrowserOwner.AI &&
            parentActive && automationEnabled
        ) {
            executor?.claimBrowserEventExpectation(parentPage.id, "new_window")
        } else {
            null
        }
        val decision = BrowserPopupPolicy.decide(
            owner = snapshot.owner,
            automationEnabled = automationEnabled,
            activePage = parentActive,
            hasExpectedClaim = claim != null,
            userGesture = isUserGesture,
            pageCount = pageManager.size,
            maxPages = BrowserPageManager.MAX_PAGES,
            visible = snapshot.visible,
            sessionActive = snapshot.lifecycle == com.dshbox.browser.api.BrowserLifecycle.ACTIVE,
        )
        if (decision == BrowserPopupDecision.REJECT) return false
        // A background popup still needs its own live surface; reclaim one when the budget is full.
        if (!pageController.makeRoom(keepPageId = parentPage.id)) {
            reportPageFailure(BrowserPageFailure.CAPACITY_BUSY)
            return false
        }
        val child = runCatching { pageFactory.create() }.getOrNull() ?: run {
            reportPageFailure(BrowserPageFailure.PAGE_ERROR)
            return false
        }
        if (runCatching { installSessionCallbacks(child) }.isFailure) {
            pageFactory.release(child)
            runCatching { child.destroy() }
            reportPageFailure(BrowserPageFailure.PAGE_ERROR)
            return false
        }
        // A human gesture opens a visible tab; an AI popup joins the tab list in the background.
        val background = decision == BrowserPopupDecision.AI_EXPECTED
        val page = pageManager.add(child, activate = !background) ?: run {
            pageFactory.release(child)
            runCatching { child.destroy() }
            reportPageFailure(BrowserPageFailure.PAGE_LIMIT)
            return false
        }
        uiHost?.onPagesChanged()
        var transportRef: WebView.WebViewTransport? = null
        fun rollback() {
            // Clear the transport first so a queued WebViewTransport message never reads a
            // destroyed child after this rollback.
            runCatching { transportRef?.webView = null }
            pageManager.close(page.id)
            uiHost?.onPagesChanged()
            pageStateTracker.remove(child)
            // The window must drop its own page-level state for the child before it is destroyed,
            // so no upload activation or page state of the window survives the rollback.
            runCatching { uiHost?.releasePageSurface(child, page.id) }
            pageFactory.release(child)
            runCatching { child.destroy() }
            if (!background) {
                // The parent must be visible again after a failed human new-window: the window UI,
                // the host surface and the manager pointer all return to it.
                parentPage.content?.let { surface ->
                    pageManager.switchTo(parentPage.id)
                    if (uiHost != null) {
                        runCatching { uiHost?.activatePage(parentPage.id, null) }
                    } else {
                        runCatching { host.setActiveSurface(surface) }
                        refreshActivePageIdentity(surface)
                    }
                }
            }
        }
        // Never steal the active parent surface or manager active pointer for a background popup.
        if (background) pageManager.switchTo(parentPage.id)
        // While a window is mounted, hand the child the activity's callbacks (creation stays
        // session-owned/app-context; detach restores session callbacks over all pages).
        uiHost?.let { host ->
            if (runCatching { host.installMountedCallbacks(child) }.isFailure) {
                rollback()
                reportPageFailure(BrowserPageFailure.PAGE_ERROR)
                return false
            }
        }
        if (runCatching { executor?.attachActionGate(child) }.isFailure) {
            rollback()
            reportPageFailure(BrowserPageFailure.PAGE_ERROR)
            return false
        }
        val transport = message.obj as? WebView.WebViewTransport
        if (transport == null) {
            rollback()
            reportPageFailure(BrowserPageFailure.PAGE_ERROR)
            return false
        }
        transportRef = transport
        if (runCatching {
                transport.webView = child
                pageStateTracker.begin(child, "about:blank")
            }.isFailure
        ) {
            rollback()
            reportPageFailure(BrowserPageFailure.PAGE_ERROR)
            return false
        }
        // Revalidate the live AI authorization before showing the window: a cancelled/retaken
        // session, disabled automation, expired claim or switched parent must not receive a window.
        if (background) {
            val now = host.lifecycleController.snapshot()
            val automationNow = BrowserRuntimeSettings.preferences(appContext)
                .getBoolean(BrowserRuntimeSettings.KEY_AI_ENABLED, BrowserRuntimeSettings.DEFAULT_AI_ENABLED)
            if (now.lifecycle != com.dshbox.browser.api.BrowserLifecycle.ACTIVE ||
                now.owner != com.dshbox.browser.api.BrowserOwner.AI ||
                now.sessionGeneration != snapshot.sessionGeneration ||
                now.controlGeneration != snapshot.controlGeneration ||
                !automationNow || claim?.isValid() != true || host.surfaceOrNull() !== parent
            ) {
                rollback()
                return false
            }
        } else {
            // A human new window becomes the visible tab before the transport is committed, so the
            // user sees the new page immediately. With a mounted window the window owns the
            // activation: a refusal must roll the whole new tab back.
            val mounted = uiHost
            if (mounted != null) {
                if (!mounted.activatePage(page.id)) {
                    rollback()
                    reportPageFailure(BrowserPageFailure.PAGE_ERROR)
                    return false
                }
                pageManager.switchTo(page.id)
            } else {
                // Without a mounted window the session tracks the active tab itself and the
                // window adopts it later.
                if (!host.setActiveSurface(child)) {
                    rollback()
                    reportPageFailure(BrowserPageFailure.PAGE_ERROR)
                    return false
                }
                pageManager.switchTo(page.id)
                refreshActivePageIdentity(child)
            }
        }
        // Commit the window, then require the event to be announced. A new window that cannot be
        // published (claim expired/revoked, identity changed) is not accepted: roll it back so the
        // AI never sees an eventless window, and a failed send never leaves a false success event.
        if (runCatching { message.sendToTarget() }.isFailure) {
            rollback()
            reportPageFailure(BrowserPageFailure.PAGE_ERROR)
            return false
        }
        if (background) {
            val published = runCatching {
                executor?.publishBrowserEvent("new_window", parentPage.id, JSONObject().put("newPageId", page.id))
            }.getOrNull()
            if (published == null) {
                rollback()
                return false
            }
        }
        return true
    }

    private fun dismissPendingDialogs(target: WebView? = null, knownPageId: String? = null) {
        val targetPageId = knownPageId ?: target?.let { view ->
            pageManager.all.firstOrNull { it.content === view }?.id
        }
        if (targetPageId != null) {
            executor?.dismissBrowserDialogsForPage(targetPageId)
        } else if (target == null) {
            executor?.dismissAllBrowserDialogs()
        }
        val pending = if (target == null) {
            pendingDialogDismissals.values.flatMap { it.toList() }.also { pendingDialogDismissals.clear() }
        } else {
            pendingDialogDismissals.remove(target)?.toList().orEmpty()
        }
        pending.forEach { dismissal -> runCatching { dismissal.invoke() } }
    }

    fun loadUrl(url: String): Boolean {
        assertMainThread()
        val view = host.surfaceOrNull() ?: return false
        dismissPendingDialogs(view)
        pageStateTracker.begin(view, url, view.url)
        executor().onDocumentStarted()
        advancedController?.onDocumentStarted(url)
        advancedController?.updatePageUrl(url)
        view.loadUrl(url)
        return true
    }

    fun close(reason: BrowserCloseReason = BrowserCloseReason.AI_CLOSE): BrowserSnapshot {
        assertMainThread()
        if (lifecycleController.snapshot().lifecycle == com.dshbox.browser.api.BrowserLifecycle.CLOSED) {
            // The session is already gone, so its rendering override is gone with it.
            renderingPolicy.discard()
            return lifecycleController.snapshot()
        }
        val closingUiHost = uiHost
        uiHost = null
        statusQueries.close()
        // Explicit close is terminal: cancel/release any active capture. The virtual display is
        // released even when the WebView restore fails, so the surface is then force-disposed (the
        // Host terminal teardown ignores the reparent guard) and a new session can be created.
        runCatching { captureCoordinator?.cancelActiveForReparent() }
        generation += 1
        cancelIdle()
        dismissPendingDialogs()
        runCatching { captureCoordinator?.close() }
        captureCoordinator = null
        runCatching { advancedController?.close() }
        advancedController = null
        // Terminal executor shutdown before dropping the reference: detach the action gate and push
        // a disabled authorization state so pending waits, event resolvers and thumbnail timers are
        // cancelled instead of retaining the old view through late callbacks.
        executor?.let { ex ->
            runCatching { ex.detachActionGate() }
            runCatching { ex.updateAuthorizationState(host.lifecycleController.snapshot(), enabled = false) }
            runCatching { ex.invalidateBrowserEvents() }
        }
        executor = null
        runCatching { ioExecutor.shutdownNow() }
        // Reclaim session-owned transient resources; persistent task/selection history is kept.
        runCatching { uploadApprovalNotice.cancel() }
        runCatching { uploadGrantStore.revokeAll(android.os.SystemClock.elapsedRealtime()) }
        runCatching { taskFeedbackStore.close() }
        // Destroy each page once; the host owns (and destroys) its current surface.
        val currentSurface = host.surfaceOrNull()
        pageManager.all.mapNotNull { it.content }
            .filter { it !== currentSurface }
            .forEach {
                pageFactory.release(it)
                runCatching { it.destroy() }
            }
        // The current surface outlives the page set for a moment: the host destroys it with the
        // session, so its script is only released here.
        currentSurface?.let { pageFactory.release(it) }
        pageManager.clear()
        // The session ends here, so its rendering override ends with it. The next session starts
        // from the user's own settings again.
        renderingPolicy.discard()
        val snapshot = host.close(reason)
        BrowserSessionGatewayRegistry.clear(this)
        BrowserSessionHostRegistry.clear(host)
        publishStatus(snapshot)
        closingUiHost?.onSessionClosed(reason)
        return snapshot
    }

    override fun execute(requestJson: String, callback: (String) -> Unit) {
        val current = executor
        if (current == null) {
            val id = runCatching { JSONObject(requestJson).optString("requestId") }.getOrDefault("")
            callback(commandResponse(id, "CLOSED", false, "CLOSED").toString())
            return
        }
        current.execute(requestJson, callback)
    }

    override fun cancel(requestId: String, callback: (String) -> Unit) {
        executor?.cancel(requestId, callback)
            ?: callback(commandResponse(requestId, "CLOSED", false, "CLOSED").toString())
    }

    override fun cancelWait(requestId: String, code: String): Boolean =
        executor?.cancelWait(requestId, code) ?: false

    private fun executor(): BrowserCommandExecutor {
        executor?.let { return it }
        val enabled = { BrowserRuntimeSettings.preferences(appContext)
            .getBoolean(BrowserRuntimeSettings.KEY_AI_ENABLED, BrowserRuntimeSettings.DEFAULT_AI_ENABLED) }
        val controller = BrowserAdvancedController(
            context = appContext,
            debugEnabled = BrowserRuntimeSettings.preferences(appContext)
                .isAdvancedDebugEnabled(),
            networkMutationEnabled = BrowserRuntimeSettings.preferences(appContext)
                .getBoolean(BrowserRuntimeSettings.KEY_NETWORK_MUTATION_ENABLED, false),
        )
        advancedController = controller
        val virtualDisplay = BrowserVirtualDisplayCapture(host.window())
        val coordinator = BrowserScreenshotCaptureCoordinator(
            primary = BrowserScreenshotCaptureSource { deadline, callback ->
                val view = host.surfaceOrNull()
                if (view == null) {
                    callback(BrowserScreenshotCaptureResult(
                        null, BrowserScreenshotCaptureContract.VIRTUAL_DISPLAY_UNAVAILABLE,
                    ))
                    BrowserScreenshotCaptureHandle { false }
                } else {
                    val metrics = appContext.resources.displayMetrics
                    virtualDisplay.capture(
                        view,
                        BrowserVirtualDisplayCapture.Request(
                            width = view.width.takeIf { it > 0 } ?: metrics.widthPixels,
                            height = view.height.takeIf { it > 0 } ?: metrics.heightPixels,
                            densityDpi = metrics.densityDpi,
                            isCurrent = { host.surfaceOrNull() === view },
                        ),
                        deadline,
                        callback,
                    )
                }
            },
            fallback = BrowserScreenshotCaptureSource { deadline, callback ->
                val view = host.surfaceOrNull()
                val debugEnabled = BrowserRuntimeSettings.preferences(appContext)
                    .isAdvancedDebugEnabled()
                val identity = controller.currentDocumentIdentity()
                val metrics = appContext.resources.displayMetrics
                // Match the primary's session viewport: background pages have no layout size yet.
                val expectedWidth = view?.width?.takeIf { it > 0 } ?: metrics.widthPixels
                val expectedHeight = view?.height?.takeIf { it > 0 } ?: metrics.heightPixels
                val failureCode = when {
                    !debugEnabled -> BrowserScreenshotCaptureContract.DEBUG_REQUIRED
                    view == null -> "CLOSED"
                    identity == null -> "IDENTITY_CHANGED"
                    expectedWidth <= 0 || expectedHeight <= 0 -> "VIEWPORT_UNAVAILABLE"
                    else -> null
                }
                if (failureCode != null) {
                    val debugRequired = failureCode == BrowserScreenshotCaptureContract.DEBUG_REQUIRED
                    callback(BrowserScreenshotCaptureResult(
                        null,
                        failureCode,
                        if (debugRequired) {
                            BrowserScreenshotOutcome(
                                attempts = listOf(BrowserScreenshotAttempt(
                                    BrowserScreenshotCaptureContract.FALLBACK_BACKEND, failureCode,
                                )),
                                userActionRequired = true,
                            )
                        } else {
                            BrowserScreenshotOutcome()
                        },
                    ))
                    BrowserScreenshotCaptureHandle { false }
                } else {
                    virtualDisplay.captureWithRenderer(
                        view!!,
                        BrowserVirtualDisplayCapture.Request(expectedWidth, expectedHeight, metrics.densityDpi) {
                            host.surfaceOrNull() === view && controller.currentDocumentIdentity() == identity
                        },
                        deadline,
                        BrowserScreenshotCaptureSource { renderDeadline, rendererCallback ->
                    controller.captureBackgroundScreenshot(
                        expectedUrl = view.url.orEmpty(),
                        expectedDocumentIdentity = identity!!,
                        expectedPixelWidth = expectedWidth,
                        expectedPixelHeight = expectedHeight,
                        deadlineElapsedMillis = renderDeadline,
                    ) { result ->
                        // The controller invokes this on its own executor thread; decode, re-verify
                        // and deliver on the main thread where the coordinator/executor expect it.
                        mainHandler.post {
                            val screenshot = result.screenshot
                            if (screenshot == null) {
                                rendererCallback(BrowserScreenshotCaptureResult(null, result.code))
                                return@post
                            }
                            val debugStillOn = BrowserRuntimeSettings.preferences(appContext)
                                .isAdvancedDebugEnabled()
                            val expired = android.os.SystemClock.elapsedRealtime() >= deadline
                            val bytes = screenshot.pngBytes
                            var bitmap: android.graphics.Bitmap? = null
                            val code = try {
                                when {
                                    expired -> "DEADLINE_EXPIRED"
                                    !debugStillOn -> BrowserScreenshotCaptureContract.DEBUG_REQUIRED
                                    host.surfaceOrNull() !== view || controller.currentDocumentIdentity() != identity ->
                                        "IDENTITY_CHANGED"
                                    !com.dshbox.browser.devtools.CdpViewportRaster.matchesNativeViewport(
                                        expectedWidth, expectedHeight, screenshot.viewportWidth, screenshot.viewportHeight,
                                        metrics.density) -> "CLIPPED_VIEWPORT"
                                    !BrowserBackgroundCaptureGate.validPng(bytes, screenshot.viewportWidth, screenshot.viewportHeight) ->
                                        "PIXEL_READ_FAILED"
                                    else -> {
                                        val decoded = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                                        if (decoded == null || decoded.width != screenshot.viewportWidth ||
                                            decoded.height != screenshot.viewportHeight
                                        ) {
                                            decoded?.recycle()
                                            "PIXEL_READ_FAILED"
                                        } else {
                                            bitmap = decoded
                                            "OK"
                                        }
                                    }
                                }
                            } finally {
                                bytes.fill(0)
                            }
                            rendererCallback(BrowserScreenshotCaptureResult(bitmap, code))
                        }
                    }
                    BrowserScreenshotCaptureHandle { false }
                        },
                        callback,
                    )
                }
            },
            debugEnabled = {
                BrowserRuntimeSettings.preferences(appContext)
                    .isAdvancedDebugEnabled()
            },
            recoverPrimaryRestore = { virtualDisplay.recoverRestore() },
        )
        val created = BrowserCommandExecutor(
            windowHost = host.window(),
            lifecycle = { host.lifecycleController },
            webView = { host.surfaceOrNull() },
            actionGate = actionGate,
            automationEnabled = enabled,
            capture = { deadline, callback -> captureSession(deadline, callback) },
            captureDetailed = BrowserScreenshotRouter(
                foreground = { host.snapshot().visible && host.window().hasWindowFocus() },
                native = BrowserScreenshotCaptureSource { deadline, callback ->
                    captureSession(deadline) { bitmap, code ->
                        callback(BrowserScreenshotCaptureResult(bitmap, code))
                    }
                    BrowserScreenshotCaptureHandle { false }
                },
                background = coordinator,
            ),
            publish = { snapshot -> publishStatus(snapshot) },
            loadUrl = { url -> loadUrl(url) },
            closeSession = { close() },
            executePage = { action, args -> sessionPageCommand(action, args) },
            executeFile = { action, args, deadline, authorized, callback ->
                if (uiHost?.executeFile(action, args, deadline, authorized, callback) != true) {
                    sessionFileCommand(action, args, deadline, authorized, callback)
                }
            },
            executeUpload = { request, identity, token, authorized, callback ->
                if (uiHost?.executeUpload(request, identity, token, authorized, callback) != true) {
                    sessionUploadCommand(request, identity, authorized, callback)
                }
            },
            // Grant state uses the monotonic clock everywhere; never mix in wall time here.
            invalidateUploadTask = { taskId ->
                uploadGrantStore.revokeTask(taskId, android.os.SystemClock.elapsedRealtime())
            },
            executeAdvanced = { family, args, deadline, authorized, callback ->
                if (family == "selection") {
                    // Persistent selection/task feedback is not an advanced-debug capability.
                    callback(sessionSelectionCommand(args, authorized))
                } else if (family == "debug" && args.optString("action") == "rendering") {
                    // Rendering belongs to the session policy, so a headless session and a mounted
                    // window answer from the same state.
                    callback(executeRenderingCommand(args, authorized))
                } else if (uiHost?.executeAdvanced(family, args, deadline, authorized, callback) != true) {
                    sessionAdvancedCommand(family, args, deadline, authorized, callback)
                }
            },
            selectionSequence = { selectionStore.currentSequence() },
            pageState = { host.surfaceOrNull()?.let(pageStateTracker::state) },
            scheduleIdle = { snapshot -> scheduleIdle(snapshot) },
            onAiToolActivity = { uiHost?.onAiToolActivity() },
            activePageId = { pageManager.activePageId },
            visualSurfaceAvailable = { host.window().hasWindowFocus() },
            performNavigation = { action -> sessionNavigation(action) },
            pauseMutatingDispatch = { uiHost?.controlTransferPending == true },
            commitSameDocument = { view, before, after -> pageStateTracker.sameDocumentCommitted(view, before, after) },
        )
        captureCoordinator = coordinator
        executor = created
        return created
    }

    private fun sessionPageCommand(action: String, args: JSONObject): BrowserPageCommandResult {
        uiHost?.executePage(action, args)?.let { return it }
        return when (action) {
            "list" -> pageController.listResult()
            "new" -> {
                val url = args.optString("url").takeIf { it.isNotBlank() }
                val outcome = pageController.new(url)
                if (!outcome.executed) reportPageFailure(outcome.code.toPageFailure())
                pageResult(outcome.code, contextChanged = outcome.contextChanged, executed = outcome.executed)
            }
            "switch" -> {
                val pageId = args.optString("pageId")
                if (pageManager.all.none { it.id == pageId }) {
                    return pageResult("PAGE_NOT_FOUND", contextChanged = false, executed = false)
                }
                val outcome = pageController.switchTo(pageId)
                if (!outcome.executed) reportPageFailure(outcome.code.toPageFailure())
                pageResult(outcome.code, contextChanged = outcome.contextChanged, executed = outcome.executed)
            }
            "close" -> {
                val pageId = args.optString("pageId")
                if (pageManager.all.none { it.id == pageId }) {
                    return pageResult("PAGE_NOT_FOUND", contextChanged = false, executed = false)
                }
                if (pageManager.size <= 1) {
                    return pageResult("LAST_PAGE", contextChanged = false, executed = false)
                }
                val outcome = pageController.close(pageId)
                if (!outcome.executed) reportPageFailure(outcome.code.toPageFailure())
                pageResult(outcome.code, contextChanged = outcome.contextChanged, executed = outcome.executed)
            }
            else -> BrowserPageCommandResult("INVALID_ARGUMENT", false, JSONObject())
        }
    }

    /** Maps a page command error code onto the message the user sees. */
    private fun String.toPageFailure(): BrowserPageFailure = when (this) {
        "PAGE_LIMIT" -> BrowserPageFailure.PAGE_LIMIT
        BrowserPageSetController.PAGE_CAPACITY_BUSY -> BrowserPageFailure.CAPACITY_BUSY
        else -> BrowserPageFailure.PAGE_ERROR
    }

    private fun pageResult(
        code: String,
        contextChanged: Boolean,
        executed: Boolean = true,
    ): BrowserPageCommandResult {
        uiHost?.onPagesChanged()
        return BrowserPageCommandResult(code, executed, pageController.listData(), contextChanged)
    }

    /**
     * Rebinds advanced/CDP document identity to the newly active page so identical URLs stay isolated per document.
     * A restored tab has no committed document yet, so its last committed URL is used instead.
     */
    private fun refreshActivePageIdentity(view: WebView?, restoredUrl: String? = null) {
        dismissPendingDialogs()
        val url = restoredUrl?.takeIf { it.isNotBlank() } ?: view?.url.orEmpty()
        // A real target switch (new/switch/active-close): invalidate the old CDP target and update URL.
        advancedController?.onPageChanged(url)
        executor?.onDocumentStarted()
    }

    private fun sessionUploadCommand(
        request: BrowserCommandRequest,
        identity: BrowserTaskPageIdentity,
        authorized: () -> Boolean,
        callback: (JSONObject) -> Unit,
    ) {
        when (request.args.optString("action")) {
            "request" -> requestBackgroundUpload(request, identity, authorized, callback)
            "list", "status" -> {
                val approvalId = request.args.optString("approvalId")
                val now = android.os.SystemClock.elapsedRealtime()
                val grant = uploadGrantStore.list(
                    approvalId, request.taskId.orEmpty(), identity, now,
                )
                if (grant == null) {
                    callback(uploadResult("UPLOAD_GRANT_NOT_FOUND", false))
                } else {
                    callback(uploadResult("OK", false, uploadGrantListData(
                        grant = grant,
                        nowMillis = now,
                        includeFiles = request.args.optString("action") == "list",
                    )))
                }
            }
            "cancel" -> {
                val approvalId = request.args.optString("approvalId")
                val grant = uploadGrantStore.cancel(
                    approvalId, request.taskId.orEmpty(), identity, android.os.SystemClock.elapsedRealtime(),
                )
                callback(if (grant?.state == BrowserUploadGrantState.CANCELLED) {
                    uploadResult("OK", true, JSONObject().put("approvalId", approvalId).put("state", "cancelled"))
                } else uploadResult("UPLOAD_GRANT_NOT_CANCELLABLE", false))
            }
            "activate", "submit" -> callback(uploadResult("UPLOAD_REQUIRES_VISIBLE_UI", false))
            else -> callback(uploadResult("INVALID_ARGUMENT", false))
        }
    }

    /** Prepares the upload grant off the main thread and informs the user without a foreground grab. */
    private fun requestBackgroundUpload(
        request: BrowserCommandRequest,
        identity: BrowserTaskPageIdentity,
        authorized: () -> Boolean,
        callback: (JSONObject) -> Unit,
    ) {
        val taskId = request.taskId ?: run { callback(uploadResult("INVALID_ARGUMENT", false)); return }
        try {
            ioExecutor.execute {
                val sources = runCatching { inspectUploadSources(request.args) }
                mainHandler.post {
                    if (!authorized() || executor?.currentUploadPageIdentity() != identity) {
                        callback(uploadResult("SESSION_REVOKED", false))
                        return@post
                    }
                    val inspected = sources.getOrNull()
                    if (inspected == null) {
                        val code = sources.exceptionOrNull()?.message?.takeIf {
                            it in setOf("UPLOAD_SOURCE_DENIED", "UPLOAD_SIZE_LIMIT", "UPLOAD_ACCEPT_MISMATCH")
                        }
                            ?: "UPLOAD_SOURCE_DENIED"
                        callback(uploadResult(code, false))
                        return@post
                    }
                    val origin = uploadOrigin(host.surfaceOrNull()?.url) ?: run {
                        callback(uploadResult("UPLOAD_PAGE_UNAVAILABLE", false))
                        return@post
                    }
                    val types = request.args.optJSONArray("acceptTypes")?.let { array ->
                        (0 until array.length()).map { array.getString(it).lowercase(java.util.Locale.ROOT) }
                    }.orEmpty()
                    // One notice surface owns one approval at a time: reject a second concurrent
                    // pending grant instead of overwriting the sole notification and orphaning the
                    // first when it is later cancelled.
                    if (uploadGrantStore.activeWaitingApproval(android.os.SystemClock.elapsedRealtime()) != null) {
                        callback(uploadResult("UPLOAD_BUSY", false))
                        return@post
                    }
                    val grant = uploadGrantStore.create(
                        taskId = taskId,
                        identity = identity,
                        origin = origin,
                        summary = request.args.optString("summary"),
                        acceptTypes = types,
                        multiple = request.args.optBoolean("multiple", false),
                        sources = inspected,
                        nowMillis = android.os.SystemClock.elapsedRealtime(),
                    )
                    if (grant == null) {
                        callback(uploadResult("UPLOAD_BUSY", false))
                        return@post
                    }
                    if (!uploadApprovalNotice.show(grant)) {
                        // No notification surface means the user has no way to learn of the pending
                        // approval; fail closed instead of leaving an invisible grant.
                        uploadGrantStore.deny(
                            grant.id, BrowserUploadGrantState.CANCELLED,
                            android.os.SystemClock.elapsedRealtime(),
                        )
                        callback(uploadResult("UPLOAD_APPROVAL_UNAVAILABLE", false))
                        return@post
                    }
                    callback(uploadResult("OK", true, JSONObject()
                        .put("state", "awaiting_approval").put("approvalId", grant.id)
                        .put("pageId", identity.pageId).put("documentGeneration", identity.documentGeneration)
                        .put("fileCount", inspected.size).put("bytesTotal", inspected.sumOf { it.size })
                        .put("expiresInMs", BrowserUploadPolicy.GRANT_TTL_MILLIS)))
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            callback(uploadResult("UPLOAD_BUSY", false))
        }
    }

    private fun inspectUploadSources(args: JSONObject): List<BrowserUploadSource> {
        val workspace = File(appContext.filesDir.canonicalFile, "user-data")
        val paths = args.getJSONArray("paths")
        require(paths.length() in 1..BrowserUploadPolicy.MAX_FILES) { "INVALID_ARGUMENT" }
        val relativePaths = (0 until paths.length()).map { paths.getString(it) }
        require(relativePaths.distinct().size == relativePaths.size) { "INVALID_ARGUMENT" }
        val types = args.optJSONArray("acceptTypes")?.let { array ->
            (0 until array.length()).map { array.getString(it).lowercase(java.util.Locale.ROOT) }
        }.orEmpty()
        val sources = relativePaths.map { path ->
            val source = BrowserUploadPolicy.inspect(workspace, path) { }
                ?: error("UPLOAD_SOURCE_DENIED")
            require(BrowserUploadPolicy.accepts(source.mimeType, source.name, types)) { "UPLOAD_ACCEPT_MISMATCH" }
            source
        }
        require(sources.sumOf { it.size } <= BrowserUploadPolicy.MAX_TOTAL_BYTES) { "UPLOAD_SIZE_LIMIT" }
        return sources
    }

    private fun uploadOrigin(rawUrl: String?): String? = runCatching {
        val uri = java.net.URI(rawUrl ?: return null)
        if (uri.scheme !in setOf("http", "https") || uri.host.isNullOrBlank() || uri.rawUserInfo != null) return null
        "${uri.scheme}://${uri.host}${if (uri.port >= 0) ":${uri.port}" else ""}".take(512)
    }.getOrNull()

    private fun sessionAdvancedCommand(
        family: String,
        args: JSONObject,
        deadlineElapsedMillis: Long,
        authorized: () -> Boolean,
        callback: (JSONObject) -> Unit,
    ) {
        val controller = advancedController
        if (controller == null) {
            callback(failClosed("CLOSED"))
            return
        }
        controller.executeAi(family, args, deadlineElapsedMillis, authorized) { result ->
            if (result.optString("code") == "CLOSED" || result.has("executed")) callback(result)
            else callback(result)
        }
    }

    /** Session-owned selection/comment/task-feedback execution; never debug-gated. */
    private fun sessionSelectionCommand(args: JSONObject, authorized: () -> Boolean): JSONObject {
        fun only(vararg names: String): Boolean = args.keys().asSequence().all { it in names }
        fun fail(code: String) = JSONObject().put("code", code).put("executed", false).put("data", JSONObject())
        val now = android.os.SystemClock.elapsedRealtime()
        if (!authorized()) return fail("SESSION_REVOKED")
        val snapshot = host.lifecycleController.snapshot()
        if (snapshot.lifecycle != com.dshbox.browser.api.BrowserLifecycle.ACTIVE) return fail("CLOSED")
        if (!BrowserRuntimeSettings.preferences(appContext)
                .getBoolean(BrowserRuntimeSettings.KEY_AI_ENABLED, BrowserRuntimeSettings.DEFAULT_AI_ENABLED)
        ) return fail("AUTOMATION_DISABLED")
        val sessionGeneration = snapshot.sessionGeneration
        val action = args.optString("action")
        when (action) {
            "task_pending" -> {
                val cursor = args.opt("afterSequence")
                val destination = args.opt("destinationSessionKey")
                if (!only("action", "afterSequence", "destinationSessionKey") || cursor !is Int && cursor !is Long ||
                    args.optLong("afterSequence") < 0 || destination !is String
                ) return fail("INVALID_ARGUMENT")
                return taskFeedbackStore.pending(args.optLong("afterSequence"), sessionGeneration, destination)
            }
            "task_claim", "task_admit" -> {
                if (args.length() != 5 ||
                    !only("action", "feedbackId", "destinationSessionKey", "requestId", "payloadDigest")
                ) return fail("INVALID_ARGUMENT")
                return if (action == "task_claim") taskFeedbackStore.claim(args, sessionGeneration)
                else taskFeedbackStore.admit(args, sessionGeneration)
            }
            "task_receipt" -> {
                if (args.length() != 5 ||
                    !only("action", "feedbackId", "destinationSessionKey", "requestId", "deliveryCode")
                ) return fail("INVALID_ARGUMENT")
                return taskFeedbackStore.receipt(args, sessionGeneration)
            }
            "claim", "admit" -> {
                if (args.length() != 5 ||
                    !only("action", "selectionId", "destinationSessionKey", "requestId", "payloadDigest")
                ) return fail("INVALID_ARGUMENT")
                return if (action == "claim") selectionStore.claim(args, now) else selectionStore.admit(args, now)
            }
            "receipt" -> {
                if (args.optString("destinationSessionKey").isBlank() ||
                    !only("action", "selectionId", "destinationSessionKey", "deliveryCode", "requestId", "imageIncluded")
                ) return fail("INVALID_ARGUMENT")
                return selectionStore.recordReceipt(args, sessionGeneration, now)
            }
            "pending" -> {
                val cursor = args.opt("afterSequence")
                if (!only("action", "afterSequence", "destinationSessionKey") ||
                    (args.has("destinationSessionKey") && args.opt("destinationSessionKey") !is String) ||
                    (cursor != null && ((cursor !is Int && cursor !is Long) || args.optLong("afterSequence") < 0))
                ) return fail("INVALID_ARGUMENT")
                return selectionStore.pending(args.optLong("afterSequence", 0), sessionGeneration, now,
                    args.optString("destinationSessionKey"))
            }
            "list" -> {
                if (args.length() != 1 || !only("action")) return fail("INVALID_ARGUMENT")
                return selectionStore.list(now)
            }
        }
        if (args.length() != 1 || args.opt("action") !is String) return fail("INVALID_ARGUMENT")
        return selectionStore.execute(action, sessionGeneration, now)
    }

    /** Real background `browser_file` path: identical manager + request shape, no path bypass. */
    private fun sessionFileCommand(
        action: String,
        args: JSONObject,
        deadlineElapsedMillis: Long,
        authorized: () -> Boolean,
        callback: (JSONObject) -> Unit,
    ) {
        val url = args.optString("url")
        // Snapshot WebView state on the main thread before dispatching to the IO thread.
        val userAgent = host.surfaceOrNull()?.settings?.userAgentString
        try {
            ioExecutor.execute {
                // Re-check authorization and deadline on the IO thread right before touching storage.
                if (!authorized() || android.os.SystemClock.elapsedRealtime() >= deadlineElapsedMillis) {
                    callback(fileResult("SESSION_REVOKED", false))
                    return@execute
                }
                callback(runFileCommand(action, url, userAgent, args))
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            callback(fileResult("BUSY", false))
        }
    }

    private fun runFileCommand(action: String, url: String, userAgent: String?, args: JSONObject): JSONObject {
        val manager = BrowserDownloadsManager.getInstance(appContext)
        return runCatching {
            if (action == "list") {
                val page = manager.list(args.optInt("limit", 20), args.optString("beforeId").takeIf { it.isNotBlank() })
                fileResult("OK", false, JSONObject()
                    .put("items", org.json.JSONArray().apply { page.items.forEach { put(downloadJson(it)) } })
                    .put("nextCursor", page.nextCursor ?: JSONObject.NULL)
                    .put("truncated", page.truncated))
            } else {
                if (action !in setOf("start", "cancel", "status")) {
                    return@runCatching fileResult("UNSUPPORTED", false)
                }
                var cancelAccepted = false
                val item = when (action) {
                    "start" -> {
                        val cookie = runCatching { android.webkit.CookieManager.getInstance().getCookie(url) }.getOrNull()
                        manager.start(BrowserDownloadRequest(
                            url = url,
                            suggestedFileName = args.optString("suggestedFileName").takeIf { it.isNotBlank() },
                            cookieHeader = cookie,
                            userAgent = userAgent,
                        ))
                    }
                    "cancel" -> {
                        cancelAccepted = manager.cancel(args.getString("id"))
                        manager.find(args.getString("id"))
                    }
                    else -> manager.find(args.getString("id"))
                }
                when {
                    item == null -> fileResult("NOT_FOUND", false)
                    action == "cancel" && !cancelAccepted ->
                        fileResult("NOT_CANCELLABLE", false, JSONObject().put("item", downloadJson(item)))
                    else -> fileResult(
                        if (action == "start" && item.state == BrowserDownloadState.FAILED) {
                            item.errorCode ?: "DOWNLOAD_FAILED"
                        } else "OK",
                        action == "start" && item.state != BrowserDownloadState.FAILED || action == "cancel",
                        JSONObject().put("item", downloadJson(item)),
                    )
                }
            }
        }.getOrElse { fileResult("DOWNLOAD_FAILED", false) }
    }

    private fun fileResult(code: String, executed: Boolean, data: JSONObject = JSONObject()) = JSONObject()
        .put("code", code).put("executed", executed).put("data", data)

    private fun downloadJson(item: BrowserDownloadItem): JSONObject = JSONObject()
        .put("id", item.id).put("state", item.state.name)
        .put("fileName", item.fileName ?: JSONObject.NULL)
        .put("bytesReceived", item.bytesReceived).put("totalBytes", item.totalBytes ?: JSONObject.NULL)
        .put("mimeType", item.mimeType ?: JSONObject.NULL).put("artifactPath", item.artifactPath ?: JSONObject.NULL)
        .put("errorCode", item.errorCode ?: JSONObject.NULL).put("updatedAtMillis", item.updatedAtMillis)

    private fun sessionNavigation(action: String): Boolean {
        val view = host.surfaceOrNull() ?: return false
        val expected = when (action) {
            "back" -> if (view.canGoBackOrForward(-1)) view.url else return false
            "forward" -> if (view.canGoBackOrForward(1)) view.url else return false
            "reload" -> view.url
            else -> return false
        }
        pageStateTracker.begin(view, expected, view.url)
        executor?.onDocumentStarted()
        when (action) {
            "back" -> view.goBackOrForward(-1)
            "forward" -> view.goBackOrForward(1)
            // A viewport script that joined after the current document was created needs a new
            // navigation, so the reload goes through the session factory.
            "reload" -> if (!pageFactory.reload(view)) view.reload()
        }
        return true
    }

    private fun captureSession(deadlineElapsedMillis: Long, callback: (android.graphics.Bitmap?, String) -> Unit) {
        if (uiHost?.capture(deadlineElapsedMillis, callback) == true) return
        callback(null, "CAPTURE_REQUIRES_VISIBLE_UI")
    }

    private fun scheduleIdle(snapshot: BrowserSnapshot) {
        cancelIdle()
        if (snapshot.lifecycle != com.dshbox.browser.api.BrowserLifecycle.ACTIVE || snapshot.visible) return
        val deadline = com.dshbox.browser.api.BrowserIdlePolicy(snapshot.idleTimeoutMillis)
            .closeDeadline(snapshot) ?: return
        mainHandler.postDelayed(idleRunnable, (deadline - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(1L))
    }

    /**
     * A queued idle runnable re-checks the live snapshot instead of trusting the deadline it was
     * posted with, so a session that became visible or took new activity is not closed by stale
     * work; a genuinely due session closes with the IDLE_TIMEOUT reason.
     */
    private fun onIdleTick() {
        val snapshot = host.lifecycleController.expireIfNeeded()
        if (snapshot.lifecycle == com.dshbox.browser.api.BrowserLifecycle.CLOSING) {
            close(snapshot.closeReason)
        } else {
            scheduleIdle(snapshot)
        }
    }

    private fun cancelIdle() {
        mainHandler.removeCallbacks(idleRunnable)
    }

    private fun publishStatus(snapshot: BrowserSnapshot) {
        val automationEnabled = BrowserRuntimeSettings.preferences(appContext)
            .getBoolean(BrowserRuntimeSettings.KEY_AI_ENABLED, BrowserRuntimeSettings.DEFAULT_AI_ENABLED)
        // Keep the action gate and executor authorization mirror in step with the published status;
        // then publish identically to the mounted activity (mirror + prefs + ACTION_STATUS).
        actionGate.update(snapshot, automationEnabled)
        executor?.updateAuthorizationState(snapshot, automationEnabled)
        statusPublisher.publish(snapshot)
    }

    private fun uploadResult(code: String, executed: Boolean?, data: JSONObject = JSONObject()) = JSONObject()
        .put("code", code).put("executed", executed ?: JSONObject.NULL).put("data", data)

    private fun failClosed(code: String): JSONObject = JSONObject()
        .put("code", code).put("executed", false).put("data", JSONObject())

    private fun assertMainThread() {
        check(Looper.myLooper() == Looper.getMainLooper()) { "BrowserSessionGateway must use the main thread" }
    }

    /** Returns false to abort a reparent while a capture still holds the WebView. */
    private fun prepareReparent(): Boolean {
        // Synchronously cancel and restore any active capture before the WebView is reparented.
        // No active capture returns true; a failed restore returns false so the caller aborts.
        return captureCoordinator?.cancelActiveForReparent() ?: true
    }
}

/** Process-level handle to the background session gateway, scoped to the :browser process. */
internal object BrowserSessionGatewayRegistry {
    @Volatile
    private var active: BrowserSessionGateway? = null

    fun install(gateway: BrowserSessionGateway) {
        active = gateway
    }

    fun current(): BrowserSessionGateway? = active

    fun clear(gateway: BrowserSessionGateway) {
        if (active === gateway) active = null
    }
}

/**
 * Shared upload grant list/status payload: all client-required fields plus TTL, and the approved
 * fileIds once the grant is ready. Kept pure so the wire shape is unit-testable.
 */
internal fun uploadGrantListData(
    grant: BrowserUploadGrant,
    nowMillis: Long,
    includeFiles: Boolean,
): JSONObject {
    val data = JSONObject()
        .put("approvalId", grant.id)
        .put("state", grant.state.wireName)
        .put("expiresInMs", (grant.expiresAtMillis - nowMillis).coerceAtLeast(0L))
    if (includeFiles &&
        grant.state in setOf(BrowserUploadGrantState.READY, BrowserUploadGrantState.CHOOSER_PENDING)
    ) {
        data.put("files", org.json.JSONArray().apply {
            grant.staged.forEach { file ->
                put(JSONObject()
                    .put("fileId", file.fileId).put("name", file.name)
                    .put("mimeType", file.mimeType).put("size", file.size))
            }
        })
    }
    return data
}
