package com.dshbox.app.keepalive

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.DrawableRes
import com.dshbox.app.R
import kotlin.math.abs

/**
 * 悬浮球展开面板：贴边卡片，承载「实时对话 / 虚拟屏」两块内容。
 *
 * 结构：拖动提示 → 头部（状态点 + DSH 状态 + 会话标题 + 小图标动作胶囊 +
 * 图钉）→ 页签（对话 / 虚拟屏，常驻；页签右侧是虚拟屏的展开入口）→
 * 固定高度内容区（转录 / 会话列表 / 预览）→ 输入行（键盘图标展开）→
 * 右下角双轴缩放手柄。
 *
 * 展开态：虚拟屏页签下点展开图标，隐藏拖动提示/头部/页签/输入行，预览填满
 * 整个面板；顶部留一条透明拖动带（只挪窗）、右下角缩放手柄常驻（展开态仍可
 * 缩放），右上角是收起图标；几何（宽高与位置）由控制器负责保存与还原，
 * 本视图只负责内容的显隐与填充。
 *
 * 顶部整片区域可拖动（拖动提示 + 头部，含状态区）；标题点击打开会话列表，
 * 拖动超过阈值后本次手势不再触发点击；动作按钮与图钉保持各自可点击。
 */
class KeepAlivePanelView(context: Context) : FrameLayout(context) {

    enum class StatusTone { RUNNING, STARTING, STOPPED, ERROR }

    data class IconAction(
        @DrawableRes val icon: Int,
        val label: CharSequence,
        val enabled: Boolean,
        val destructive: Boolean = false,
        val onClick: () -> Unit,
    )

    data class Message(val role: Int, val text: String, val streaming: Boolean = false)

    data class SessionRow(
        val id: String,
        val label: String,
        val detail: String,
        val current: Boolean,
    )

    var onDrag: ((dx: Float, dy: Float) -> Unit)? = null
    var onResize: ((widthPx: Int, conversationHeightPx: Int) -> Unit)? = null
    var onPinToggle: (() -> Unit)? = null
    var onTabSelected: ((index: Int) -> Unit)? = null
    var onSessionSelected: ((sessionId: String) -> Unit)? = null
    var onRefreshSessions: (() -> Unit)? = null
    var onSend: ((String) -> Unit)? = null
    var onInputVisibilityChanged: ((visible: Boolean) -> Unit)? = null
    var onTitleClick: (() -> Unit)? = null

    /** 展开/收起请求：参数是目标状态；几何（宽高与位置）由控制器保存与还原。 */
    var onExpandToggle: ((expand: Boolean) -> Unit)? = null

    private val dragHint: View
    private val header: LinearLayout
    private val body: LinearLayout
    private val statusDot: View
    private val statusText: TextView
    private val titleText: TextView
    private val actionPill: LinearLayout
    private val pinButton: ImageButton
    private val tabsRow: LinearLayout
    private val tabChat: TextView
    private val tabPreview: TextView
    private val expandButton: ImageButton
    private val content: FrameLayout
    private val chatScroll: ScrollView
    private val chatList: LinearLayout
    private val sessionsScroll: ScrollView
    private val sessionsList: LinearLayout
    private val previewFrame: FrameLayout
    private val previewImage: ImageView
    private val previewEmpty: TextView
    private val collapseButton: ImageButton
    private val inputRow: LinearLayout
    private val keyboardButton: ImageButton
    private val inputField: EditText
    private val sendButton: ImageButton
    private val resizeHandle: ResizeHandle

    /** 展开态预览顶部的透明拖动带：只挪窗，不抢预览交互。 */
    private val expandDragBand: FrameLayout

    private var preferredWidthPx = dp(PANEL_DEFAULT_WIDTH_DP).toInt()
    private var preferredContentHeightPx = dp(CONTENT_DEFAULT_HEIGHT_DP).toInt()
    private var pinned = false
    private var inputVisible = false
    private var previewAvailable = false
    private var selectedTab = TAB_CHAT
    private var expanded = false

    init {
        background = rounded(CARD_COLOR, 16f, LINE_COLOR)
        clipToOutline = true

        body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            // 底部只留少量呼吸位；缩放手柄是右下角浮层热区，不靠 body padding
            // 占位，收起态固定小间距，反复切换不漂移。
        }
        applyBodyPadding(expanded = false)
        addView(body, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        dragHint = View(context).apply {
            background = rounded(DRAG_HINT_COLOR, 2f, null)
            isClickable = false
            isFocusable = false
        }
        addView(dragHint, LayoutParams(dp(32f).toInt(), dp(4f).toInt()).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            topMargin = dp(5f).toInt()
        })

