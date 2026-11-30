package com.dshbox.app.ui.theme

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 「应用自启沙箱和 DSH」单项偏好：与 [AppThemeState] /
 * [AppDshBehaviorState] 同构的轻量方案，共用同一 `app_settings`
 * SharedPreferences 文件。开启后用户打开应用即自动拉起沙箱与 DSH，
 * 走通知栏「启动」按钮同一条路径（先沙箱后 DSH、幂等）。
 *
 * 状态以 `mutableStateOf` 承载：设置页写入即时反映到 UI，进程启动期
 * （DshApp.initializeBrowserTools）读取现值即得到持久化值。
 */
object AppAutoStartState {
    /** 与 [AppThemeState] / [AppLocaleState] 共用同一 SharedPreferences 文件。 */
    private const val PREFS_NAME = "app_settings"

    private const val KEY_APP_AUTO_START = "app_autostart"

    /** 打开应用时是否自动拉起沙箱与 DSH（默认关，保持既有行为）。 */
    var autoStart by mutableStateOf(false)
        private set

    /** 恢复持久化值；DshApp.onCreate 调用（先于 initializeBrowserTools 读取）。 */
    fun load(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        autoStart = prefs.getBoolean(KEY_APP_AUTO_START, false)
    }

    fun setAutoStart(context: Context, value: Boolean) {
        autoStart = value
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_APP_AUTO_START, value)
            .apply()
    }
}
