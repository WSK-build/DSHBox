package com.dshbox.app.runtime

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Node 导入后的提示判定（纯函数）。
 *
 * 新手引导只装默认推荐版本，不做任何版本回退；这里只覆盖
 * 「node 装好了但 DSH 起不来」的告警条件 —— 仅 DSH 层确实在位时才提示
 * （新手引导的 node 步里 DSH 还没装，起不来是预期状态，报「版本不兼容」
 * 是误报）。
 */
class NodeImportGuidanceTest {

    @Test
    fun dshWarning_shownWhenDshInstalledAndStartFailed() {
        assertTrue(
            NodeImportGuidance.shouldWarnDshStartFailure(
                dshLayerInstalled = true,
                dshStartFailed = true,
            ),
        )
    }

    @Test
    fun dshWarning_notShownWhenDshNotInstalled() {
        // 新手引导 node 步：DSH 还没装 → 起不来是预期状态，不得误报。
        assertFalse(
            NodeImportGuidance.shouldWarnDshStartFailure(
                dshLayerInstalled = false,
                dshStartFailed = true,
            ),
        )
    }

    @Test
    fun dshWarning_notShownWhenStartSucceeded() {
        assertFalse(
            NodeImportGuidance.shouldWarnDshStartFailure(
                dshLayerInstalled = true,
                dshStartFailed = false,
            ),
        )
    }
}
