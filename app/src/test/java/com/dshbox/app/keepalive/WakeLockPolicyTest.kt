package com.dshbox.app.keepalive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「熄屏继续运行」唤醒锁的持有判定单测：[WakeLockPolicy.shouldHold] 的口径
 * 锁——唯一持有条件 = DSH READY **且** 用户开关打开，两侧任一翻掉即释放。
 */
class WakeLockPolicyTest {

    @Test
    fun holdsOnlyWhenBothConditionsMet() {
        assertTrue(WakeLockPolicy.shouldHold(dshReady = true, toggleOn = true))
    }

    @Test
    fun dshNotReadyNeverHolds() {
        assertFalse(WakeLockPolicy.shouldHold(dshReady = false, toggleOn = true))
    }

    @Test
    fun toggleOffNeverHolds() {
        assertFalse(WakeLockPolicy.shouldHold(dshReady = true, toggleOn = false))
    }

    @Test
    fun bothOffNeverHolds() {
        assertFalse(WakeLockPolicy.shouldHold(dshReady = false, toggleOn = false))
    }

    /** 锁标签口径：dumpsys 可读的 dshbox 前缀，不随调用处漂移。 */
    @Test
    fun wakeLockTagIsStable() {
        assertEquals("dshbox:dsh-keepalive", WakeLockPolicy.WAKE_LOCK_TAG)
    }
}
