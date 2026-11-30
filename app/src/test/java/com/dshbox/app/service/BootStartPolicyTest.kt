package com.dshbox.app.service

import android.content.Intent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 开机启动策略：仅「开机完成广播 + 自启开关开启」才拉起服务；开关关闭或
 * 其它 action（如应用被替换、action 缺失）一律不启动。
 */
class BootStartPolicyTest {

    @Test
    fun bootCompletedWithAutoStartEnabledStarts() {
        assertTrue(shouldStartOnBoot(Intent.ACTION_BOOT_COMPLETED, true))
    }

    @Test
    fun bootCompletedWithAutoStartDisabledDoesNotStart() {
        assertFalse(shouldStartOnBoot(Intent.ACTION_BOOT_COMPLETED, false))
    }

    @Test
    fun packageReplacedActionDoesNotStart() {
        assertFalse(shouldStartOnBoot(Intent.ACTION_MY_PACKAGE_REPLACED, true))
    }

    @Test
    fun nullActionDoesNotStart() {
        assertFalse(shouldStartOnBoot(null, true))
    }
}
