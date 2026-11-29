package com.dshbox.app.keepalive

/**
 * 面板预览的固定节拍纯函数：节拍按**开始时刻**对表，取帧耗时不算进间隔，
 * 避免出现「取帧 → 再等一个整间隔」的累加漂移。
 *
 * 口径：
 *  - 下一拍固定是上一拍 + 间隔；这一拍提前完成就多歇一会，超时完成就立刻补拍；
 *  - 落队超过一拍时**丢弃积压**（从当下重新对表），不做连环补拍——服务端
 *    本来就按节流间隔拒帧，补拍只会白跑 binder 往返。
 *
 * 供 [KeepAliveBallController] 的预览循环调用（JVM 单测锁口径，
 * 见 `PreviewBeatPolicyTest`）。
 */
object PreviewBeatPolicy {

    /**
     * 推进节拍：[nextBeatAt] 为按计划应取下一帧的时刻，[now] 为本次取帧
     * 完成后的时刻，[intervalMs] 为节拍间隔。返回实际要等的下一拍时刻：
     * 未落队时是「上一拍 + 间隔」，落队时收敛到 [now]。
     */
    fun advanceBeat(nextBeatAt: Long, now: Long, intervalMs: Long): Long {
        val scheduled = nextBeatAt + intervalMs
        return if (scheduled < now) now else scheduled
    }

    /** 距 [nextBeatAt] 还要等多久（毫秒，非负；[now] 已过该时刻则回 0，立即补拍）。 */
    fun remainingDelay(nextBeatAt: Long, now: Long): Long = (nextBeatAt - now).coerceAtLeast(0L)
}
