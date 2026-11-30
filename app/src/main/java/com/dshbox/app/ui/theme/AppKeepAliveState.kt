package com.dshbox.app.ui.theme

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 「权限与保活」的用户开关（与 [AppDshBehaviorState] 同构的轻量方案，共用
 * 同一 `app_settings` SharedPreferences 文件）。**全部默认关闭**：保活类
 * 能力把选择权完全交给用户，任何一项都不默认开启，各项互相独立、可单独
 * 插拔（读取方各自读现值，互不联动）。
 *
 * - **前台保持亮屏**（[keepScreenOn]）：整个应用处于前台期间窗口保持
 *   `FLAG_KEEP_SCREEN_ON`（MainActivity 读现值，离开前台即摘除）。
 * - **悬浮圆球**（[floatingBall]）：在其他应用与桌面之上显示线条风格圆球
 *   （`keepalive/` 模块读现值装配/卸载悬浮窗）。
 * - **熄屏继续运行**（[wakeLockWhileDshRunning]）：DSH 运行期间前台服务
 *   持有 `PARTIAL_WAKE_LOCK`（SandboxService 读现值随 DSH 状态获取/释放）。
 *
 * 状态以 `mutableStateOf` 承载：设置页写入即时反映到 UI，各读取方在组合/
 * 装配期读现值即得到持久化值。
 */
object AppKeepAliveState {

    /** 与 [AppThemeState] / [AppLocaleState] / [AppDshBehaviorState] 共用同一 SharedPreferences 文件。 */
    private const val PREFS_NAME = "app_settings"

    private const val KEY_KEEP_SCREEN_ON = "keep_alive_keep_screen_on"
    private const val KEY_FLOATING_BALL = "keep_alive_floating_ball"
    private const val KEY_WAKE_LOCK_WHILE_DSH = "keep_alive_wake_lock_while_dsh"

    /** 整个应用前台期间是否保持屏幕常亮（默认关）。 */
    var keepScreenOn by mutableStateOf(false)
        private set

    /** 是否在其他应用之上显示悬浮圆球（默认关）。 */
    var floatingBall by mutableStateOf(false)
        private set

    /** DSH 运行期间是否持有唤醒锁（默认关）。 */
    var wakeLockWhileDshRunning by mutableStateOf(false)
        private set

    /** 恢复持久化值；DshApp.onCreate 调用（先于任何读取方装配）。 */
    fun load(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        keepScreenOn = prefs.getBoolean(KEY_KEEP_SCREEN_ON, false)
        floatingBall = prefs.getBoolean(KEY_FLOATING_BALL, false)
        wakeLockWhileDshRunning = prefs.getBoolean(KEY_WAKE_LOCK_WHILE_DSH, false)
    }

    fun setKeepScreenOn(context: Context, value: Boolean) {
        keepScreenOn = value
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_KEEP_SCREEN_ON, value)
            .apply()
    }

    fun setFloatingBall(context: Context, value: Boolean) {
        floatingBall = value
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_FLOATING_BALL, value)
            .apply()
    }

    fun setWakeLockWhileDshRunning(context: Context, value: Boolean) {
        wakeLockWhileDshRunning = value
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_WAKE_LOCK_WHILE_DSH, value)
            .apply()
    }
}
