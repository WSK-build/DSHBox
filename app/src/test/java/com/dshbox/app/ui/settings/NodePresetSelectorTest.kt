package com.dshbox.app.ui.settings

import com.dshbox.app.common.NodePresets
import com.dshbox.app.common.NodeRangeVerdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 在线 node 页版本选择器的纯逻辑。
 *
 * 覆盖三块：
 * 1. 切换确认的原因判定（四象限：旧版 / 不兼容 / 两者 / 无）；
 * 2. header「当前安装版本」的三态（已装可读 / 已装读不出 / 未安装）；
 * 3. 「不兼容」只认明确的 NOT_SATISFIED（UNKNOWN 不标记、不锁死）。
 */
class NodePresetSelectorTest {

    private val recommended = NodePresets.V26_14_0
    private val compatible = NodePresets.V24_23_0
    private val legacy = NodePresets.V24_19_0

    // ---------------------------------------------------- 确认原因四象限

    @Test
    fun confirm_none_whenNoReasonHit() {
        assertEquals(
            NodeSwitchConfirm.NONE,
            nodeSwitchConfirm(recommended, NodeRangeVerdict.SATISFIED),
        )
        assertEquals(
            NodeSwitchConfirm.NONE,
            nodeSwitchConfirm(compatible, NodeRangeVerdict.SATISFIED),
        )
    }

    @Test
    fun confirm_none_whenVerdictIsUnknown() {
        // UNKNOWN（DSH 没声明 engines.node）**不**触发确认：不知道 ≠ 不兼容，
        // 更不能因此拦住用户。
        assertEquals(
            NodeSwitchConfirm.NONE,
            nodeSwitchConfirm(recommended, NodeRangeVerdict.UNKNOWN),
        )
        // 旧版 + UNKNOWN → 仍只命中「旧版」一条。
        assertEquals(
            NodeSwitchConfirm.LEGACY,
            nodeSwitchConfirm(legacy, NodeRangeVerdict.UNKNOWN),
        )
    }

    @Test
    fun confirm_legacyOnly() {
        assertEquals(
            NodeSwitchConfirm.LEGACY,
            nodeSwitchConfirm(legacy, NodeRangeVerdict.SATISFIED),
        )
    }

    @Test
    fun confirm_incompatibleOnly() {
        assertEquals(
            NodeSwitchConfirm.INCOMPATIBLE,
            nodeSwitchConfirm(recommended, NodeRangeVerdict.NOT_SATISFIED),
        )
        assertEquals(
            NodeSwitchConfirm.INCOMPATIBLE,
            nodeSwitchConfirm(compatible, NodeRangeVerdict.NOT_SATISFIED),
        )
    }

    @Test
    fun confirm_legacyAndIncompatible_mergedIntoOne() {
        // 两者都命中 → 合并成一个原因（只弹一次确认）。
        assertEquals(
            NodeSwitchConfirm.LEGACY_AND_INCOMPATIBLE,
            nodeSwitchConfirm(legacy, NodeRangeVerdict.NOT_SATISFIED),
        )
    }

    @Test
    fun isIncompatible_onlyForNotSatisfied() {
        assertTrue(isIncompatible(NodeRangeVerdict.NOT_SATISFIED))
        assertFalse(isIncompatible(NodeRangeVerdict.SATISFIED))
        assertFalse(isIncompatible(NodeRangeVerdict.UNKNOWN))
    }

    @Test
    fun presetOrderIsStable() {
        assertEquals(
            listOf("26.14.0", "24.23.0", "24.19.0"),
            NodePresets.ALL.map { it.version },
        )
    }

    // -------------------------------------------- 当前安装版本三态回退

    @Test
    fun installedVersion_installed_usesActualVersion() {
        assertEquals(
            "24.19.0",
            nodeInstalledVersionLabel(nodeLayerInstalled = true, installedVersion = "24.19.0"),
        )
    }

    @Test
    fun installedVersion_notInstalled_isNull() {
        // 未安装 → null（界面显示「未安装」），**不**拿默认预设冒充已安装版本。
        assertNull(nodeInstalledVersionLabel(nodeLayerInstalled = false, installedVersion = null))
    }

    @Test
    fun installedVersion_installedButUnreadable_isNull() {
        // 已装但版本读不出 → null（界面显示「未知」）。
        assertNull(nodeInstalledVersionLabel(nodeLayerInstalled = true, installedVersion = null))
        assertNull(nodeInstalledVersionLabel(nodeLayerInstalled = true, installedVersion = "  "))
    }

    @Test
    fun installedVersion_notInstalledIgnoresStaleValue() {
        // 未安装时即便手里有历史版本串，也不显示它（那不是当前安装版本）。
        assertNull(
            nodeInstalledVersionLabel(nodeLayerInstalled = false, installedVersion = "24.19.0"),
        )
    }
}
