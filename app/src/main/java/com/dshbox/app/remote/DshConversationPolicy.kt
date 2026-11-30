package com.dshbox.app.remote

import com.dshbox.agentapi.dsh.DshSessionSummary

/**
 * 会话面板的纯策略函数：完成通知去重、自动跟随选择、快照补发判定。
 *
 * 抽出来是为了让 JVM 单测能锁住「重连重放不重复通知」「手动选择不被抢」
 * 「running 跟随优先」「初选不补发历史通知」这几条最容易在真实时序里出错的口径。
 */
internal object DshConversationPolicy {

    /** 完成通知的稳定键：优先 seq（会话日志单调），缺失时退回 turn。 */
    fun completionKey(sessionId: String?, seq: Long?, turn: Int?): String =
        "$sessionId:${seq ?: "t$turn"}"

    /**
     * 是否应发完成通知。
     * @param cursor 快照游标：seq ≤ cursor 的事件已经存在于历史快照里，不得再通知。
     * @param maxNotified 本会话已通知到的最大 seq。
     */
    fun shouldNotify(seq: Long?, cursor: Long?, maxNotified: Long?): Boolean {
        if (seq == null) return true
        if (cursor != null && seq <= cursor) return false
        if (maxNotified != null && seq <= maxNotified) return false
        return true
    }

    /**
     * 自动跟随的切换决策。
     * @param sessionId 要切到的会话；null 表示保持当前。
     * @param pendingNotify 是否来自自动跟随（初选/手动为 false）：这类切换的快照
     *   渲染后允许按快照里的最后一个 turn/end 补发完成通知。
     */
    data class FollowDecision(
        val sessionId: String? = null,
        val pendingNotify: Boolean = false,
    )

    /**
     * 轮询时应自动跟随哪个会话：
     * - 当前为空 → 列表第一个（初选，不补发通知）；
     * - 有正在运行的会话 → 跟随它（running 跟随优先，可越过手动保护）；
     * - 没有 running 时，updatedAt 出现新活动且不是当前会话 → 切过去
     *   （用户最近手动选过则不抢）；
     * - 其余保持当前。
     */
    fun nextSessionToFollow(
        current: String?,
        runningSessionId: String?,
        newActivitySessionId: String?,
        firstSessionId: String?,
        manualRecently: Boolean,
    ): FollowDecision = when {
        current == null -> FollowDecision(firstSessionId)
        runningSessionId != null && runningSessionId != current ->
            FollowDecision(runningSessionId, pendingNotify = true)
        !manualRecently && newActivitySessionId != null && newActivitySessionId != current ->
            FollowDecision(newActivitySessionId, pendingNotify = true)
        else -> FollowDecision()
    }

    /**
     * 找出 updatedAt 比上次轮询更新的会话（多个时取最近更新的）；没有则 null。
     * 首次观察（基线为空）只记录、不当作新活动，避免把既有会话误判成「刚刚有动静」。
     */
    fun newActivitySession(
        sessions: List<DshSessionSummary>,
        lastSeenUpdatedAt: Map<String, Long>,
        current: String?,
    ): DshSessionSummary? {
        if (lastSeenUpdatedAt.isEmpty()) return null
        return sessions
            .filter { it.sessionId != current && it.updatedAt > (lastSeenUpdatedAt[it.sessionId] ?: 0L) }
            .maxByOrNull { it.updatedAt }
    }

    /**
     * 自动切入的会话是否要按快照补发完成通知：
     * 快照里最后一个 turn/end 已 completed、且其 seq 恰好等于 cursor
     * （其后没有新用户输入），并且这个完成还没通知过 → 返回该 seq，由调用方
     * 在快照渲染完成后补发一次；否则返回 null，把通知交给后续正常的 TurnEnd。
     */
    fun pendingCompletionSeq(
        expectedSessionId: String?,
        snapshotSessionId: String,
        lastTurnEndReason: String?,
        lastTurnEndSeq: Long?,
        cursor: Long?,
        maxNotified: Long?,
    ): Long? {
        if (expectedSessionId == null || expectedSessionId != snapshotSessionId) return null
        if (lastTurnEndReason != "completed") return null
        val seq = lastTurnEndSeq ?: return null
        if (cursor == null || seq != cursor) return null
        if (!shouldNotify(seq, cursor = null, maxNotified = maxNotified)) return null
        return seq
    }
}
