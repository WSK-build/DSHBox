package com.dshbox.app.keepalive

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 面板预览固定节拍单测：[PreviewBeatPolicy] 的推进口径。
 *
 *  - 节拍按「开始时刻」对表，取帧耗时不算进间隔：这一拍提前完成就多歇，
 *    不会出现「取帧 → 再等一个整间隔」的累加漂移；
 *  - 落队超过一拍时丢弃积压（收敛到当下），不做连环补拍；
 *  - 剩余等待非负：已过拍点回 0，立即补拍。
 */
class PreviewBeatPolicyTest {

    private val interval = 250L

    // ── 推进节拍 ─────────────────────────────────────────────────────────

    @Test
    fun `beat stays on schedule when the frame arrives early`() {
        // 节拍点 1000，取帧 40ms 完成（1040）：下一拍仍是 1250，歇 210ms
        assertEquals(1_250L, PreviewBeatPolicy.advanceBeat(1_000L, 1_040L, interval))
        assertEquals(210L, PreviewBeatPolicy.remainingDelay(1_250L, 1_040L))
    }

    @Test
    fun `beat does not accumulate the frame fetch time`() {
        // 逐拍推演：取帧耗时（80ms）不计入间隔，拍点保持 250ms 等距
        var beat = 0L
        var now = 0L
        repeat(5) {
            now += 80L // 每拍取帧耗时
            beat = PreviewBeatPolicy.advanceBeat(beat, now, interval)
            now = beat // 醒来即下一拍开始
        }
        assertEquals(1_250L, beat) // 5 拍 = 5 × 250，而不是 5 × (250 + 80)
    }

    @Test
    fun `overrun fires the next beat immediately`() {
        // 取帧 300ms 越过了拍点（1250 < 1300）：下一拍收敛到当下，立即补拍
        assertEquals(1_300L, PreviewBeatPolicy.advanceBeat(1_000L, 1_300L, interval))
        assertEquals(0L, PreviewBeatPolicy.remainingDelay(1_300L, 1_300L))
        // 补拍之后重新对表，回到 250ms 等距
        assertEquals(1_550L, PreviewBeatPolicy.advanceBeat(1_300L, 1_310L, interval))
    }

    @Test
    fun `backlog is dropped instead of burst-catching-up`() {
        // 掉队超过一拍（拍点 1000，此刻 1800）：不追赶积压，从当下重新对表
        assertEquals(1_800L, PreviewBeatPolicy.advanceBeat(1_000L, 1_800L, interval))
        assertEquals(0L, PreviewBeatPolicy.remainingDelay(1_800L, 1_800L))
    }

    // ── 剩余等待 ─────────────────────────────────────────────────────────

    @Test
    fun `remaining delay is never negative`() {
        assertEquals(0L, PreviewBeatPolicy.remainingDelay(1_000L, 1_000L))
        assertEquals(0L, PreviewBeatPolicy.remainingDelay(1_000L, 1_999L))
        assertEquals(1L, PreviewBeatPolicy.remainingDelay(1_000L, 999L))
    }
}
