package com.dshbox.app.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 系统页解析器表约束：后台页与自启动页不得混表，品牌排序稳定。
 *
 * 解析/启动本身依赖真实系统，JVM 只锁“表里放了什么、按什么顺序试”这两条
 * 契约——错位会让两行落到同一页，排序错会让用户多试几个不存在的页面。
 */
class SystemPageIntentsTest {

    @Test
    fun backgroundAndAutostartNeverShareEntries() {
        val background = SystemPageIntents.candidateKeys(SystemPage.BACKGROUND).toSet()
        val autostart = SystemPageIntents.candidateKeys(SystemPage.AUTOSTART).toSet()
        val overlap = background intersect autostart
        assertTrue("后台页与自启动页不得共用组件：$overlap", overlap.isEmpty())
    }

    @Test
    fun backgroundDoesNotContainStartupPages() {
        val background = SystemPageIntents.candidateKeys(SystemPage.BACKGROUND)
        assertTrue(
            "BACKGROUND 混入了自启动管理页：$background",
            background.none { it.contains("Startup", ignoreCase = true) },
        )
    }

    @Test
    fun everyCandidateHasComponentOrAction() {
        for (page in SystemPage.values()) {
            for (key in SystemPageIntents.candidateKeys(page)) {
                assertFalse("候选缺少组件/action：$page -> $key", key.endsWith("/null"))
            }
        }
    }

    @Test
    fun matchingBrandIsTriedFirst() {
        val vivo = SystemPageIntents.orderedKeys(SystemPage.AUTOSTART, setOf("vivo"))
        assertTrue(vivo.first().startsWith("com.vivo.permissionmanager/"))

        val xiaomi = SystemPageIntents.orderedKeys(SystemPage.BACKGROUND, setOf("xiaomi"))
        assertTrue(xiaomi.first().startsWith("com.miui.powerkeeper/"))
    }

    @Test
    fun unknownBrandKeepsTableOrder() {
        val plain = SystemPageIntents.candidateKeys(SystemPage.BACKGROUND)
        val ordered = SystemPageIntents.orderedKeys(SystemPage.BACKGROUND, setOf("acme"))
        assertEquals(plain, ordered)
    }
}
