package com.dshbox.app.instance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 实例操作门禁的原子进入与拒绝不毁状态语义。 */
class InstanceOpStateTest {

    @Test
    fun tryBegin_firstWinsSecondRejected() {
        assertTrue(InstanceOpState.tryBegin(InstanceOpState.Kind.SWITCH))
        assertFalse(InstanceOpState.tryBegin(InstanceOpState.Kind.CREATE_EMERGENCY))
        assertTrue(InstanceOpState.state.value.running)
        assertEquals(InstanceOpState.Kind.SWITCH, InstanceOpState.state.value.kind)
        InstanceOpState.finish(true)
    }

    @Test
    fun rejectedBegin_doesNotClearRunningState() {
        InstanceOpState.tryBegin(InstanceOpState.Kind.DELETE_EMERGENCY)
        // 拒绝路径不得改动进行中操作的状态。
        assertFalse(InstanceOpState.tryBegin(InstanceOpState.Kind.SWITCH))
        assertTrue(InstanceOpState.state.value.running)
        assertEquals(InstanceOpState.Kind.DELETE_EMERGENCY, InstanceOpState.state.value.kind)
        InstanceOpState.finish(true)
        assertFalse(InstanceOpState.state.value.running)
    }

    @Test
    fun finish_recordsResultAndAllowsNext() {
        InstanceOpState.tryBegin(InstanceOpState.Kind.REPAIR_LAYER)
        InstanceOpState.finish(false, "boom")
        assertFalse(InstanceOpState.state.value.running)
        assertEquals(false, InstanceOpState.state.value.lastSuccess)
        assertEquals("boom", InstanceOpState.state.value.error)
        assertTrue(InstanceOpState.tryBegin(InstanceOpState.Kind.SWITCH))
        InstanceOpState.finish(true)
        assertNull(InstanceOpState.state.value.error)
    }

    @Test
    fun finishCancelled_isNotSuccessAndCarriesNoError() {
        InstanceOpState.tryBegin(InstanceOpState.Kind.WORKSPACE_TRANSFER)
        InstanceOpState.finishCancelled()
        val state = InstanceOpState.state.value
        assertFalse(state.running)
        // 取消不是成功。
        assertEquals(false, state.lastSuccess)
        // 取消不是失败：error 保持 null（界面据此不显示红色失败文案）。
        assertNull(state.error)
        // 取消状态由 lastCancelled 承载。
        assertTrue(state.lastCancelled)
    }

    @Test
    fun finishCancelled_afterFailure_clearsPreviousError() {
        InstanceOpState.tryBegin(InstanceOpState.Kind.SWITCH)
        InstanceOpState.finish(false, "boom")
        assertEquals("boom", InstanceOpState.state.value.error)
        InstanceOpState.tryBegin(InstanceOpState.Kind.SWITCH)
        InstanceOpState.finishCancelled()
        assertNull(InstanceOpState.state.value.error)
        assertTrue(InstanceOpState.state.value.lastCancelled)
    }

    @Test
    fun finish_resetsCancelledFlag() {
        InstanceOpState.tryBegin(InstanceOpState.Kind.SWITCH)
        InstanceOpState.finishCancelled()
        assertTrue(InstanceOpState.state.value.lastCancelled)
        InstanceOpState.tryBegin(InstanceOpState.Kind.SWITCH)
        InstanceOpState.finish(true)
        // 下一次正常操作结束后，取消标记必须复位。
        assertFalse(InstanceOpState.state.value.lastCancelled)
    }
}