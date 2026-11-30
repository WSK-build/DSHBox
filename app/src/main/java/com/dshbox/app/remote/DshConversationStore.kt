package com.dshbox.app.remote

import com.dshbox.agentapi.dsh.DshApiConnector
import com.dshbox.agentapi.dsh.DshApiEvent
import com.dshbox.agentapi.dsh.DshConnectionState
import com.dshbox.agentapi.dsh.DshRole
import com.dshbox.agentapi.dsh.DshSessionSummary
import com.dshbox.agentapi.dsh.DshTranscriptEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * 会话状态仓库：把 [DshApiConnector] 的流事件整理成面板可直接渲染的
 * 「会话列表 + 当前会话转录 + 流式状态」，并给通知消费者提供边界信号。
 *
 * 内存约束：只保留当前会话最近 [MAX_ITEMS] 条转录；切换会话立即替换；
 * 历史始终以 DSH 为唯一来源，本仓库不做持久化，也不生成容量封顶文件。
 */
class DshConversationStore(
    private val client: DshApiConnector,
) {
    enum class ItemRole { USER, ASSISTANT }

    /** 一条转录；[streaming] 为真时界面可显示光标，后续 delta 会继续追加。 */
    data class Item(
        val role: ItemRole,
        val text: String,
        val streaming: Boolean = false,
        val turn: Int? = null,
        val step: Int? = null,
    )

    data class UiState(
        val connection: DshConnectionState = DshConnectionState.STOPPED,
        val sessions: List<DshSessionSummary> = emptyList(),
        val currentSessionId: String? = null,
        val title: String? = null,
        val items: List<Item> = emptyList(),
        val streaming: Boolean = false,
        val sending: Boolean = false,
        val sendFailed: Boolean = false,
    )

    /** 通知/震动消费者需要的边界信号。 */
    sealed interface Signal {
        data class Ongoing(val preview: String?) : Signal
        data class Completed(val preview: String?) : Signal
        data object Idle : Signal
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private val _signals = MutableSharedFlow<Signal>(replay = 0, extraBufferCapacity = 32)
    val signals: SharedFlow<Signal> = _signals.asSharedFlow()

    /** 当前流式回复的完整正文（通知预览/面板共用）。 */
    private var listJob: Job? = null
    private var manualSelectAt = 0L
    /** 每会话已通知到的最大 seq；断线重放的历史 turn/end 不再触发通知。 */
    private val notifiedSeqBySession = mutableMapOf<String, Long>()
    /** seq 缺失时使用的去重键（会话 + turn），数量有界。 */
    private val notifiedTurnKeys = mutableSetOf<String>()
    /** 每会话上次轮询见到的 updatedAt；首次记录只做基线，不当作新活动。 */
    private val lastSeenUpdatedAt = mutableMapOf<String, Long>()
    /** 自动跟随切入的会话：等它的快照渲染后判断是否要补发完成通知（一次性）。 */
    private var pendingNotifySession: String? = null

    private val streamingText = StringBuilder()
    private var streamingTurn: Int? = null
    private var streamingStep: Int? = null
    private var lastOngoingEmitAt = 0L
    private var lastDeltaUiAt = 0L

    init {
        scope.launch {
            client.state.collect { connection ->
                _state.value = _state.value.copy(connection = connection)
                if (connection == DshConnectionState.CONNECTED) {
                    // 断线/端点切换后 client 会丢掉选中会话；先恢复跟随，再刷新列表。
                    _state.value.currentSessionId?.let { client.selectSession(it) }
                    refreshSessions()
                    startListPolling()
                } else {
                    listJob?.cancel()
                    listJob = null
                }
            }
        }
        scope.launch {
            client.events.collect { event -> onEvent(event) }
        }
    }

    /** 重新拉取会话列表；只记录 updatedAt 基线、不触发新活动切换；无选中会话时自动选第一个。 */
    fun refreshSessions() {
        scope.launch {
            val sessions = client.listSessions()
            _state.value = _state.value.copy(sessions = sessions)
            recordUpdatedAt(sessions)
            val current = _state.value.currentSessionId
            if (current == null && sessions.isNotEmpty()) {
                applySelection(sessions.first().sessionId)
            }
        }
    }

    /**
     * 连接期间定期刷新会话列表，并自动跟随活跃会话：
     * 优先跟「正在运行」的会话；没有 running 时，updatedAt 出现新活动的会话也切过去。
     * 用户在 DSH 页面新开/切换对话时，面板与通知能跟到活跃会话。
     */
    private fun startListPolling() {
        if (listJob?.isActive == true) return
        listJob = scope.launch {
            while (true) {
                delay(LIST_POLL_MS)
                val sessions = client.listSessions()
                if (sessions.isEmpty()) continue
                _state.value = _state.value.copy(sessions = sessions)
                val current = _state.value.currentSessionId
                val running = sessions.firstOrNull { it.running }
                val newActivity = DshConversationPolicy.newActivitySession(
                    sessions = sessions,
                    lastSeenUpdatedAt = lastSeenUpdatedAt,
                    current = current,
                )
                // 与本次判定用同一份基线：先比较再记录，下一次轮询才有可比的「上次」。
                recordUpdatedAt(sessions)
                // updatedAt 触发的跟随在用户手动选过会话后 2 分钟内不抢；running 跟随仍优先。
                val manualRecently = android.os.SystemClock.elapsedRealtime() - manualSelectAt < 120_000L
                val decision = DshConversationPolicy.nextSessionToFollow(
                    current = current,
                    runningSessionId = running?.sessionId,
                    newActivitySessionId = newActivity?.sessionId,
                    firstSessionId = sessions.first().sessionId,
                    manualRecently = manualRecently,
                )
                decision.sessionId?.let { target ->
                    if (decision.pendingNotify) pendingNotifySession = target
                    applySelection(target)
                }
            }
        }
    }

    /** 切换会话：清空当前转录并让客户端重开 follow。 */
    fun selectSession(sessionId: String) {
        manualSelectAt = android.os.SystemClock.elapsedRealtime()
        // 手动选择不许被补发的历史完成通知打扰。
        pendingNotifySession = null
        scope.launch { applySelection(sessionId) }
    }

    private fun recordUpdatedAt(sessions: List<DshSessionSummary>) {
        if (sessions.isEmpty()) return
        for (session in sessions) lastSeenUpdatedAt[session.sessionId] = session.updatedAt
    }

    private suspend fun applySelection(sessionId: String) {
        if (_state.value.currentSessionId == sessionId) return
        streamingText.clear()
        streamingTurn = null
        streamingStep = null
        lastDeltaUiAt = 0
        _state.value = _state.value.copy(
            currentSessionId = sessionId,
            title = null,
            items = emptyList(),
            streaming = false,
            sendFailed = false,
        )
        client.selectSession(sessionId)
        _signals.emit(Signal.Idle)
    }

    /**
     * 发送一条文本到当前会话。
     * @return 是否已排队；false 时调用方不应清空输入框。
     */
    fun send(text: String, steer: Boolean = false): Boolean {
        val sessionId = _state.value.currentSessionId ?: return false
        if (text.isBlank() || _state.value.sending) return false
        _state.value = _state.value.copy(sending = true, sendFailed = false)
        scope.launch {
            val ok = client.prompt(sessionId, text.trim(), steer)
            _state.value = _state.value.copy(sending = false, sendFailed = !ok)
        }
        return true
    }

    fun clearSendFailure() {
        _state.value = _state.value.copy(sendFailed = false)
    }

    private suspend fun onEvent(event: DshApiEvent) {
        val eventSession = when (event) {
            is DshApiEvent.UserMessage -> event.sessionId
            is DshApiEvent.AssistantDelta -> event.sessionId
            is DshApiEvent.AssistantMessage -> event.sessionId
            is DshApiEvent.TurnStart -> event.sessionId
            is DshApiEvent.TurnEnd -> event.sessionId
            is DshApiEvent.TitleChanged -> event.sessionId
            is DshApiEvent.Disposed -> event.sessionId
            is DshApiEvent.Snapshot -> event.sessionId
        }
        val current = _state.value.currentSessionId
        if (event !is DshApiEvent.Snapshot && eventSession != null &&
            current != null && eventSession != current
        ) {
            return
        }
        when (event) {
            is DshApiEvent.Snapshot -> onSnapshot(event)
            is DshApiEvent.TitleChanged -> _state.value = _state.value.copy(title = event.title)
            is DshApiEvent.TurnStart -> {
                if (_state.value.sendFailed) {
                    _state.value = _state.value.copy(sendFailed = false)
                }
                streamingText.clear()
                lastDeltaUiAt = 0
                streamingTurn = event.turn
                streamingStep = null
                _state.value = _state.value.copy(streaming = true)
                emitOngoing(force = true)
            }

            is DshApiEvent.UserMessage -> {
                appendItem(Item(ItemRole.USER, event.text, turn = event.turn))
            }

            is DshApiEvent.AssistantDelta -> {
                if (streamingText.isEmpty()) {
                    streamingTurn = event.turn
                    streamingStep = event.step
                }
                streamingText.append(event.text)
                val now = android.os.SystemClock.elapsedRealtime()
                // UI 状态最多 100ms 更新一次；正文缓存每段都追加，最终消息负责纠偏。
                if (now - lastDeltaUiAt >= DELTA_UI_THROTTLE_MS) {
                    lastDeltaUiAt = now
                    updateStreamingItem(streamingText.toString(), event.turn, event.step)
                }
                emitOngoing(force = false)
            }

            is DshApiEvent.AssistantMessage -> {
                finishStreamingItem(event.text, event.turn, event.step)
                streamingText.clear()
                streamingTurn = null
                streamingStep = null
                if (_state.value.streaming) emitOngoing(force = true)
            }

            is DshApiEvent.TurnEnd -> {
                // 最后一个 delta 可能还没进 UI：先纠偏，再按纠偏后的正文发完成通知。
                val pending = streamingText.toString()
                if (pending.isNotEmpty()) {
                    finishStreamingItem(pending, streamingTurn, streamingStep)
                }
                val items = _state.value.items.map {
                    if (it.streaming) it.copy(streaming = false) else it
                }
                _state.value = _state.value.copy(items = items, streaming = false)
                if (event.reason == "completed") {
                    val sessionId = event.sessionId ?: _state.value.currentSessionId.orEmpty()
                    val seq = event.seq
                    val key = DshConversationPolicy.completionKey(sessionId, seq, event.turn)
                    val maxNotified = notifiedSeqBySession[sessionId]
                    val alreadyNotified = when {
                        seq != null -> !DshConversationPolicy.shouldNotify(
                            seq, cursor = null, maxNotified = maxNotified,
                        )
                        // 协议应包含 turn/seq；两者均缺失时无法可靠去重，按多一次提醒处理。
                        event.turn == null -> false
                        else -> key in notifiedTurnKeys
                    }
                    if (!alreadyNotified) {
                        // emit 是挂起式的：缓冲满时等待消费者，不会静默丢掉完成通知。
                        _signals.emit(Signal.Completed(currentPreview()))
                        when {
                            seq != null -> notifiedSeqBySession[sessionId] = seq
                            event.turn != null -> {
                                notifiedTurnKeys += key
                                if (notifiedTurnKeys.size > 64) {
                                    notifiedTurnKeys.remove(notifiedTurnKeys.first())
                                }
                            }
                        }
                    }
                } else {
                    _signals.emit(Signal.Idle)
                }
                streamingText.clear()
                streamingTurn = null
                streamingStep = null
            }

            is DshApiEvent.Disposed -> {
                streamingText.clear()
                _state.value = _state.value.copy(streaming = false, items = emptyList())
                _signals.emit(Signal.Idle)
            }
        }
    }

    private suspend fun onSnapshot(snapshot: DshApiEvent.Snapshot) {
        if (_state.value.currentSessionId != null &&
            _state.value.currentSessionId != snapshot.sessionId
        ) {
            return
        }
        // pending 为一次性状态：使用本次快照前的已通知水位判定，判定后立即清除。
        val pendingCompletionSeq = takePendingCompletion(snapshot)
        val sid = snapshot.sessionId
        val items = snapshot.entries.map {
            Item(
                role = if (it.role == DshRole.USER) ItemRole.USER else ItemRole.ASSISTANT,
                text = it.text,
                turn = it.turn,
                step = it.step,
            )
        }.toMutableList()
        streamingText.clear()
        lastDeltaUiAt = 0
        // 早于快照 cursor 的 turn/end 已属于历史，重连重放不得再次通知。
        snapshot.cursor?.let { cursor ->
            notifiedSeqBySession[sid] = maxOf(notifiedSeqBySession[sid] ?: Long.MIN_VALUE, cursor)
        }
        snapshot.streamingText?.let {
            streamingText.append(it)
            items += Item(ItemRole.ASSISTANT, it, streaming = true)
        }
        _state.value = _state.value.copy(
            currentSessionId = snapshot.sessionId,
            title = snapshot.title ?: _state.value.title,
            items = cap(items),
            streaming = snapshot.streamingText != null,
        )
        if (snapshot.streamingText != null) emitOngoing(force = true)
        // 自动跟随时 turn 已在快照里完成（seq == cursor，其后没有新输入）：
        // 快照渲染完成后补发一次完成信号，否则不会再有 TurnEnd 来触发通知/震动。
        if (pendingCompletionSeq != null) {
            notifiedSeqBySession[sid] = maxOf(
                notifiedSeqBySession[sid] ?: Long.MIN_VALUE,
                pendingCompletionSeq,
            )
            _signals.emit(Signal.Completed(currentPreview()))
        }
    }

    /** 消费 pending 标记：目标会话的快照若满足补发条件则返回该 seq，其余情况返回 null。 */
    private fun takePendingCompletion(snapshot: DshApiEvent.Snapshot): Long? {
        val pending = pendingNotifySession
        pendingNotifySession = null
        return DshConversationPolicy.pendingCompletionSeq(
            expectedSessionId = pending,
            snapshotSessionId = snapshot.sessionId,
            lastTurnEndReason = snapshot.lastTurnEndReason,
            lastTurnEndSeq = snapshot.lastTurnEndSeq,
            cursor = snapshot.cursor,
            maxNotified = notifiedSeqBySession[snapshot.sessionId],
        )
    }

    private fun appendItem(item: Item) {
        _state.value = _state.value.copy(items = cap(_state.value.items + item))
    }

    private fun updateStreamingItem(text: String, turn: Int?, step: Int?) {
        val items = _state.value.items.toMutableList()
        val last = items.lastOrNull()
        if (last != null && last.role == ItemRole.ASSISTANT && last.streaming) {
            items[items.lastIndex] = last.copy(text = text, turn = turn, step = step, streaming = true)
        } else {
            items += Item(ItemRole.ASSISTANT, text, streaming = true, turn = turn, step = step)
        }
        _state.value = _state.value.copy(items = cap(items))
    }

    private fun finishStreamingItem(text: String, turn: Int?, step: Int?) {
        val items = _state.value.items.toMutableList()
        val last = items.lastOrNull()
        if (last != null && last.role == ItemRole.ASSISTANT && last.streaming) {
            items[items.lastIndex] = last.copy(text = text, turn = turn, step = step, streaming = false)
        } else if (text.isNotBlank()) {
            items += Item(ItemRole.ASSISTANT, text, turn = turn, step = step)
        }
        _state.value = _state.value.copy(items = cap(items))
    }

    private fun cap(items: List<Item>): List<Item> =
        if (items.size <= MAX_ITEMS) items else items.takeLast(MAX_ITEMS)

    private fun currentPreview(): String? =
        _state.value.items.lastOrNull { it.role == ItemRole.ASSISTANT }?.text

    private suspend fun emitOngoing(force: Boolean) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (!force && now - lastOngoingEmitAt < ONGOING_THROTTLE_MS) return
        lastOngoingEmitAt = now
        _signals.emit(Signal.Ongoing(currentPreview()))
    }

    /** 进程退出/模块卸载。 */
    fun close() {
        scope.coroutineContext[Job]?.cancel()
    }

    private companion object {
        /** 只保留当前会话最近 200 条转录（内存窗口，不是历史存储）。 */
        const val MAX_ITEMS = 200

        /** 流式预览的通知刷新节流：面板自己 1s 刷新，通知不必逐字。 */
        const val ONGOING_THROTTLE_MS = 700L
        const val DELTA_UI_THROTTLE_MS = 100L

        /** 会话列表轮询：要跟上短任务（秒级完成）的 running/新活动切换，2 秒不压 DSH。 */
        const val LIST_POLL_MS = 2_000L
    }
}
