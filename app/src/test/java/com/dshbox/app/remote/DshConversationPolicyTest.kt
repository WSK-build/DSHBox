package com.dshbox.app.remote

import com.dshbox.agentapi.dsh.DshSessionSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 面板纯策略：通知去重、自动跟随（running 优先 / 新活动切换 / 手动保护 / 初选不补发）。 */
class DshConversationPolicyTest {

    @Test
    fun completionKeyPrefersSeqAndFallsBackToTurn() {
        assertEquals("s1:12", DshConversationPolicy.completionKey("s1", 12, 3))
        assertEquals("s1:t3", DshConversationPolicy.completionKey("s1", null, 3))
    }

    @Test
    fun eventsInsideSnapshotCursorAreNotNotified() {
        assertFalse(DshConversationPolicy.shouldNotify(seq = 10, cursor = 20, maxNotified = null))
        assertFalse(DshConversationPolicy.shouldNotify(seq = 20, cursor = 20, maxNotified = null))
        assertTrue(DshConversationPolicy.shouldNotify(seq = 21, cursor = 20, maxNotified = null))
    }

    @Test
    fun alreadyNotifiedSeqIsSkipped() {
        assertFalse(DshConversationPolicy.shouldNotify(seq = 30, cursor = 20, maxNotified = 30))
        assertTrue(DshConversationPolicy.shouldNotify(seq = 31, cursor = 20, maxNotified = 30))
    }

    @Test
    fun missingSeqIsAlwaysConsidered() {
        assertTrue(DshConversationPolicy.shouldNotify(seq = null, cursor = 99, maxNotified = 99))
    }

    // ---- 自动跟随 ----

    @Test
    fun noCurrentSessionSelectsFirst() {
        val decision = DshConversationPolicy.nextSessionToFollow(null, "r", null, "a", false)
        assertEquals("a", decision.sessionId)
    }

    @Test
    fun initialSelectionDoesNotCarryPendingNotify() {
        val decision = DshConversationPolicy.nextSessionToFollow(null, null, null, "a", false)
        assertEquals("a", decision.sessionId)
        assertFalse(decision.pendingNotify)
    }

    @Test
    fun runningSessionIsFollowedWhenNotManuallySelected() {
        val decision = DshConversationPolicy.nextSessionToFollow("a", "r", null, "a", false)
        assertEquals("r", decision.sessionId)
        assertTrue(decision.pendingNotify)
    }

    @Test
    fun runningSwitchTakesPriorityOverManualSelection() {
        // 正在运行的会话就是完成通知的来源，running 跟随可优先于手动保护。
        val decision = DshConversationPolicy.nextSessionToFollow("a", "r", null, "a", true)
        assertEquals("r", decision.sessionId)
        assertTrue(decision.pendingNotify)
    }

    @Test
    fun newActivitySwitchWhenNotManuallySelected() {
        val decision = DshConversationPolicy.nextSessionToFollow("a", null, "b", "a", false)
        assertEquals("b", decision.sessionId)
        assertTrue(decision.pendingNotify)
    }

    @Test
    fun newActivitySwitchRespectsManualSelection() {
        assertNull(DshConversationPolicy.nextSessionToFollow("a", null, "b", "a", true).sessionId)
    }

    @Test
    fun sameSessionNeedsNoSwitch() {
        assertNull(DshConversationPolicy.nextSessionToFollow("r", "r", null, "r", false).sessionId)
        assertNull(DshConversationPolicy.nextSessionToFollow("b", null, "b", "b", false).sessionId)
    }

    @Test
    fun runningBeatsNewActivity() {
        assertEquals(
            "r",
            DshConversationPolicy.nextSessionToFollow("a", "r", "b", "a", false).sessionId,
        )
    }

    // ---- updatedAt 新活动 ----

    private fun session(id: String, updatedAt: Long, running: Boolean = false) =
        DshSessionSummary(sessionId = id, title = null, updatedAt = updatedAt, running = running)

    @Test
    fun firstObservationIsBaselineNotActivity() {
        val sessions = listOf(session("a", 100), session("b", 200))
        assertNull(DshConversationPolicy.newActivitySession(sessions, emptyMap(), current = "a"))
    }

