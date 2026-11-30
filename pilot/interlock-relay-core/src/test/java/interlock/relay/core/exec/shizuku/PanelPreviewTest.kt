package interlock.relay.core.exec.shizuku

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 面板预览通道的纯判据：缩放尺寸与节流判定。
 *
 * 设备路径（ImageReader 帧复制、Bitmap 缩放、JPEG 压缩、编码线程）无法在 JVM 覆盖，
 * 由设备预览与代码审查负责；本测试穷举两个纯函数的全部边界，服务端行为与之一一对应
 * （见 [RelayShellService.PanelPreview]）。
 */
class PanelPreviewTest {

    private val preview = RelayShellService.PanelPreview

    // ── 缩放尺寸：最长边 ≤720、保持比例、不放大、退化输入回 null ──

    @Test
    fun `long side is capped at 720 with the aspect ratio kept`() {
        // 1080×2400（竖屏）：长边 2400 → 720，宽按比例 1080*720/2400 = 324
        assertEquals(324 to 720, preview.scaledSize(1080, 2400, 720))
        // 横屏同一张映射：宽高对调着进，长边都落在 720
        assertEquals(720 to 324, preview.scaledSize(2400, 1080, 720))
        // 1080×1920 → 405×720（1080*720/1920 = 405，整除）
        assertEquals(405 to 720, preview.scaledSize(1080, 1920, 720))
        // 方屏
        assertEquals(720 to 720, preview.scaledSize(2560, 2560, 720))
    }

    @Test
    fun `scaled result never exceeds the long side and never upscales`() {
        // 不放大：源长边已在 720 以内时原样返回
        assertEquals(640 to 360, preview.scaledSize(640, 360, 720))
        assertEquals(720 to 720, preview.scaledSize(720, 720, 720))
        assertEquals(1 to 1, preview.scaledSize(1, 1, 720))
        // 取整向 0 收敛：除不尽时最长边仍不越 720（宽 324.1 → 324）
        val (w, h) = preview.scaledSize(1081, 2401, 720)!!
        assertTrue("长边必须 ≤720", maxOf(w, h) <= 720)
        assertEquals(324 to 720, w to h)
        // 任意一组常见的竖屏源，长边都压在 720 之内
        for (source in listOf(720, 1080, 1440, 2160, 2560)) {
            val scaled = preview.scaledSize(source, 2400, 720)!!
            assertTrue(maxOf(scaled.first, scaled.second) <= 720)
        }
    }

    @Test
    fun `degenerate inputs return null instead of a guessed size`() {
        // 帧尺寸读不出（0 或负）：猜一个尺寸去缩放只会得到一幅谁也没见过的画面
        assertNull(preview.scaledSize(0, 2400, 720))
        assertNull(preview.scaledSize(1080, 0, 720))
        assertNull(preview.scaledSize(-1, -1, 720))
        // 上限非正：直接拒绝。
        assertNull(preview.scaledSize(1080, 2400, 0))
        assertNull(preview.scaledSize(1080, 2400, -720))
        // 上限小于 1px 的源时按"不放大"原样返回，仍是有效尺寸
        assertEquals(1 to 1, preview.scaledSize(1, 1, 1))
    }

    // ── 节流判定：间隔到点才放行，边界归成功侧；编码中一律 BUSY ──

    @Test
    fun `first ever request passes the gate`() {
        // 从未成功过（lastSuccessMs=0）不设门槛：面板第一次打开必须立刻有画面
        assertEquals(RelayShellService.PanelPreview.Gate.PROCEED, preview.gateVerdict(1_000L, 0L, false, 800L))
    }

    @Test
    fun `requests inside the 800ms window are throttled`() {
        assertEquals(RelayShellService.PanelPreview.Gate.THROTTLED, preview.gateVerdict(1_799L, 1_000L, false, 800L))
        assertEquals(RelayShellService.PanelPreview.Gate.THROTTLED, preview.gateVerdict(1_001L, 1_000L, false, 800L))
        assertEquals(RelayShellService.PanelPreview.Gate.THROTTLED, preview.gateVerdict(1_500L, 1_000L, false, 800L))
    }

    @Test
    fun `exactly 800ms after the last success is allowed`() {
        // 「间隔 ≥800ms」的边界归成功侧：恰好 800ms 放行，801ms 更不必说
        assertEquals(RelayShellService.PanelPreview.Gate.PROCEED, preview.gateVerdict(1_800L, 1_000L, false, 800L))
        assertEquals(RelayShellService.PanelPreview.Gate.PROCEED, preview.gateVerdict(1_801L, 1_000L, false, 800L))
        assertEquals(RelayShellService.PanelPreview.Gate.PROCEED, preview.gateVerdict(9_999L, 1_000L, false, 800L))
    }

    @Test
    fun `an encode in flight takes priority over the interval`() {
        // 上一帧仍在编码：无论间隔多长均返回 BUSY，后续请求保留上一帧，不排队堆积。
        assertEquals(RelayShellService.PanelPreview.Gate.BUSY, preview.gateVerdict(9_999L, 1_000L, true, 800L))
        assertEquals(RelayShellService.PanelPreview.Gate.BUSY, preview.gateVerdict(1_000L, 0L, true, 800L))
    }

    @Test
    fun `throttle window scales with the configured interval`() {
        // 判据按传入的下限算：同一对时刻，800ms 档节流、0ms 档放行（后者只用于对表判据本身）
        assertEquals(RelayShellService.PanelPreview.Gate.THROTTLED, preview.gateVerdict(1_500L, 1_000L, false, 800L))
        assertEquals(RelayShellService.PanelPreview.Gate.PROCEED, preview.gateVerdict(1_500L, 1_000L, false, 0L))
    }

    @Test
    fun `panel beat tier is the 250ms window`() {
        // 面板预览的固定节拍档：同一对时刻，250ms 档内节流、到点放行
        assertEquals(RelayShellService.PanelPreview.Gate.THROTTLED, preview.gateVerdict(1_200L, 1_000L, false, 250L))
        assertEquals(RelayShellService.PanelPreview.Gate.THROTTLED, preview.gateVerdict(1_249L, 1_000L, false, 250L))
        assertEquals(RelayShellService.PanelPreview.Gate.PROCEED, preview.gateVerdict(1_250L, 1_000L, false, 250L))
        assertEquals(RelayShellService.PanelPreview.Gate.PROCEED, preview.gateVerdict(1_251L, 1_000L, false, 250L))
    }
}