        header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(30f).toInt()
        }
        statusDot = View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(TONE_RUNNING)
            }
            layoutParams = LinearLayout.LayoutParams(dp(8f).toInt(), dp(8f).toInt()).apply {
                marginEnd = dp(8f).toInt()
            }
        }
        val titleColumn = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        statusText = label(context, 12.5f, TEXT_COLOR).apply {
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        titleText = label(context, 10f, CAPTION_COLOR).apply {
            text = ""
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            // 点击仍走框架的 OnClickListener；拖动手势由拖动检测器吞掉，
            // 超过阈值后不会触发点击。
            setOnClickListener { onTitleClick?.invoke() }
        }
        titleColumn.addView(statusText)
        titleColumn.addView(titleText)
        actionPill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(PILL_BG, 13f, LINE_COLOR)
            setPadding(dp(2f).toInt(), dp(1f).toInt(), dp(2f).toInt(), dp(1f).toInt())
        }
        pinButton = iconButton(R.drawable.ic_ball_pin, context.getString(R.string.keepalive_ball_pin)) {
            onPinToggle?.invoke()
        }
        header.addView(statusDot)
        header.addView(titleColumn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(actionPill)
        header.addView(pinButton, LinearLayout.LayoutParams(dp(26f).toInt(), dp(26f).toInt()).apply {
            marginStart = dp(4f).toInt()
        })
        body.addView(header)

        // 顶部整片区域都可拖：拖动提示与头部各自挂一份同一套检测逻辑；标题是
        // 可点击子视图，也自带一份（DOWN 放行给框架，拖起来后吞掉 UP 以抑制点击）。
        // 动作胶囊与图钉是各自消费触摸的子视图，不受影响。
        dragHint.setOnTouchListener(TopDragDetector())
        header.setOnTouchListener(TopDragDetector())
        titleText.setOnTouchListener(TopDragDetector(consumeDown = false))

        tabsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8f).toInt(), 0, 0)
        }
        tabChat = tabLabel(context.getString(R.string.keepalive_ball_tab_chat), 10.5f)
        tabPreview = tabLabel(context.getString(R.string.keepalive_ball_tab_preview), 10.5f)
        tabsRow.addView(tabChat, LinearLayout.LayoutParams(0, dp(26f).toInt(), 1f))
        tabsRow.addView(tabPreview, LinearLayout.LayoutParams(0, dp(26f).toInt(), 1f).apply {
            marginStart = dp(6f).toInt()
        })
        expandButton = iconButton(
            R.drawable.ic_ball_expand,
            context.getString(R.string.keepalive_ball_preview_expand),
        ) { onExpandToggle?.invoke(true) }.apply { visibility = View.GONE }
        tabsRow.addView(expandButton, LinearLayout.LayoutParams(dp(26f).toInt(), dp(26f).toInt()).apply {
            marginStart = dp(6f).toInt()
        })
        tabChat.setOnClickListener { selectTab(TAB_CHAT) }
        tabPreview.setOnClickListener { selectTab(TAB_PREVIEW) }
        body.addView(tabsRow)

        content = FrameLayout(context)
        chatList = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        chatScroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = true
            scrollBarStyle = ScrollView.SCROLLBARS_INSIDE_INSET
            addView(chatList, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        sessionsList = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        sessionsScroll = ScrollView(context).apply {
            visibility = View.GONE
            isVerticalScrollBarEnabled = true
            addView(sessionsList, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        previewImage = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        previewEmpty = label(context, 11f, CAPTION_COLOR).apply {
            gravity = Gravity.CENTER
            text = ""
        }
        collapseButton = iconButton(
            R.drawable.ic_ball_collapse,
            context.getString(R.string.keepalive_ball_preview_collapse),
        ) { onExpandToggle?.invoke(false) }.apply {
            visibility = View.GONE
            // 预览画面深浅不定：给一枚小底色保证图标可辨，不做大色块。
            background = RippleDrawable(
                ColorStateList.valueOf(RIPPLE_COLOR),
                rounded(PREVIEW_SCRIM_BG, 13f, LINE_COLOR),
                null,
            )
        }
        expandDragBand = FrameLayout(context).apply {
            visibility = View.GONE
            isClickable = false
            isFocusable = false
            // 带体透明，中间放一枚与收起态拖动提示同款的小拖柄，给个可抓的视觉锚点。
            addView(
                View(context).apply { background = rounded(DRAG_HINT_COLOR, 2f, null) },
                LayoutParams(dp(32f).toInt(), dp(4f).toInt()).apply {
                    gravity = Gravity.CENTER
                },
            )
        }
        previewFrame = FrameLayout(context).apply {
            visibility = View.GONE
            background = rounded(PREVIEW_BG, 10f, LINE_COLOR)
            addView(previewImage, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            addView(previewEmpty, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            // 拖动带压在预览上层、收起按钮下层：按钮在自己的区域优先消费触摸，
            // 其余顶部条带用于挪窗，不抢预览画面本身的交互。
            addView(
                expandDragBand,
                LayoutParams(
                    LayoutParams.MATCH_PARENT,
                    dp(PanelExpandPolicy.EXPANDED_DRAG_BAND_DP).toInt(),
                    Gravity.TOP or Gravity.START,
                ),
            )
            addView(
                collapseButton,
                LayoutParams(dp(30f).toInt(), dp(30f).toInt(), Gravity.TOP or Gravity.END).apply {
                    marginEnd = dp(6f).toInt()
                    topMargin = dp(6f).toInt()
                },
            )
        }
        content.addView(chatScroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        content.addView(sessionsScroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        content.addView(previewFrame, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        body.addView(content, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            preferredContentHeightPx,
        ).apply { topMargin = dp(CONTENT_TOP_MARGIN_DP).toInt() })

        // 展开态的挪窗入口：与收起态顶部同一套拖动检测，只回调 onDrag 挪悬浮窗。
        expandDragBand.setOnTouchListener(TopDragDetector())

        inputRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6f).toInt(), 0, 0)
        }
        keyboardButton = iconButton(
            R.drawable.ic_ball_keyboard,
            context.getString(R.string.keepalive_ball_input_open),
        ) { setInputVisible(!inputVisible) }
        inputField = EditText(context).apply {
            visibility = View.GONE
            hint = context.getString(R.string.keepalive_ball_input_hint)
            setTextColor(TEXT_COLOR)
            setHintTextColor(CAPTION_COLOR)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            background = rounded(INPUT_BG, 12f, LINE_COLOR)
            setPadding(dp(10f).toInt(), dp(6f).toInt(), dp(10f).toInt(), dp(6f).toInt())
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_SEND
            maxLines = 3
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND) {
                    submitInput()
                    true
                } else {
                    false
                }
            }
        }
        sendButton = iconButton(
            R.drawable.ic_ball_send,
            context.getString(R.string.keepalive_ball_input_send),
        ) { submitInput() }.apply { visibility = View.GONE }
        inputRow.addView(keyboardButton, LinearLayout.LayoutParams(dp(30f).toInt(), dp(30f).toInt()))
        inputRow.addView(inputField, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = dp(6f).toInt()
        })
        inputRow.addView(sendButton, LinearLayout.LayoutParams(dp(30f).toInt(), dp(30f).toInt()).apply {
            marginStart = dp(4f).toInt()
        })
        body.addView(inputRow)

        resizeHandle = ResizeHandle(context)
        addView(resizeHandle, LayoutParams(
            dp(RESIZE_HANDLE_HOT_DP).toInt(),
            dp(RESIZE_HANDLE_HOT_DP).toInt(),
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.END
        })
        resizeHandle.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    resizeHandle.startX = event.rawX
                    resizeHandle.startY = event.rawY
                    resizeHandle.startWidth = preferredWidthPx
                    resizeHandle.startHeight = preferredContentHeightPx
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val width = (resizeHandle.startWidth + (event.rawX - resizeHandle.startX).toInt())
                        .coerceIn(dp(MIN_WIDTH_DP).toInt(), dp(MAX_WIDTH_DP).toInt())
                    val height = (resizeHandle.startHeight + (event.rawY - resizeHandle.startY).toInt())
                        .coerceIn(
                            dp(CONTENT_MIN_HEIGHT_DP).toInt(),
                            dp(CONTENT_MAX_HEIGHT_DP).toInt(),
                        )
                    if (width != preferredWidthPx || height != preferredContentHeightPx) {
                        preferredWidthPx = width
                        setContentHeight(height)
                        onResize?.invoke(width, height)
                    }
                    true
                }

                else -> true
            }
        }
    }

    fun panelWidthPx(): Int = preferredWidthPx

    fun setPanelWidth(px: Int) {
        preferredWidthPx = px
    }

    fun contentHeightPx(): Int = preferredContentHeightPx

    fun setContentHeight(px: Int) {
        val clamped = px.coerceIn(
            dp(CONTENT_MIN_HEIGHT_DP).toInt(),
            dp(CONTENT_MAX_HEIGHT_DP).toInt(),
        )
        preferredContentHeightPx = clamped
        content.layoutParams = (content.layoutParams as LinearLayout.LayoutParams).apply {
            height = clamped
        }
    }

    fun setStatus(text: CharSequence, tone: StatusTone) {
        statusText.text = text
        (statusDot.background as? GradientDrawable)?.setColor(
            when (tone) {
                StatusTone.RUNNING -> TONE_RUNNING
                StatusTone.STARTING -> TONE_STARTING
                StatusTone.STOPPED -> TONE_STOPPED
                StatusTone.ERROR -> TONE_ERROR
            },
        )
    }

    fun setHeaderActions(actions: List<IconAction>) {
        actionPill.removeAllViews()
        actionPill.visibility = if (actions.isEmpty()) View.GONE else View.VISIBLE
        actions.forEach { action ->
            val button = iconButton(action.icon, action.label.toString()) { action.onClick() }
            button.isEnabled = action.enabled
            if (action.destructive) button.setColorFilter(DANGER_COLOR, PorterDuff.Mode.SRC_IN)
            actionPill.addView(button, LinearLayout.LayoutParams(dp(24f).toInt(), dp(24f).toInt()))
        }
    }

    fun setPinned(value: Boolean) {
        pinned = value
        pinButton.setImageResource(if (value) R.drawable.ic_ball_close else R.drawable.ic_ball_pin)
        pinButton.contentDescription = context.getString(
            if (value) R.string.keepalive_ball_unpin else R.string.keepalive_ball_pin,
        )
    }

    fun isPinned(): Boolean = pinned

    fun setTitle(text: CharSequence?, clickable: Boolean) {
        titleText.text = text?.toString().orEmpty()
        titleText.isClickable = clickable
    }

    /**
     * 虚拟屏是否可用。页签**始终显示**：不可用时仍可切到虚拟屏页，
     * 预览区显示“未运行”空态；不把已选中的页签强行拉回对话。
     */
    fun setPreviewAvailable(available: Boolean) {
        previewAvailable = available
        if (selectedTab == TAB_PREVIEW) renderTabState()
    }

    fun selectTab(index: Int) {
        if (expanded && index != TAB_PREVIEW) {
            // 展开态只承载虚拟屏预览：切走前先收起，几何由控制器还原。
            onExpandToggle?.invoke(false)
        }
        selectedTab = index
        onTabSelected?.invoke(selectedTab)
        renderTabState()
    }

    fun selectedTab(): Int = selectedTab

    /** 是否处于展开态（预览填满面板，保留顶部拖动带、右下角手柄与收起图标）。 */
    fun isExpanded(): Boolean = expanded

    /**
     * 应用展开/收起：展开时隐藏拖动提示、头部、页签与输入行，预览内容填满面板
     * （几何由控制器改窗口参数），顶部拖动带与右下角缩放手柄保持可用；收起时
     * 恢复原布局与固定底部间距——不随切换次数漂移。
     */
    fun setExpanded(value: Boolean) {
        expanded = value
        val contentParams = content.layoutParams as LinearLayout.LayoutParams
        applyBodyPadding(value)
        if (value) {
            dragHint.visibility = View.GONE
            header.visibility = View.GONE
            tabsRow.visibility = View.GONE
            expandDragBand.visibility = View.VISIBLE
            inputRow.visibility = View.GONE
            (body.layoutParams as LayoutParams).height = LayoutParams.WRAP_CONTENT
            contentParams.height = preferredContentHeightPx
            contentParams.topMargin = 0
        } else {
            dragHint.visibility = View.VISIBLE
            header.visibility = View.VISIBLE
            tabsRow.visibility = View.VISIBLE
            expandDragBand.visibility = View.GONE
            (body.layoutParams as LayoutParams).height = LayoutParams.WRAP_CONTENT
            contentParams.height = preferredContentHeightPx
            contentParams.topMargin = dp(CONTENT_TOP_MARGIN_DP).toInt()
        }
        syncResizeHandleVisibility()
        content.layoutParams = contentParams
        renderTabState()
    }

    /**
     * body 左右/底部 padding 的唯一写入口：收起态固定小间距（缩放手柄是浮层
     * 热区，不需要 padding 让位），展开态归零让预览贴满面板。
     */
    private fun applyBodyPadding(expanded: Boolean) {
        if (expanded) {
            body.setPadding(0, 0, 0, 0)
        } else {
            body.setPadding(
                dp(12f).toInt(),
                dp(10f).toInt(),
                dp(12f).toInt(),
                dp(PanelExpandPolicy.BODY_BOTTOM_PADDING_DP).toInt(),
            )
        }
    }

    /** 缩放手柄显隐的唯一写入口：口径见 [PanelExpandPolicy.isResizeHandleVisible]。 */
    private fun syncResizeHandleVisibility() {
        resizeHandle.visibility =
            if (PanelExpandPolicy.isResizeHandleVisible(expanded, inputVisible)) {
                View.VISIBLE
            } else {
                View.GONE
            }
    }

    private fun renderTabState() {
        tabChat.background = rounded(
            if (selectedTab == TAB_CHAT) TAB_ON_BG else Color.TRANSPARENT,
            11f,
            if (selectedTab == TAB_CHAT) TAB_ON_LINE else Color.TRANSPARENT,
        )
        tabPreview.background = rounded(
            if (selectedTab == TAB_PREVIEW) TAB_ON_BG else Color.TRANSPARENT,
            11f,
            if (selectedTab == TAB_PREVIEW) TAB_ON_LINE else Color.TRANSPARENT,
        )
        val showChat = selectedTab == TAB_CHAT
        chatScroll.visibility = if (showChat) View.VISIBLE else View.GONE
        sessionsScroll.visibility = View.GONE
        previewFrame.visibility = if (!showChat) View.VISIBLE else View.GONE
        inputRow.visibility = if (showChat && !expanded) View.VISIBLE else View.GONE
        // 展开入口只在虚拟屏页签下出现；展开后换成右上角的收起图标。
        expandButton.visibility =
            if (!expanded && selectedTab == TAB_PREVIEW) View.VISIBLE else View.GONE
        collapseButton.visibility =
            if (expanded && selectedTab == TAB_PREVIEW) View.VISIBLE else View.GONE
        if (!showChat && !previewAvailable) {
            // 虚拟屏没在跑：清掉旧帧，露出“未运行”空态文案。
            previewImage.setImageDrawable(null)
            previewEmpty.visibility = View.VISIBLE
        }
    }

    fun showMessages(messages: List<Message>, streaming: Boolean) {
        chatScroll.visibility = View.VISIBLE
        sessionsScroll.visibility = View.GONE
        previewFrame.visibility = View.GONE
        chatList.removeAllViews()
        if (messages.isEmpty()) {
            chatList.addView(
                label(context, 11.5f, CAPTION_COLOR).apply {
                    text = context.getString(R.string.keepalive_ball_conversation_none)
                    setPadding(0, dp(4f).toInt(), 0, 0)
                },
            )
            return
        }
        for (message in messages) {
            val role = if (message.role == 0) {
                context.getString(R.string.keepalive_ball_role_user)
            } else {
                context.getString(R.string.keepalive_ball_role_dsh)
            }
            val bodyText = if (message.streaming) message.text + " ▍" else message.text
            chatList.addView(
                label(context, 12f, if (message.role == 0) USER_TEXT_COLOR else TEXT_COLOR).apply {
                    text = "$role · $bodyText"
                    setPadding(0, dp(6f).toInt(), 0, 0)
                },
            )
        }
        // 实时对话默认跟到底部；用户手动上滑后下一次状态更新也会回到底（简单、可预期）。
        chatScroll.post { chatScroll.fullScroll(View.FOCUS_DOWN) }
    }

    fun showSessions(rows: List<SessionRow>) {
        chatScroll.visibility = View.GONE
        previewFrame.visibility = View.GONE
        sessionsScroll.visibility = View.VISIBLE
        sessionsList.removeAllViews()
        sessionsList.addView(
            label(context, 11f, CAPTION_COLOR).apply {
                text = context.getString(R.string.keepalive_ball_session_pick)
                setOnClickListener { onRefreshSessions?.invoke() }
                setPadding(0, 0, 0, dp(4f).toInt())
            },
        )
        if (rows.isEmpty()) {
            sessionsList.addView(
                label(context, 11.5f, CAPTION_COLOR).apply {
                    text = context.getString(R.string.keepalive_ball_session_empty)
                    setPadding(0, dp(4f).toInt(), 0, 0)
                },
            )
            return
        }
        for (row in rows) {
            val item = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(6f).toInt(), dp(6f).toInt(), dp(6f).toInt(), dp(6f).toInt())
                background = rounded(
                    if (row.current) SESSION_CURRENT_BG else Color.TRANSPARENT,
                    8f,
                    null,
                )
                setOnClickListener { onSessionSelected?.invoke(row.id) }
            }
            item.addView(label(context, 12.5f, TEXT_COLOR).apply {
                text = row.label
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            item.addView(label(context, 10f, CAPTION_COLOR).apply {
                text = row.detail
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            sessionsList.addView(item)
        }
    }

    fun showPreview(bitmap: Bitmap?) {
        chatScroll.visibility = View.GONE
        sessionsScroll.visibility = View.GONE
        previewFrame.visibility = View.VISIBLE
        previewImage.setImageBitmap(bitmap)
        previewEmpty.visibility = if (bitmap == null) View.VISIBLE else View.GONE
    }

    fun setPreviewEmptyText(text: CharSequence) {
        previewEmpty.text = text
    }

    fun setInputVisible(visible: Boolean) {
        if (inputVisible == visible) return
        inputVisible = visible
        inputField.visibility = if (visible) View.VISIBLE else View.GONE
        sendButton.visibility = if (visible) View.VISIBLE else View.GONE
        // 输入行展开时手柄让位（收起态），避免 34dp 热区压住发送按钮；
        // 展开态手柄常驻，展开/收起与输入显隐交替切换后口径不变。
        syncResizeHandleVisibility()
        keyboardButton.setImageResource(
            if (visible) R.drawable.ic_ball_close else R.drawable.ic_ball_keyboard,
        )
        onInputVisibilityChanged?.invoke(visible)
        if (visible) inputField.requestFocus()
    }

    fun inputFieldView(): EditText = inputField

    fun clearInput() {
        inputField.setText("")
    }

    private fun submitInput() {
        val text = inputField.text?.toString()?.trim().orEmpty()
        if (text.isEmpty()) return
        onSend?.invoke(text)
    }

    private fun label(context: Context, sizeSp: Float, color: Int): TextView = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        setTextColor(color)
        includeFontPadding = false
    }

    private fun tabLabel(text: CharSequence, sizeSp: Float): TextView =
        label(context, sizeSp, BODY_COLOR).apply {
            this.text = text
            gravity = Gravity.CENTER
            isClickable = true
            background = rounded(Color.TRANSPARENT, 11f, Color.TRANSPARENT)
        }

    private fun iconButton(@DrawableRes icon: Int, description: String, onClick: () -> Unit): ImageButton =
        ImageButton(context).apply {
            setImageResource(icon)
            contentDescription = description
            background = RippleDrawable(
                ColorStateList.valueOf(RIPPLE_COLOR),
                rounded(Color.TRANSPARENT, 12f, null),
                null,
            )
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(4f).toInt(), dp(4f).toInt(), dp(4f).toInt(), dp(4f).toInt())
            setColorFilter(TEXT_COLOR, PorterDuff.Mode.SRC_IN)
            setOnClickListener { onClick() }
        }

    private fun rounded(color: Int, radiusDp: Float, strokeColor: Int?): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radiusDp)
            if (strokeColor != null && strokeColor != Color.TRANSPARENT) {
                setStroke(dp(1f).toInt(), strokeColor)
            }
        }

    private fun dp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

    /**
     * 顶部拖动检测：按原始坐标累计位移，超过 [TAP_SLOP_DP] 判定拖动并持续回调
     * [KeepAlivePanelView.onDrag]。点击事件不由本检测器发出：可点击子视图（标题、按钮）
     * 保留框架自身的点击处理，仅在拖动后消费 UP，避免误触点击。
     *
     * [consumeDown] 决定 DOWN 的归属：
     * - `true`：DOWN 即消费，本视图成为触摸目标，后续 MOVE 均回到本视图
     *   （拖动提示、头部等不可点击的拖动面必须如此，否则收不到后续事件）；
     * - `false`：DOWN 放行给框架，可点击视图保留原生点击；拖动后消费 MOVE
     *   并消费 UP，点击随之被抑制；未拖动则原样放行，由框架完成点击。
     */
    private inner class TopDragDetector(
        private val consumeDown: Boolean = true,
    ) : View.OnTouchListener {

        private var downRawX = 0f
        private var downRawY = 0f
        private var lastRawX = 0f
        private var lastRawY = 0f
        private var dragging = false

        override fun onTouch(view: View, event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    lastRawX = event.rawX
                    lastRawY = event.rawY
                    dragging = false
                    return consumeDown
                }

                MotionEvent.ACTION_MOVE -> {
                    if (!dragging && (abs(event.rawX - downRawX) > dp(TAP_SLOP_DP) ||
                            abs(event.rawY - downRawY) > dp(TAP_SLOP_DP))
                    ) {
                        dragging = true
                        view.parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    if (dragging) {
                        onDrag?.invoke(event.rawX - lastRawX, event.rawY - lastRawY)
                        lastRawX = event.rawX
                        lastRawY = event.rawY
                    }
                    // DOWN 已经确立触摸目标（或由可点击子视图承接），MOVE 一律消费。
                    return true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val wasDragging = dragging
                    dragging = false
                    // 拖过的手势吞掉抬起，避免给可点击视图误触一次点击；
                    // 未拖动的抬起放行（consumeDown=false 时框架在此完成点击）。
                    return wasDragging || consumeDown
                }

                else -> return consumeDown
            }
        }
    }

    private inner class ResizeHandle(context: Context) : View(context) {
        var startX = 0f
        var startY = 0f
        var startWidth = 0
        var startHeight = 0
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(1.2f)
            color = 0x66FFFFFF
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            val gap = dp(4f)
            for (i in 0 until 3) {
                val inset = dp(5f) + gap * i
                canvas.drawLine(w - inset, h - dp(4f), w - dp(4f), h - inset, paint)
            }
        }
    }

    private companion object {
        const val TAB_CHAT = 0
        const val TAB_PREVIEW = 1

        const val PANEL_DEFAULT_WIDTH_DP = 260f
        const val MIN_WIDTH_DP = 200f
        const val MAX_WIDTH_DP = 340f

        const val CONTENT_DEFAULT_HEIGHT_DP = 96f
        const val CONTENT_MIN_HEIGHT_DP = 64f
        const val CONTENT_MAX_HEIGHT_DP = 260f

        /** 内容区与页签行之间的间距（展开态置 0，让预览贴满面板）。 */
        const val CONTENT_TOP_MARGIN_DP = 6f

        /** 顶部拖动的起判阈值：超过才算拖动，未超过的抬起仍是点击。 */
        const val TAP_SLOP_DP = 6f

        /** 右下角缩放手柄的热区边长：太小会让 ACTION_DOWN 落到全屏承接层上关掉面板。 */
        const val RESIZE_HANDLE_HOT_DP = 34f

        val CARD_COLOR = 0xF21B1B1D.toInt()
        val PREVIEW_BG = 0x66000000.toInt()
        val PREVIEW_SCRIM_BG = 0x99000000.toInt()
        val INPUT_BG = 0x33000000.toInt()
        val PILL_BG = 0x1AFFFFFF

        const val LINE_COLOR = 0x33FFFFFF
        const val DRAG_HINT_COLOR = 0x59FFFFFF

        val TEXT_COLOR = 0xFFF2F2F2.toInt()
        val BODY_COLOR = 0xD9FFFFFF.toInt()
        val CAPTION_COLOR = 0x80FFFFFF.toInt()
        val USER_TEXT_COLOR = 0xFFA8C7FA.toInt()
        val DANGER_COLOR = 0xFFFF8A80.toInt()

        const val RIPPLE_COLOR = 0x22FFFFFF
        const val SESSION_CURRENT_BG = 0x22FFFFFF

        const val TAB_ON_BG = 0x33FFFFFF
        const val TAB_ON_LINE = 0x66FFFFFF

        val TONE_RUNNING = 0xFF34D399.toInt()
        val TONE_STARTING = 0xFFFBBF24.toInt()
        val TONE_STOPPED = 0xFF9CA3AF.toInt()
        val TONE_ERROR = 0xFFF87171.toInt()
    }
}
