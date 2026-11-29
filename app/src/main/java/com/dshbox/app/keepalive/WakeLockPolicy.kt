package com.dshbox.app.keepalive

/**
 * 「熄屏继续运行」唤醒锁的持有判定纯函数 + 锁标签常量。
 *
 * SandboxService 在 dshState 与保活开关的每次变化上调用 [shouldHold] 决定
 * acquire / release（JVM 单测锁口径，见 `WakeLockPolicyTest`）：
 * 唯一持有条件 = DSH 处于 READY **且** 用户开关打开，两者缺一即释放。
 */
object WakeLockPolicy {

    /** PowerManager.newWakeLock 的标签（dumpsys 可读，前缀统一 dshbox:）。 */
    const val WAKE_LOCK_TAG = "dshbox:dsh-keepalive"

    /** DSH READY 且开关打开才持锁；任何一侧翻掉立即让 release 路径接管。 */
    fun shouldHold(dshReady: Boolean, toggleOn: Boolean): Boolean = dshReady && toggleOn
}
