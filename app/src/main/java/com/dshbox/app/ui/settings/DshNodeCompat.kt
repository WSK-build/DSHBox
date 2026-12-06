package com.dshbox.app.ui.settings

import com.dshbox.app.common.DshNodeCompatibility
import com.dshbox.app.common.NodeRangeVerdict
import com.dshbox.app.runtime.DshSourceProbe

/**
 * DSH × Node 的兼容判定与安装确认（纯函数，供 JVM 单测）。
 *
 * 判定口径与产品语义一致：
 * - **UNKNOWN 不锁死**：DSH 没声明 `engines.node`、镜像没同步、或声明解析不了，
 *   都判 UNKNOWN —— 不知道 ≠ 不兼容，不能因此拦住用户；
 * - **不兼容只是提示**：允许用户确认后继续尝试，不置灰、不锁死。
 */
internal object DshNodeCompat {

    /**
     * 某个 DSH 版本与当前 node 版本的兼容判定。
     *
     * @param probe 源探测结果（携带各版本的 `engines.node`）。
     * @param version 待判定的 DSH 版本。
     * @param nodeVersion 当前已安装的 node 版本；null = 读不出。
     */
    fun dshNodeVerdict(
        probe: DshSourceProbe?,
        version: String,
        nodeVersion: String?,
    ): NodeRangeVerdict {
        val engines = probe?.enginesNodeByVersion?.get(version)
        // 该版本没有 engines 声明（镜像没同步）→ UNKNOWN。
        if (engines == null) return NodeRangeVerdict.UNKNOWN
        return DshNodeCompatibility.check(nodeVersion, engines)
    }

    /**
     * 是否显示「不兼容」短标签。
     *
     * 只认明确的 NOT_SATISFIED；UNKNOWN / SATISFIED 都不显示。
     */
    fun isIncompatible(verdict: NodeRangeVerdict): Boolean =
        verdict == NodeRangeVerdict.NOT_SATISFIED

    /**
     * 安装确认的原因。
     *
     * 降级与不兼容**可能同时命中** —— 此时只弹**一次**合并确认，不连续弹两个。
     */
    enum class Confirm {
        /** 无需确认（直接安装）。 */
        NONE,

        /** 仅降级（装比已装更旧的 DSH）。 */
        DOWNGRADE,

        /** 仅 node 不兼容。 */
        INCOMPATIBLE,

        /** 同时降级且不兼容（合并为一次确认）。 */
        DOWNGRADE_AND_INCOMPATIBLE,
    }

    /** 四象限判定（纯函数）。 */
    fun dshInstallConfirm(downgrade: Boolean, incompatible: Boolean): Confirm = when {
        downgrade && incompatible -> Confirm.DOWNGRADE_AND_INCOMPATIBLE
        downgrade -> Confirm.DOWNGRADE
        incompatible -> Confirm.INCOMPATIBLE
        else -> Confirm.NONE
    }

    /**
     * 确认弹窗正文对应的字符串资源 id。
     *
     * 抽成纯函数是为了让**占位符个数**可被单测钉住：
     * `dsh_update_downgrade_msg` 有两个占位符（版本 + 源名），
     * 另两条没有占位符 —— 统一按一种参数个数调用会抛
     * `MissingFormatArgumentException`。调用方必须按本函数返回的资源
     * 分别提供对应数量的参数。
     */
    fun dshInstallConfirmMessageRes(reason: Confirm): Int = when (reason) {
        Confirm.DOWNGRADE -> com.dshbox.app.R.string.dsh_update_downgrade_msg
        Confirm.INCOMPATIBLE -> com.dshbox.app.R.string.dsh_update_incompatible_msg
        Confirm.DOWNGRADE_AND_INCOMPATIBLE ->
            com.dshbox.app.R.string.dsh_update_downgrade_incompatible_msg
        Confirm.NONE -> com.dshbox.app.R.string.dsh_update_incompatible_msg
    }

    /**
     * 确认弹窗正文需要的**额外参数个数**（不含版本号等固定参数）。
     *
     * 供调用方与单测核对：DOWNGRADE 需要 2 个（版本、源名），其余需要 0 个。
     */
    fun dshInstallConfirmArgCount(reason: Confirm): Int = when (reason) {
        Confirm.DOWNGRADE -> 2
        else -> 0
    }
}
