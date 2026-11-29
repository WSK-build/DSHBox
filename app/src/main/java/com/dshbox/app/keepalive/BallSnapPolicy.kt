package com.dshbox.app.keepalive

/**
 * 悬浮球的贴边几何纯函数：判缘、收边落点与遮挡比例集中在这一处，
 * 供 [FloatingBallView] 松手/空闲收边时调用（JVM 单测锁口径，见
 * `BallSnapPolicyTest`）。
 *
 * 口径与页内悬浮球一致（`DshWebViewScreen` 的 `retractedCenterX`）：
 *  - 判缘以**球心**为准，输入 [SettleResult] 的 x 就是球心 X（像素）；
 *  - 贴边判定取**严格小于**：球心距缘恰等于阈值不吸附；
 *  - 收边后**只露出直径的 [VISIBLE_FRACTION]**（1/4），其余出屏——球心因此
 *    悬在屏缘之外 `r·(1-2f)` 处，这是收边态的本意，不做 coerce 夹回；
 *  - 退化输入（屏幕非正宽、半径非正）不做任何吸附，原样返回。
 */
object BallSnapPolicy {

    /** 收边态透明度：约 45%（描边球太透会整颗消失在浅色壁纸上）。 */
    const val RETRACTED_ALPHA = 0.45f

    /** 收边态体态：轻微收缩 0.96，避免“贴住即死”的观感（与页内球同值）。 */
    const val RETRACTED_SCALE = 0.96f

    /** 收边后屏内可见宽度占直径的比例：1/4（页内球同口径）。 */
    const val VISIBLE_FRACTION = 0.25f

    /** 一次吸附判定的落点：落定后的球心 X 与是否进入收边态。 */
    data class SettleResult(val centerX: Float, val retracted: Boolean)

    /**
     * 球心 [x] 是否应贴边：距最近的水平缘严格小于 [edgeInset]。
     * 越界用负距离表达，天然命中；屏幕非正宽时永不吸附。
     */
    fun shouldRetract(x: Float, edgeInset: Float, screenW: Float): Boolean {
        if (screenW <= 0f) return false
        return x < edgeInset || screenW - x < edgeInset
    }

    /**
     * 松手落定：[x] 为球心 X，[edgeInset] 为吸附阈值（像素），[screenW] 为屏宽，
     * [radius] 为球半径。命中左/右缘时返回收边落点并标记收边；否则原位不吸附。
     */
    fun settlePosition(x: Float, edgeInset: Float, screenW: Float, radius: Float): SettleResult {
        if (screenW <= 0f || radius <= 0f) return SettleResult(x, retracted = false)
        if (!shouldRetract(x, edgeInset, screenW)) return SettleResult(x, retracted = false)
        return SettleResult(retractedCenterX(x <= screenW / 2f, screenW, radius), retracted = true)
    }

    /**
     * 收边态球心 X。
     *
     * 可见宽度 = 2r·f，屏内只留这么宽，所以球心距缘 = r − 2r·f = r·(1−2f)。
     * f=0.25 时球心距缘 +0.5r，即悬在屏缘之外半个半径。
     */
    fun retractedCenterX(leftEdge: Boolean, screenW: Float, radius: Float): Float {
        if (screenW <= 0f || radius <= 0f) return if (leftEdge) 0f else screenW
        val out = radius * (1f - 2f * VISIBLE_FRACTION)
        return if (leftEdge) -out else screenW + out
    }

    /** 最近的水平缘：中缝取左（与页内球 `nearestHorizontalEdge` 同一口径）。 */
    fun nearestLeft(centerX: Float, screenW: Float): Boolean = centerX <= screenW / 2f
}
