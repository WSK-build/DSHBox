package com.dshbox.app.service

import android.content.Intent

/**
 * 开机启动策略（纯函数）：仅当收到系统开机完成广播、且「应用自启沙箱和 DSH」
 * 开关已开启时才在开机后拉起服务。其余任何 action（如应用被系统替换重装）
 * 或开关关闭一律不启动。判断收口在此，便于单测锁定。
 */
internal fun shouldStartOnBoot(action: String?, autoStartEnabled: Boolean): Boolean =
    action == Intent.ACTION_BOOT_COMPLETED && autoStartEnabled
