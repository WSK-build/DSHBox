package com.dshbox.app.runtime

/**
 * Node 导入后的提示判定（纯函数，便于 JVM 单测）。
 *
 * 新手引导只装默认推荐版本，不做任何回退；版本兼容/回退只面向老用户在
 * 设置页里做。这里只保留「装好了但连带动作失败」的告警判定。
 */
object NodeImportGuidance {

    /**
     * 是否应提示「node 装好了但 DSH 起不来」。
     *
     * 仅当 **DSH 层确实在位** 时才提示：新手引导的 node 步里 DSH 还没装，
     * 起不来是预期状态 —— 此时报「版本可能不兼容」是误报。
     */
    fun shouldWarnDshStartFailure(
        dshLayerInstalled: Boolean,
        dshStartFailed: Boolean,
    ): Boolean = dshLayerInstalled && dshStartFailed
}
