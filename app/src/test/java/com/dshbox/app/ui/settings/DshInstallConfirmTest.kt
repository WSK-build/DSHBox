package com.dshbox.app.ui.settings

import com.dshbox.app.common.DshNpmSource
import com.dshbox.app.common.NodeRangeVerdict
import com.dshbox.app.common.UiText
import com.dshbox.app.runtime.DshSourceProbe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * DSH 在线更新页的兼容判定与**一次**确认。
 *
 * 覆盖：
 * 1. `dshNodeVerdict` 的三态（SATISFIED / UNKNOWN / NOT_SATISFIED），
 *    含「该版本没有 engines 声明 → UNKNOWN」；
 * 2. `dshInstallConfirm` 的四象限（降级 / 不兼容 / 两者 / 无）——
 *    两者同时命中时合并成**一次**确认，不连续弹两个。
 */
class DshInstallConfirmTest {

    private val source = DshNpmSource(
        name = UiText.Raw("test"),
        url = "https://registry.example.org",
        note = UiText.Raw(""),
    )

    private fun probe(engines: Map<String, String>): DshSourceProbe = DshSourceProbe(
        source = source,
        reachable = true,
        latencyMs = 10L,
        latestVersion = "0.2.3-alpha.3",
        versions = engines.keys.toList(),
        enginesNodeByVersion = engines,
    )

    // ------------------------------------------------------------- 判定

    @Test
    fun verdict_satisfied_whenNodeInRange() {
        val p = probe(mapOf("0.2.3-alpha.2" to "^24.22.3 || >=26.13.1"))
        assertEquals(
            NodeRangeVerdict.SATISFIED,
            DshNodeCompat.dshNodeVerdict(p, "0.2.3-alpha.2", "26.14.0"),
        )
    }

    @Test
    fun verdict_notSatisfied_whenNodeOutOfRange() {
        val p = probe(mapOf("0.2.3-alpha.2" to "^24.22.3 || >=26.13.1"))
        assertEquals(
            NodeRangeVerdict.NOT_SATISFIED,
            DshNodeCompat.dshNodeVerdict(p, "0.2.3-alpha.2", "24.19.0"),
        )
    }

    @Test
    fun verdict_unknown_whenVersionHasNoEnginesDeclaration() {
        // 镜像没同步该版本的 engines → UNKNOWN（不知道 ≠ 不兼容）。
        val p = probe(mapOf("0.2.3-alpha.2" to ">=24.9.0"))
        assertEquals(
            NodeRangeVerdict.UNKNOWN,
            DshNodeCompat.dshNodeVerdict(p, "0.2.3-alpha.3", "24.19.0"),
        )
    }

    @Test
    fun verdict_unknown_whenProbeIsNull() {
        assertEquals(
            NodeRangeVerdict.UNKNOWN,
            DshNodeCompat.dshNodeVerdict(null, "0.2.3-alpha.2", "24.19.0"),
        )
    }

    @Test
    fun verdict_unknown_whenNodeVersionUnreadable() {
        // node 版本读不出 → UNKNOWN，不阻塞。
        val p = probe(mapOf("0.2.3-alpha.2" to ">=24.9.0"))
        assertEquals(
            NodeRangeVerdict.UNKNOWN,
            DshNodeCompat.dshNodeVerdict(p, "0.2.3-alpha.2", null),
        )
    }

    @Test
    fun isIncompatible_onlyForNotSatisfied() {
        assertTrue(DshNodeCompat.isIncompatible(NodeRangeVerdict.NOT_SATISFIED))
        assertFalse(DshNodeCompat.isIncompatible(NodeRangeVerdict.SATISFIED))
        assertFalse(DshNodeCompat.isIncompatible(NodeRangeVerdict.UNKNOWN))
    }

    // ------------------------------------------------------- 确认四象限

    @Test
    fun confirm_none_whenNothingHit() {
        assertEquals(
            DshNodeCompat.Confirm.NONE,
            DshNodeCompat.dshInstallConfirm(downgrade = false, incompatible = false),
        )
    }

    @Test
    fun confirm_downgrade_only() {
        assertEquals(
            DshNodeCompat.Confirm.DOWNGRADE,
            DshNodeCompat.dshInstallConfirm(downgrade = true, incompatible = false),
        )
    }

    @Test
    fun confirm_incompatible_only() {
        assertEquals(
            DshNodeCompat.Confirm.INCOMPATIBLE,
            DshNodeCompat.dshInstallConfirm(downgrade = false, incompatible = true),
        )
    }

    @Test
    fun confirm_downgradeAndIncompatible_mergedIntoOne() {
        // 两者同时命中 → 合并成一个原因（只弹一次确认）。
        assertEquals(
            DshNodeCompat.Confirm.DOWNGRADE_AND_INCOMPATIBLE,
            DshNodeCompat.dshInstallConfirm(downgrade = true, incompatible = true),
        )
    }

    // ------------------------------------------- 弹窗正文的占位符个数

    /**
     * 弹窗正文的**占位符个数**必须与调用处传的参数个数一致。
     *
     * `dsh_update_downgrade_msg` 有两个占位符（%1$s 版本、%2$s 源名），另两条
     * 没有占位符。统一传一个参数会在 Android 上抛 MissingFormatArgumentException
     * —— 崩溃级 bug，故把个数关系钉进单测。
     */
    @Test
    fun confirmMessage_downgradeNeedsTwoArgs() {
        assertEquals(
            2,
            DshNodeCompat.dshInstallConfirmArgCount(DshNodeCompat.Confirm.DOWNGRADE),
        )
    }

    @Test
    fun confirmMessage_othersNeedNoArgs() {
        assertEquals(
            0,
            DshNodeCompat.dshInstallConfirmArgCount(DshNodeCompat.Confirm.INCOMPATIBLE),
        )
        assertEquals(
            0,
            DshNodeCompat.dshInstallConfirmArgCount(
                DshNodeCompat.Confirm.DOWNGRADE_AND_INCOMPATIBLE,
            ),
        )
    }

    @Test
    fun confirmMessage_resourceIdMatchesReason() {
        assertEquals(
            com.dshbox.app.R.string.dsh_update_downgrade_msg,
            DshNodeCompat.dshInstallConfirmMessageRes(DshNodeCompat.Confirm.DOWNGRADE),
        )
        assertEquals(
            com.dshbox.app.R.string.dsh_update_incompatible_msg,
            DshNodeCompat.dshInstallConfirmMessageRes(DshNodeCompat.Confirm.INCOMPATIBLE),
        )
        assertEquals(
            com.dshbox.app.R.string.dsh_update_downgrade_incompatible_msg,
            DshNodeCompat.dshInstallConfirmMessageRes(
                DshNodeCompat.Confirm.DOWNGRADE_AND_INCOMPATIBLE,
            ),
        )
    }
}
