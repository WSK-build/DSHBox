package com.dshbox.agentapi.dsh

/**
 * DSH API 的公共数据模型。
 *
 * 这些类型只描述 DSH 已经对外提供的会话事实（列表、转录、流帧），
 * 不含任何 UI/Android 依赖，便于 JVM 单测。
 */

/** 一个可连接的 DSH API 端点：本机 DSH 的 HTTP 根与启动令牌。 */
data class DshApiEndpoint(val baseUrl: String, val token: String) {
    /** 去掉尾部斜杠后的根，用于拼接 `/connect`、`/api/...`、`/api/remote.mux`。 */
    val root: String get() = baseUrl.trimEnd('/')

    /** WebSocket 根（同一个 authority，协议换成 ws/wss）。 */
    val websocketRoot: String
        get() = when {
            root.startsWith("https://") -> "wss://" + root.removePrefix("https://")
            root.startsWith("http://") -> "ws://" + root.removePrefix("http://")
            else -> root
        }
}

/** 连接状态（供面板状态行/重连提示使用）。 */
enum class DshConnectionState { STOPPED, CONNECTING, CONNECTED, RETRYING }

/** 会话列表行：标题取自投影；缺失时由上层使用首条用户消息补充。 */
data class DshSessionSummary(
    val sessionId: String,
    val title: String?,
    val updatedAt: Long,
    val running: Boolean,
)

/** 转录条目的角色。 */
enum class DshRole { USER, ASSISTANT }

/** 一条可展示的转录：用户或 DSH 的完整文本（流式正文合并后）。 */
data class DshTranscriptEntry(
    val role: DshRole,
    val text: String,
    val turn: Int? = null,
    val step: Int? = null,
    val seq: Long? = null,
)

/** 会话 follow 流向上层发出的事件。 */
sealed interface DshApiEvent {
    /** 打开/重连时的完整快照：转录、标题与当前未完成的流式正文。 */
    data class Snapshot(
        val sessionId: String,
        val title: String?,
        val entries: List<DshTranscriptEntry>,
        val streamingText: String? = null,
        val cursor: Long? = null,
        /** 快照里最后一个 turn/end 的原因与 seq；没有 turn/end 时为 null。 */
        val lastTurnEndReason: String? = null,
        val lastTurnEndSeq: Long? = null,
    ) : DshApiEvent

    data class UserMessage(val turn: Int?, val text: String, val sessionId: String? = null) : DshApiEvent

    /** 逐段文本（assistant-stream 的 text-delta）；调用方累加到当前回复。 */
    data class AssistantDelta(val turn: Int?, val step: Int?, val text: String, val sessionId: String? = null) : DshApiEvent

    /** 一条 assistant 消息落定（每 step 一条）。 */
    data class AssistantMessage(val turn: Int?, val step: Int?, val text: String, val sessionId: String? = null) : DshApiEvent

    data class TurnStart(val turn: Int?, val sessionId: String? = null) : DshApiEvent

    data class TurnEnd(val turn: Int?, val reason: String?, val seq: Long? = null, val sessionId: String? = null) : DshApiEvent

    data class TitleChanged(val title: String, val sessionId: String? = null) : DshApiEvent

    data class Disposed(val sessionId: String? = null) : DshApiEvent
}
