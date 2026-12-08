package com.dshbox.app.instance

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 实例操作（切换/创建/删除/层修复）的可观察状态。
 * 服务层执行操作时更新；管理界面读取以呈现进度与结果。
 */
object InstanceOpState {

    /**
     * 操作类别标签（用于界面文案与日志）。
     *
     * [WORKSPACE_TRANSFER]：整个工作区的导入 / 导出。它会整体替换 `user-data` 里的
     * `.dsh`，因此必须与「切换实例 / 重置主实例 / 还原备份」互斥——同一把锁
     * （[tryBegin] / [finish]）就是这条互斥的实现。
     */
    enum class Kind {
        SWITCH,
        CREATE_EMERGENCY,
        DELETE_EMERGENCY,
        REPAIR_LAYER,
        RESET_MAIN,
        RESTORE_BACKUP,
        DELETE_BACKUP,
        WORKSPACE_TRANSFER,
    }

    data class State(
        val running: Boolean = false,
        val kind: Kind? = null,
        /** 失败原因（成功或空闲时为 null）。 */
        val error: String? = null,
        /** 最近一次操作是否成功（空闲时为 null）。 */
        val lastSuccess: Boolean? = null,
        /** 最近一次操作是否被取消（取消**不算成功**）。 */
        val lastCancelled: Boolean = false,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    /** 原子地尝试进入运行态：已有操作进行中返回 false（不改动状态）。 */
    fun tryBegin(kind: Kind): Boolean {
        while (true) {
            val current = _state.value
            if (current.running) return false
            if (_state.compareAndSet(current, State(running = true, kind = kind))) return true
        }
    }

    fun finish(success: Boolean, error: String? = null) {
        _state.value = _state.value.copy(
            running = false,
            error = error,
            lastSuccess = success,
            lastCancelled = false,
        )
    }

    /**
     * 操作被取消：**不算成功**（`lastSuccess = false`）。
     *
     * [error] 置 **null**：取消不是「失败」，红色失败文案不该出现；取消状态由
     * [State.lastCancelled] 承载，由界面自行决定怎么呈现。
     */
    fun finishCancelled() {
        _state.value = _state.value.copy(
            running = false,
            error = null,
            lastSuccess = false,
            lastCancelled = true,
        )
    }
}