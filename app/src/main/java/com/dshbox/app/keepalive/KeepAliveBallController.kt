package com.dshbox.app.keepalive

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.net.Uri
import android.os.LocaleList
import android.os.SystemClock
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import androidx.compose.runtime.snapshotFlow
import com.dshbox.app.DshApp
import com.dshbox.app.MainActivity
import com.dshbox.app.R
import com.dshbox.app.remote.DshConversationStore
import com.dshbox.app.sandbox.DshState
import com.dshbox.app.sandbox.SandboxState
import com.dshbox.app.service.NotificationAction
import com.dshbox.app.service.SandboxService
import com.dshbox.app.service.notificationActions
import com.dshbox.app.ui.theme.AppKeepAliveState
import com.dshbox.app.ui.theme.AppLocaleState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 悬浮球控制器：进程级单例、幂等装配。
 *
 * 装配期监听悬浮球开关；面板展开时隐藏球、贴同侧屏缘，内容来自：
 * - 沙箱/DSH 状态流（状态行与动作胶囊）；
 * - [DshConversationStore]（会话列表、转录、流式回复）；
 * - [PreviewFrameSource]（虚拟屏预览，独立低帧率通道）。
 *
 * 关闭路径只有两条：未固定时点面板外（全屏承接层）；固定时点右上角叉号。
 */
object KeepAliveBallController {

    /** 虚拟屏预览帧源：null 表示不可用，面板不显示预览页签。 */
    interface PreviewFrameSource {
        fun isAvailable(): Boolean
        suspend fun latestFrame(): Bitmap?
    }

    @Volatile
    private var conversationStore: DshConversationStore? = null

    @Volatile
    private var previewFrameSource: PreviewFrameSource? = null

    fun setConversationStore(store: DshConversationStore?) {
        conversationStore = store
    }

    fun setPreviewFrameSource(source: PreviewFrameSource?) {
        previewFrameSource = source
    }

    @Volatile
    private var installed = false

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private lateinit var appContext: Context

    private var ballView: FloatingBallView? = null
    private var panelView: KeepAlivePanelView? = null

    private var panelCatcher: View? = null
    private var panelParams: WindowManager.LayoutParams? = null
    private var panelPinned = false
    private var sessionsMode = false

    /** 展开前的面板几何（收起时还原）；展开只改面板内部布局，不动悬浮窗位置。 */
    private var savedPanelGeometry: PanelExpandPolicy.Geometry? = null

    private var statusJob: Job? = null
    private var contentJob: Job? = null
    private var previewJob: Job? = null

    @Volatile
    private var overlayPromptSent = false

    private var lastOutsideCloseAt = 0L

    private val prefs: SharedPreferences
        get() = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun install(context: Context) {
        if (!installed) {
            installed = true
            appContext = context.applicationContext
            scope.launch {
                snapshotFlow { AppKeepAliveState.floatingBall }.collect { syncOverlay() }
            }
        } else {
            scope.launch { syncOverlay() }
        }
    }

    fun requestOverlayPermissionIfNeeded(activity: Activity) {
        ensureOverlayPermissionRequested(activity)
    }

