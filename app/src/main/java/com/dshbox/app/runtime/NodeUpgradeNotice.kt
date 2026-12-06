package com.dshbox.app.runtime

import android.content.Context
import com.dshbox.app.BuildConfig
import com.dshbox.app.common.NodePresets

/**
 * 「旧版 Node 升级提示」的一次性判定。
 *
 * 口径：**每个 App 版本（versionCode）最多检测/提示一次**。同一次安装内，
 * 无论用户选择「暂不升级」还是「前往升级」，后续启动都不再弹；只有 App 升级到
 * 新的 versionCode 才会重新检测。同一版本的覆盖安装也不会重复弹。
 */
object NodeUpgradeNotice {

    /** 与其余应用级偏好共用同一 SharedPreferences 文件。 */
    private const val PREFS_NAME = "app_settings"

    private const val KEY_LAST_CHECKED_VERSION_CODE =
        "node_upgrade_notice_last_checked_version_code"

    /**
     * 读取当前安装的 Node 版本并判断是否应弹升级提示；**调用即标记本版本已检测**。
     *
     * @return 仅当当前 versionCode 尚未检测过且安装的是旧版 `24.19.0` 时返回 true。
     */
    fun shouldPrompt(context: Context, nodeVersion: String?): Boolean {
        // 版本读不出时**不标记**本版本已检测：层可能尚未就绪/安装中，等下一次
        // 启动读到实际版本再判定。否则一次瞬时读取失败会把本版本的提示永久吞掉。
        if (nodeVersion.isNullOrBlank()) return false
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val lastChecked = prefs.getInt(KEY_LAST_CHECKED_VERSION_CODE, 0)
        val currentVersionCode = BuildConfig.VERSION_CODE
        val shouldPrompt = shouldPromptForVersion(
            nodeVersion = nodeVersion,
            lastCheckedVersionCode = lastChecked,
            currentVersionCode = currentVersionCode,
        )
        // 无论是否命中旧版都记下「本版本已检测」，保证同一 versionCode 只检测一次。
        // 调用方在 IO 线程执行，用 commit() 同步落盘，避免弹窗刚出现进程被杀后
        // apply 的异步写丢失、下次启动又弹一次。
        prefs.edit().putInt(KEY_LAST_CHECKED_VERSION_CODE, currentVersionCode).commit()
        return shouldPrompt
    }

    /**
     * 纯函数：本版本是否还需要检测，以及是否命中旧版。
     *
     * @param nodeVersion 实际安装的 Node 版本（读不出为 null）。
     * @param lastCheckedVersionCode 上次已检测的 App versionCode；0 = 从未检测。
     * @param currentVersionCode 当前 App versionCode。
     */
    internal fun shouldPromptForVersion(
        nodeVersion: String?,
        lastCheckedVersionCode: Int,
        currentVersionCode: Int,
    ): Boolean = lastCheckedVersionCode != currentVersionCode &&
        nodeVersion == NodePresets.V24_19_0.version
}