    @Test
    fun newerUpdatedAtOutsideCurrentIsActivity() {
        val sessions = listOf(session("a", 100), session("b", 260))
        val lastSeen = mapOf("a" to 100L, "b" to 250L)
        assertEquals("b", DshConversationPolicy.newActivitySession(sessions, lastSeen, current = "a")?.sessionId)
    }

    @Test
    fun unchangedUpdatedAtIsNotActivity() {
        val sessions = listOf(session("a", 100), session("b", 250))
        val lastSeen = mapOf("a" to 100L, "b" to 250L)
        assertNull(DshConversationPolicy.newActivitySession(sessions, lastSeen, current = "a"))
    }

    @Test
    fun unknownSessionCountsAsActivity() {
        val sessions = listOf(session("a", 100), session("new", 500))
        val lastSeen = mapOf("a" to 100L)
        assertEquals("new", DshConversationPolicy.newActivitySession(sessions, lastSeen, current = "a")?.sessionId)
    }

    @Test
    fun currentSessionOwnProgressIsNotActivity() {
        val sessions = listOf(session("a", 130), session("b", 90))
        val lastSeen = mapOf("a" to 100L, "b" to 90L)
        assertNull(DshConversationPolicy.newActivitySession(sessions, lastSeen, current = "a"))
    }

    @Test
    fun multipleActiveSessionsPickLatestUpdated() {
        val sessions = listOf(session("b", 260), session("c", 900))
        val lastSeen = mapOf("a" to 100L, "b" to 250L, "c" to 800L)
        assertEquals("c", DshConversationPolicy.newActivitySession(sessions, lastSeen, current = "a")?.sessionId)
    }

    // ---- 快照补发判定 ----

    @Test
    fun pendingCompletionEmittedOnlyForExpectedSession() {
        assertEquals(
            30L,
            DshConversationPolicy.pendingCompletionSeq(
                expectedSessionId = "b",
                snapshotSessionId = "b",
                lastTurnEndReason = "completed",
                lastTurnEndSeq = 30L,
                cursor = 30L,
                maxNotified = null,
            ),
        )
        assertNull(
            DshConversationPolicy.pendingCompletionSeq(
                expectedSessionId = "b",
                snapshotSessionId = "other",
                lastTurnEndReason = "completed",
                lastTurnEndSeq = 30L,
                cursor = 30L,
                maxNotified = null,
            ),
        )
        assertNull(
            DshConversationPolicy.pendingCompletionSeq(
                expectedSessionId = null,
                snapshotSessionId = "b",
                lastTurnEndReason = "completed",
                lastTurnEndSeq = 30L,
                cursor = 30L,
                maxNotified = null,
            ),
        )
    }

    @Test
    fun pendingCompletionRequiresCompletedReasonAtCursor() {
        assertNull(
            DshConversationPolicy.pendingCompletionSeq(
                expectedSessionId = "b",
                snapshotSessionId = "b",
                lastTurnEndReason = "cancelled",
                lastTurnEndSeq = 30L,
                cursor = 30L,
                maxNotified = null,
            ),
        )
        // cursor 已越过 turn/end：其后有新输入/事件，交给后续 TurnEnd 正常通知。
        assertNull(
            DshConversationPolicy.pendingCompletionSeq(
                expectedSessionId = "b",
                snapshotSessionId = "b",
                lastTurnEndReason = "completed",
                lastTurnEndSeq = 30L,
                cursor = 40L,
                maxNotified = null,
            ),
        )
    }

    @Test
    fun pendingCompletionSkippedWhenAlreadyNotified() {
        // 断线重连拿到同一份快照：已经通知过的 seq 不得再补发。
        assertNull(
            DshConversationPolicy.pendingCompletionSeq(
                expectedSessionId = "b",
                snapshotSessionId = "b",
                lastTurnEndReason = "completed",
                lastTurnEndSeq = 30L,
                cursor = 30L,
                maxNotified = 30L,
            ),
        )
    }
}
