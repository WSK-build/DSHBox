package com.dshbox.app.signals

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 会话信号两项偏好（与 [com.dshbox.app.ui.theme.AppDshBehaviorState] 同构的
 * 轻量方案，共用同一 `app_settings` SharedPreferences 文件）。两项均**默认关**：
 *
 * - **对话结束通知**：开启后 DSH 一次 agent 对话结束（turn/end + completed）
 *   发一条普通通知（含最后一条 assistant 正文预览），对话进行中另有 ongoing
 *   低优先通知展示正文滚动预览。
 * - **任务完成震动**：开启后对话完成时 200ms 单震（与通知各自独立查开关）。
 *
 * 事件源：DSH 本机 API 的 `session/follow` 流（DshApiConnector → DshConversationStore）。
 *
 * 状态以 `mutableStateOf` 承载：设置页写入即时反映到 UI；SignalNotifyService
 * 分发时读现值判定，两开关关着时既不通知也不震动。
 */
object AppSignalPrefs {
    /** 与 AppThemeState / AppLocaleState / AppDshBehaviorState 共用同一 SharedPreferences 文件。 */
    private const val PREFS_NAME = "app_settings"

    private const val KEY_CONVERSATION_NOTIFY = "signal_conversation_notify"
    private const val KEY_TASK_VIBRATE = "signal_task_vibrate"

    /** 对话结束通知（默认关）。 */
    var conversationNotify by mutableStateOf(false)
        private set

    /** 任务完成震动（默认关）。 */
    var taskVibrate by mutableStateOf(false)
        private set

    /** 恢复两项持久化值；DshApp.onCreate 调用（先于任何读取方装配）。 */
    fun load(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        conversationNotify = prefs.getBoolean(KEY_CONVERSATION_NOTIFY, false)
        taskVibrate = prefs.getBoolean(KEY_TASK_VIBRATE, false)
    }

    fun setConversationNotify(context: Context, value: Boolean) {
        conversationNotify = value
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_CONVERSATION_NOTIFY, value)
            .apply()
    }

    fun setTaskVibrate(context: Context, value: Boolean) {
        taskVibrate = value
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_TASK_VIBRATE, value)
            .apply()
    }
}