    private fun ensureOverlayPermissionRequested(context: Context) {
        if (!AppKeepAliveState.floatingBall) return
        if (Settings.canDrawOverlays(context)) return
        if (overlayPromptSent) return
        overlayPromptSent = true
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}"),
        )
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
            .onFailure { overlayPromptSent = false }
    }

    private fun syncOverlay() {
        if (!AppKeepAliveState.floatingBall) {
            detachBall()
            return
        }
        if (!Settings.canDrawOverlays(appContext)) {
            detachBall()
            ensureOverlayPermissionRequested(appContext)
            return
        }
        attachBall()
    }

    private fun attachBall() {
        if (ballView != null) return
        val wm = windowManager()
        val sizePx = dp(BALL_SIZE_DP).toInt()
        val screenW = OverlayScreen.width(appContext)
        val screenH = OverlayScreen.height(appContext)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = screenW - sizePx - dp(INITIAL_EDGE_GAP_DP).toInt()
            y = (screenH * INITIAL_VERTICAL_FRACTION).toInt()
        }
        val view = FloatingBallView(appContext, wm, onBallClick = ::onBallClick)
        runCatching { wm.addView(view, params) }
            .onFailure { android.util.Log.w(TAG, "keepalive: addView failed: ${it.message}") }
            .onSuccess {
                ballView = view
                view.setExpanded(false)
            }
    }

    private fun detachBall() {
        closePanel()
        ballView?.let { view ->
            view.cancelAnimation()
            runCatching { windowManager().removeView(view) }
        }
        ballView = null
    }

    private fun onBallClick() {
        if (panelView != null) {
            closePanel()
            return
        }
        if (SystemClock.elapsedRealtime() - lastOutsideCloseAt < OUTSIDE_CLOSE_GRACE_MS) return
        showPanel()
    }

    private fun showPanel() {
        val ball = ballView ?: return
        val wm = windowManager()
        val strings = localizedContext()
        val screenW = OverlayScreen.width(appContext)
        val screenH = OverlayScreen.height(appContext)
        val ballParams = ball.layoutParams as? WindowManager.LayoutParams
        val ballCenterX = (ballParams?.x ?: 0) + dp(BALL_SIZE_DP) / 2f
        val ballCenterY = (ballParams?.y ?: 0) + dp(BALL_SIZE_DP) / 2f

        ball.setExpanded(true)
        ball.visibility = View.GONE

        val panel = KeepAlivePanelView(appContext)
        val widthPx = panelWidthPx(screenW)
        panel.setPanelWidth(widthPx)
        panel.setContentHeight(panelContentHeightPx())
        panel.setPreviewEmptyText(strings.getString(R.string.keepalive_ball_preview_empty))
        panel.setPinned(false)
        panelPinned = false
        savedPanelGeometry = null
        sessionsMode = false
        val previewAvailable = previewFrameSource?.isAvailable() == true
        // 页签常驻：虚拟屏不可用时仍可切换到空态；本方法仅同步可用性。
        panel.setPreviewAvailable(previewAvailable)
        panel.setTitle(storeState()?.title, clickable = true)

        panel.onPinToggle = { togglePinned(panel) }
        panel.onTabSelected = { index -> onPanelTabSelected(panel, index) }
        panel.onTitleClick = { toggleSessionsMode(panel) }
        panel.onExpandToggle = { expand -> onPanelExpandToggle(panel, expand) }
        panel.onRefreshSessions = { conversationStore?.refreshSessions() }
        panel.onSessionSelected = { sessionId ->
            conversationStore?.selectSession(sessionId)
            sessionsMode = false
            panel.selectTab(TAB_CHAT)
            renderChat(panel)
        }
        panel.onSend = { text ->
            if (conversationStore?.send(text) == true) panel.clearInput()
        }
        panel.onInputVisibilityChanged = { visible -> setPanelFocusable(panel, visible) }
        panel.onResize = { width, height -> onPanelResize(panel, width, height) }
        panel.onDrag = { dx, dy -> movePanel(dx, dy) }

        updateStatus(panel, strings)
        refreshActions(panel, strings, sandboxStateNow())

        val params = WindowManager.LayoutParams(
            widthPx,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = anchorX(ballCenterX, widthPx, screenW)
            y = (ballCenterY - dp(140f)).toInt().coerceIn(
                dp(PANEL_EDGE_GAP_DP).toInt(),
                (screenH - dp(280f)).toInt().coerceAtLeast(dp(PANEL_EDGE_GAP_DP).toInt()),
            )
        }
        panelParams = params
        panel.alpha = 0f
        panel.translationY = dp(8f)

        if (!attachCatcher()) {
            ball.visibility = View.VISIBLE
            ball.setExpanded(false)
            panelParams = null
            return
        }
        runCatching { wm.addView(panel, params) }
            .onFailure {
                android.util.Log.w(TAG, "keepalive: panel addView failed: ${it.message}")
                removeCatcher()
                panelParams = null
                ball.visibility = View.VISIBLE
                ball.setExpanded(false)
            }
            .onSuccess {
                panelView = panel
                panel.post {
                    val h = panel.height.takeIf { it > 0 } ?: dp(240f).toInt()
                    params.y = (ballCenterY - h / 2f).toInt().coerceIn(
                        dp(PANEL_EDGE_GAP_DP).toInt(),
                        (screenH - h - dp(PANEL_EDGE_GAP_DP).toInt())
                            .coerceAtLeast(dp(PANEL_EDGE_GAP_DP).toInt()),
                    )
                    runCatching { wm.updateViewLayout(panel, params) }
                    panel.animate().alpha(1f).translationY(0f).setDuration(140L).start()
                }
                startObservers(panel)
                renderChat(panel)
                // 记住用户上次停的页签：虚拟屏此刻不可用也照样切过去，看“未运行”空态。
                val wantPreview = prefs.getBoolean(PREF_PREVIEW_ENABLED, false)
                panel.selectTab(if (wantPreview) TAB_PREVIEW else TAB_CHAT)
            }
    }

    private fun attachCatcher(): Boolean {
        if (panelPinned) return true
        if (panelCatcher != null) return true
        val catcher = View(appContext).apply {
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            setOnClickListener { onPanelOutsideTouch() }
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.START }
        val added = runCatching { windowManager().addView(catcher, params) }.isSuccess
        if (added) panelCatcher = catcher
        return added
    }

    private fun removeCatcher() {
        panelCatcher?.let { catcher ->
            runCatching { windowManager().removeView(catcher) }
        }
        panelCatcher = null
    }

    private fun startObservers(panel: KeepAlivePanelView) {
        statusJob?.cancel()
        contentJob?.cancel()
        val manager = (appContext as? DshApp)?.container?.sandboxManager
        statusJob = scope.launch {
            if (manager == null) return@launch
            launch { manager.sandboxState.collect { updateStatus(panel, localizedContext()) } }
            launch { manager.dshState.collect { updateStatus(panel, localizedContext()) } }
        }
        contentJob = scope.launch {
            val store = conversationStore ?: return@launch
            var lastRenderAt = 0L
            store.state.collect { snapshot ->
                val now = SystemClock.elapsedRealtime()
                // 流式增量很密：200ms 内的中间态跳过，落定/错误/切换会话立即渲染。
                if (snapshot.streaming && now - lastRenderAt < CONTENT_RENDER_THROTTLE_MS) return@collect
                lastRenderAt = now
                val strings = localizedContext()
                panel.setTitle(
                    if (snapshot.sendFailed) strings.getString(R.string.keepalive_ball_send_failed)
                    else snapshot.title,
                    clickable = true,
                )
                when {
                    sessionsMode -> renderSessions(panel)
                    panel.selectedTab() == TAB_CHAT -> renderChat(panel)
                }
            }
        }
    }

    private fun renderChat(panel: KeepAlivePanelView) {
        if (sessionsMode) return
        val snapshot = storeState() ?: return
        val messages = snapshot.items.map { item ->
            KeepAlivePanelView.Message(
                role = if (item.role == DshConversationStore.ItemRole.USER) 0 else 1,
                text = item.text,
                streaming = item.streaming,
            )
        }
        panel.showMessages(messages, snapshot.streaming)
    }

    private fun renderSessions(panel: KeepAlivePanelView) {
        val cycle = localizedContext()
        val state = storeState()
        val rows = state?.sessions.orEmpty().map { session ->
            KeepAlivePanelView.SessionRow(
                id = session.sessionId,
                label = session.title?.takeIf { it.isNotBlank() }
                    ?: session.sessionId.takeLast(8),
                detail = formatSessionTime(session.updatedAt) + if (session.running) " · ${cycle.getString(R.string.keepalive_ball_session_running)}" else "",
                current = session.sessionId == state?.currentSessionId,
            )
        }
        panel.showSessions(rows)
    }

    private fun toggleSessionsMode(panel: KeepAlivePanelView) {
        sessionsMode = !sessionsMode
        if (sessionsMode) {
            previewJob?.cancel()
            previewJob = null
            panel.setInputVisible(false)
            // 会话列表是对话页的子态：页签高亮收口到「对话」，避免停在虚拟屏。
            if (panel.selectedTab() != TAB_CHAT) panel.selectTab(TAB_CHAT)
            sessionsMode = true
            conversationStore?.refreshSessions()
            renderSessions(panel)
        } else {
            panel.selectTab(TAB_CHAT)
            renderChat(panel)
        }
    }

    private fun onPanelTabSelected(panel: KeepAlivePanelView, index: Int) {
        previewJob?.cancel()
        previewJob = null
        sessionsMode = false
        if (index != TAB_CHAT) panel.setInputVisible(false)
        prefs.edit().putBoolean(PREF_PREVIEW_ENABLED, index == TAB_PREVIEW).apply()
        if (index == TAB_PREVIEW) {
            startPreview(panel)
        } else {
            renderChat(panel)
        }
    }

    /**
     * 虚拟屏预览的展开/收起：展开时把内容区撑到上限并隐藏面板内部控件，预览
     * 填满这扇悬浮窗；展开态仍可挪窗（预览顶部拖动带）与缩放（右下角手柄），
     * 但悬浮窗依旧只是一块面板，不占满整屏。展开不改窗口几何；收起时按展开前
     * 保存的宽高与位置还原，还原值统一夹回屏内，避免展开态缩放过或屏幕变化后
     * 出现 0 高/越界。展开态缩放产生的新尺寸已随手柄拖动写入偏好，下次打开生效。
     */
    private fun onPanelExpandToggle(panel: KeepAlivePanelView, expand: Boolean) {
        if (expand == panel.isExpanded()) return
        val params = panelParams
        if (expand) {
            if (params != null) {
                savedPanelGeometry = PanelExpandPolicy.Geometry(
                    widthPx = params.width,
                    x = params.x,
                    y = params.y,
                    contentHeightPx = panel.contentHeightPx(),
                )
            }
            panel.setContentHeight(dp(PANEL_CONTENT_MAX_DP).toInt())
            panel.setExpanded(true)
            return
        }
        panel.setExpanded(false)
        val saved = savedPanelGeometry
        savedPanelGeometry = null
        val restored = saved?.let {
            PanelExpandPolicy.restoreGeometry(
                saved = it,
                screenW = OverlayScreen.width(appContext),
                screenH = OverlayScreen.height(appContext),
                gapPx = dp(PANEL_EDGE_GAP_DP).toInt(),
                minWidthPx = dp(PANEL_MIN_WIDTH_DP).toInt(),
                maxWidthPx = dp(PANEL_MAX_WIDTH_DP).toInt(),
                minContentHeightPx = dp(PANEL_CONTENT_MIN_DP).toInt(),
                maxContentHeightPx = dp(PANEL_CONTENT_MAX_DP).toInt(),
            )
        } ?: return
        panel.setPanelWidth(restored.widthPx)
        panel.setContentHeight(restored.contentHeightPx)
        if (params == null) return
        params.width = restored.widthPx
        params.x = restored.x
        params.y = restored.y
        runCatching { windowManager().updateViewLayout(panel, params) }
        // 面板总高要等布局产出真实值，y 的最终 clamp 放到布局之后。
        panel.post { clampPanelToScreen(panel) }
    }

    private fun startPreview(panel: KeepAlivePanelView) {
        val source = previewFrameSource ?: return
        panel.showPreview(null)
        previewJob = scope.launch {
            // 固定节拍：按「拍」对表而不是按「取帧完成」对表，取帧耗时不算进间隔。
            var nextBeatAt = SystemClock.elapsedRealtime()
            while (isActive && panelView === panel &&
                !sessionsMode && panel.selectedTab() == TAB_PREVIEW
            ) {
                val bitmap = try {
                    source.latestFrame()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    null
                }
                // 挂起期间可能已经切 tab/进会话/关面板：这一帧不能再覆盖当前内容。
                if (!isActive || sessionsMode || panelView !== panel ||
                    panel.selectedTab() != TAB_PREVIEW
                ) {
                    return@launch
                }
                // null = 本拍没有新帧/被节流：保留上一帧，避免画面闪空。
                if (bitmap != null) panel.showPreview(bitmap)
                val now = SystemClock.elapsedRealtime()
                nextBeatAt = PreviewBeatPolicy.advanceBeat(nextBeatAt, now, PREVIEW_REFRESH_MS)
                delay(PreviewBeatPolicy.remainingDelay(nextBeatAt, now))
            }
        }
    }

    private fun togglePinned(panel: KeepAlivePanelView) {
        if (panelPinned) {
            // 固定态的右上角是「关闭」：只关面板，不再退化成取消固定。
            closePanel()
            return
        }
        panelPinned = true
        panel.setPinned(true)
        // 常驻：撤掉全屏承接层，让下面的应用可正常操作。
        removeCatcher()
    }

    private fun setPanelFocusable(panel: KeepAlivePanelView, focusable: Boolean) {
        val params = panelParams ?: return
        params.flags = if (focusable) {
            params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        } else {
            params.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        }
        params.softInputMode = if (focusable) {
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        } else {
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
        }
        runCatching { windowManager().updateViewLayout(panel, params) }
        val imm = appContext.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        if (focusable) {
            panel.requestFocus()
            panel.inputFieldView().post {
                panel.inputFieldView().requestFocus()
                imm?.showSoftInput(panel.inputFieldView(), InputMethodManager.SHOW_IMPLICIT)
            }
        } else {
            panel.inputFieldView().windowToken?.let { token ->
                imm?.hideSoftInputFromWindow(token, 0)
            }
            panel.clearFocus()
        }
    }

    private fun updateStatus(panel: KeepAlivePanelView, strings: Context) {
        val manager = (appContext as? DshApp)?.container?.sandboxManager
        val sandbox = manager?.sandboxState?.value
        val dsh = manager?.dshState?.value
        val (labelRes, tone) = when {
            dsh == DshState.READY -> R.string.keepalive_ball_status_running to KeepAlivePanelView.StatusTone.RUNNING
            dsh == DshState.STARTING || dsh == DshState.RUNNING ->
                R.string.keepalive_ball_status_starting to KeepAlivePanelView.StatusTone.STARTING
            dsh == DshState.ERROR || sandbox == SandboxState.ERROR ->
                R.string.keepalive_ball_status_error to KeepAlivePanelView.StatusTone.ERROR
            sandbox == SandboxState.RUNNING || sandbox == SandboxState.RECOVERING ->
                R.string.keepalive_ball_status_sandbox_only to KeepAlivePanelView.StatusTone.STOPPED
            sandbox == SandboxState.STARTING || sandbox == SandboxState.INITIALIZING ->
                R.string.keepalive_ball_status_starting to KeepAlivePanelView.StatusTone.STARTING
            else -> R.string.keepalive_ball_status_stopped to KeepAlivePanelView.StatusTone.STOPPED
        }
        panel.setStatus(strings.getString(labelRes), tone)
        refreshActions(panel, strings, sandbox)
    }

    /** 顶部动作胶囊：与通知栏同一状态策略，只换成了 24dp 小图标。 */
    private fun refreshActions(
        panel: KeepAlivePanelView,
        strings: Context,
        state: SandboxState?,
    ) {
        val actions = notificationActions(state ?: SandboxState.UNINITIALIZED).map { action ->
            when (action) {
                NotificationAction.START -> KeepAlivePanelView.IconAction(
                    icon = R.drawable.ic_ball_play,
                    label = strings.getString(R.string.notify_action_start),
                    enabled = true,
                ) { sendServiceAction(SandboxService.ACTION_START_ALL) }

                NotificationAction.RESTART -> KeepAlivePanelView.IconAction(
                    icon = R.drawable.ic_ball_restart,
                    label = strings.getString(R.string.notify_action_restart),
                    enabled = true,
                ) { sendServiceAction(SandboxService.ACTION_RESTART_DSH) }

                NotificationAction.STOP -> KeepAlivePanelView.IconAction(
                    icon = R.drawable.ic_ball_stop,
                    label = strings.getString(R.string.notify_action_stop),
                    enabled = true,
                    destructive = true,
                ) { sendServiceAction(SandboxService.ACTION_STOP_SANDBOX) }
            }
        }
        panel.setHeaderActions(actions)
    }

    private fun sendServiceAction(action: String) {
        val started = runCatching { SandboxService.start(appContext) }.getOrDefault(false)
        if (!started) {
            openApp()
            return
        }
        runCatching {
            appContext.startService(
                Intent(appContext, SandboxService::class.java).setAction(action),
            )
        }.onFailure {
            android.util.Log.w(TAG, "keepalive: action $action failed: ${it.message}")
            openApp()
        }
    }

    private fun openApp() {
        val pending = android.app.PendingIntent.getActivity(
            appContext,
            0,
            Intent(appContext, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE,
        )
        runCatching { pending.send() }
        closePanel()
    }

    /**
     * 缩放手柄拖动：同步更新预览内容高度与悬浮窗尺寸。展开态同样可用
     * （预览随缩放变高变宽，面板仍是那块悬浮窗），保持当前 x、只做屏幕边界
     * clamp，不吸附屏缘、不关闭面板；新尺寸随手写入偏好，作为下次打开的尺寸。
     */
    private fun onPanelResize(panel: KeepAlivePanelView, widthPx: Int, heightPx: Int) {
        val params = panelParams ?: return
        val screenW = OverlayScreen.width(appContext)
        val gap = dp(PANEL_EDGE_GAP_DP).toInt()
        params.width = widthPx
        // 保持当前 x：只做屏幕边界 clamp，不再吸附到左/右屏缘。
        params.x = params.x.coerceIn(gap, (screenW - widthPx - gap).coerceAtLeast(gap))
        panel.setContentHeight(heightPx)
        runCatching { windowManager().updateViewLayout(panel, params) }
        prefs.edit()
            .putFloat(PREF_PANEL_WIDTH_DP, pxToDp(widthPx.toFloat()))
            .putFloat(PREF_PANEL_HEIGHT_DP, pxToDp(panel.contentHeightPx().toFloat()))
            .apply()
        // y 的高度上限等布局产出真实面板高度后再 clamp，用估算值会上下跳动。
        panel.post { clampPanelToScreen(panel) }
    }

    private fun movePanel(dx: Float, dy: Float) {
        val panel = panelView ?: return
        val params = panelParams ?: return
        val screenW = OverlayScreen.width(appContext)
        val screenH = OverlayScreen.height(appContext)
        val gap = dp(PANEL_EDGE_GAP_DP).toInt()
        params.x = (params.x + dx).toInt().coerceIn(gap, (screenW - params.width - gap).coerceAtLeast(gap))
        params.y = (params.y + dy).toInt().coerceIn(gap, (screenH - panel.height - gap).coerceAtLeast(gap))
        runCatching { windowManager().updateViewLayout(panel, params) }
    }

    private fun clampPanelToScreen(panel: KeepAlivePanelView) {
        val params = panelParams ?: return
        val screenH = OverlayScreen.height(appContext)
        val gap = dp(PANEL_EDGE_GAP_DP).toInt()
        params.y = params.y.coerceIn(gap, (screenH - panel.height - gap).coerceAtLeast(gap))
        runCatching { windowManager().updateViewLayout(panel, params) }
    }

    private fun onPanelOutsideTouch() {
        lastOutsideCloseAt = SystemClock.elapsedRealtime()
        closePanel()
    }

    private fun closePanel() {
        statusJob?.cancel(); statusJob = null
        contentJob?.cancel(); contentJob = null
        previewJob?.cancel(); previewJob = null
        panelView?.let { view ->
            setPanelFocusable(view, false)
            runCatching { windowManager().removeView(view) }
        }
        panelView = null
        removeCatcher()
        panelParams = null
        panelPinned = false
        savedPanelGeometry = null
        sessionsMode = false
        ballView?.let { ball ->
            ball.visibility = View.VISIBLE
            ball.setExpanded(false)
        }
    }

    private fun storeState(): DshConversationStore.UiState? = conversationStore?.state?.value

    private fun sandboxStateNow(): SandboxState? = runCatching {
        (appContext as? DshApp)?.container?.sandboxManager?.sandboxState?.value
    }.getOrNull()

    private fun panelWidthPx(screenW: Int): Int {
        val storedDp = prefs.getFloat(PREF_PANEL_WIDTH_DP, PANEL_DEFAULT_WIDTH_DP)
        val px = dp(storedDp).toInt()
        val maxPx = minOf(dp(PANEL_MAX_WIDTH_DP).toInt(), screenW - dp(PANEL_EDGE_GAP_DP * 2).toInt())
        return px.coerceIn(dp(PANEL_MIN_WIDTH_DP).toInt(), maxPx.coerceAtLeast(dp(PANEL_MIN_WIDTH_DP).toInt()))
    }

    private fun panelContentHeightPx(): Int {
        val stored = prefs.getFloat(PREF_PANEL_HEIGHT_DP, PANEL_CONTENT_DEFAULT_DP)
        return dp(stored).toInt().coerceIn(
            dp(PANEL_CONTENT_MIN_DP).toInt(),
            dp(PANEL_CONTENT_MAX_DP).toInt(),
        )
    }

    private fun anchorX(ballCenterX: Float, widthPx: Int, screenW: Int): Int {
        val gap = dp(PANEL_EDGE_GAP_DP).toInt()
        return if (ballCenterX <= screenW / 2f) gap else (screenW - widthPx - gap).coerceAtLeast(gap)
    }

    private fun formatSessionTime(updatedAt: Long): String =
        runCatching {
            java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault())
                .format(java.util.Date(updatedAt))
        }.getOrDefault("")

    private fun localizedContext(): Context {
        val tags = AppLocaleState.currentTag(appContext)
        if (tags.isEmpty()) return appContext
        val config = Configuration(appContext.resources.configuration)
        config.setLocales(LocaleList.forLanguageTags(tags))
        return appContext.createConfigurationContext(config)
    }

    private fun windowManager(): WindowManager =
        appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager

    private fun dp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, appContext.resources.displayMetrics)

    private fun pxToDp(px: Float): Float =
        px / appContext.resources.displayMetrics.density

    private const val TAG = "KeepAliveBall"

    private const val PREFS_NAME = "app_settings"
    private const val PREF_PANEL_WIDTH_DP = "keepalive_panel_width_dp"
    private const val PREF_PANEL_HEIGHT_DP = "keepalive_panel_height_dp"
    private const val PREF_PREVIEW_ENABLED = "keepalive_preview_enabled"

    private const val BALL_SIZE_DP = 48f
    private const val INITIAL_EDGE_GAP_DP = 16f
    private const val INITIAL_VERTICAL_FRACTION = 0.38f
    private const val PANEL_EDGE_GAP_DP = 8f

    private const val PANEL_DEFAULT_WIDTH_DP = 260f
    private const val PANEL_MIN_WIDTH_DP = 200f
    private const val PANEL_MAX_WIDTH_DP = 340f

    private const val PANEL_CONTENT_DEFAULT_DP = 96f
    private const val PANEL_CONTENT_MIN_DP = 64f
    private const val PANEL_CONTENT_MAX_DP = 260f

    private const val TAB_CHAT = 0
    private const val TAB_PREVIEW = 1

    private const val OUTSIDE_CLOSE_GRACE_MS = 300L

    /** 预览固定节拍：与服务端节流间隔一致（取帧耗时不计入间隔）。 */
    private const val PREVIEW_REFRESH_MS = 250L
    private const val CONTENT_RENDER_THROTTLE_MS = 200L
}
