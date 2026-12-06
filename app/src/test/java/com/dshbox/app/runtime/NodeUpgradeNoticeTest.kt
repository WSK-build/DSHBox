package com.dshbox.app.runtime

import com.dshbox.app.common.NodePresets
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 旧版 Node 升级提示：每个 App versionCode 最多检测一次。
 */
class NodeUpgradeNoticeTest {

    @Test
    fun promptsForLegacyVersionOnNewAppVersion() {
        assertTrue(
            NodeUpgradeNotice.shouldPromptForVersion(
                nodeVersion = NodePresets.V24_19_0.version,
                lastCheckedVersionCode = 15,
                currentVersionCode = 16,
            ),
        )
    }

    @Test
    fun doesNotPromptAgainWithinTheSameAppVersion() {
        assertFalse(
            NodeUpgradeNotice.shouldPromptForVersion(
                nodeVersion = NodePresets.V24_19_0.version,
                lastCheckedVersionCode = 16,
                currentVersionCode = 16,
            ),
        )
    }

    @Test
    fun doesNotPromptForCurrentOrUnknownVersionEvenOnNewAppVersion() {
        assertFalse(
            NodeUpgradeNotice.shouldPromptForVersion(
                nodeVersion = NodePresets.V24_23_0.version,
                lastCheckedVersionCode = 15,
                currentVersionCode = 16,
            ),
        )
        assertFalse(
            NodeUpgradeNotice.shouldPromptForVersion(
                nodeVersion = NodePresets.V26_14_0.version,
                lastCheckedVersionCode = 15,
                currentVersionCode = 16,
            ),
        )
        assertFalse(
            NodeUpgradeNotice.shouldPromptForVersion(
                nodeVersion = null,
                lastCheckedVersionCode = 15,
                currentVersionCode = 16,
            ),
        )
    }

    @Test
    fun firstEverLaunchIsTreatedAsANewAppVersion() {
        assertTrue(
            NodeUpgradeNotice.shouldPromptForVersion(
                nodeVersion = NodePresets.V24_19_0.version,
                lastCheckedVersionCode = 0,
                currentVersionCode = 16,
            ),
        )
    }

    @Test
    fun sameVersionReinstallDoesNotPromptAgain() {
        // 同一 versionCode 的覆盖安装/重启都不再弹。
        assertFalse(
            NodeUpgradeNotice.shouldPromptForVersion(
                nodeVersion = NodePresets.V24_19_0.version,
                lastCheckedVersionCode = 15,
                currentVersionCode = 15,
            ),
        )
    }
}
