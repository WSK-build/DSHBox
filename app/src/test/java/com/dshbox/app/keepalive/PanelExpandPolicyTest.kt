package com.dshbox.app.keepalive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 悬浮面板展开/收起口径单测：[PanelExpandPolicy]。
 *
 *  - 收起态底部 padding 固定为小间距（缩放手柄是浮层热区，不靠 padding 占位），
 *    展开态拖动带高度落在可抓手又不挡画面的区间；
 *  - 手柄显隐：只在「收起 + 输入框展开」时让位给发送按钮，展开态常驻；
 *  - 收起还原几何：宽/高/位置夹回屏内与合法区间，0 宽/0 高等脏数据直接拒绝，
 *    不把面板顶出屏幕。
 */
class PanelExpandPolicyTest {

    // ── 常量口径 ─────────────────────────────────────────────────────────

    /** 底部间距回归锁：收起态只留呼吸位，不再出现手柄热区（34dp）级别的占位。 */
    @Test
    fun collapsedBottomPaddingIsSmallAndFixed() {
        assertEquals(10f, PanelExpandPolicy.BODY_BOTTOM_PADDING_DP, 0.0001f)
        assertTrue(PanelExpandPolicy.BODY_BOTTOM_PADDING_DP < 16f)
    }

    /** 展开态拖动带：落在 16–24dp 区间，够抓手且基本不挡预览主画面。 */
    @Test
    fun expandedDragBandStaysInUsableRange() {
        assertTrue(PanelExpandPolicy.EXPANDED_DRAG_BAND_DP >= 16f)
        assertTrue(PanelExpandPolicy.EXPANDED_DRAG_BAND_DP <= 24f)
    }

    // ── 手柄显隐 ─────────────────────────────────────────────────────────

    @Test
    fun handleHidesOnlyForCollapsedInputRow() {
        // 收起 + 输入框展开：34dp 热区会压住发送按钮，让位。
        assertFalse(PanelExpandPolicy.isResizeHandleVisible(expanded = false, inputVisible = true))
        // 其余组合（收起无输入、展开态一律常驻——预览要能继续缩放）。
        assertTrue(PanelExpandPolicy.isResizeHandleVisible(expanded = false, inputVisible = false))
        assertTrue(PanelExpandPolicy.isResizeHandleVisible(expanded = true, inputVisible = false))
        assertTrue(PanelExpandPolicy.isResizeHandleVisible(expanded = true, inputVisible = true))
    }

    // ── 收起还原几何 ─────────────────────────────────────────────────────

    /** 屏内的合法保存值原样还原，展开/收起一来回不改几何。 */
    @Test
    fun validGeometryIsRestoredAsIs() {
        val saved = PanelExpandPolicy.Geometry(widthPx = 260, x = 40, y = 100, contentHeightPx = 96)
        assertEquals(
            saved,
            PanelExpandPolicy.restoreGeometry(
                saved = saved,
                screenW = 1080,
                screenH = 1920,
                gapPx = 8,
                minWidthPx = 200,
                maxWidthPx = 340,
                minContentHeightPx = 64,
                maxContentHeightPx = 260,
            ),
        )
    }

    @Test
    fun oversizedWidthIsClampedToLimitAndScreen() {
        val restored = PanelExpandPolicy.restoreGeometry(
            saved = PanelExpandPolicy.Geometry(widthPx = 600, x = 40, y = 100, contentHeightPx = 96),
            screenW = 360,
            screenH = 800,
            gapPx = 8,
            minWidthPx = 200,
            maxWidthPx = 340,
            minContentHeightPx = 64,
            maxContentHeightPx = 260,
        )
        assertNotNull(restored)
        // 偏好上限 340，屏内可用 360−16=344：取较小的 340。
        assertEquals(340, restored!!.widthPx)
        // 保存的 x=40 放不下 340 宽（40+340+8>360）：夹到右缘只留一个边距。
        assertEquals(360 - 340 - 8, restored.x)
    }

    @Test
    fun offScreenPositionIsClampedBackIntoScreen() {
        val restored = PanelExpandPolicy.restoreGeometry(
            saved = PanelExpandPolicy.Geometry(widthPx = 260, x = -500, y = 5_000, contentHeightPx = 96),
            screenW = 1080,
            screenH = 1920,
            gapPx = 8,
            minWidthPx = 200,
            maxWidthPx = 340,
            minContentHeightPx = 64,
            maxContentHeightPx = 260,
        )
        assertNotNull(restored)
        assertEquals(8, restored!!.x)
        assertEquals(1920 - 8, restored.y)
    }

    @Test
    fun contentHeightIsClampedIntoLegalRange() {
        val tooTall = PanelExpandPolicy.restoreGeometry(
            saved = PanelExpandPolicy.Geometry(widthPx = 260, x = 40, y = 100, contentHeightPx = 9_999),
            screenW = 1080,
            screenH = 1920,
            gapPx = 8,
            minWidthPx = 200,
            maxWidthPx = 340,
            minContentHeightPx = 64,
            maxContentHeightPx = 260,
        )
        assertEquals(260, tooTall!!.contentHeightPx)

        val tinyWidth = PanelExpandPolicy.restoreGeometry(
            saved = PanelExpandPolicy.Geometry(widthPx = 1, x = 40, y = 100, contentHeightPx = 10),
            screenW = 1080,
            screenH = 1920,
            gapPx = 8,
            minWidthPx = 200,
            maxWidthPx = 340,
            minContentHeightPx = 64,
            maxContentHeightPx = 260,
        )
        assertEquals(200, tinyWidth!!.widthPx)
        assertEquals(64, tinyWidth.contentHeightPx)
    }

    /** **0 高/0 宽拒绝**回归用例：不还原异常几何，避免 0 高面板移出屏幕。 */
    @Test
    fun zeroOrNegativeGeometryIsRejected() {
        for (bad in listOf(
            PanelExpandPolicy.Geometry(widthPx = 0, x = 40, y = 100, contentHeightPx = 96),
            PanelExpandPolicy.Geometry(widthPx = 260, x = 40, y = 100, contentHeightPx = 0),
            PanelExpandPolicy.Geometry(widthPx = -1, x = 40, y = 100, contentHeightPx = 96),
            PanelExpandPolicy.Geometry(widthPx = 260, x = 40, y = 100, contentHeightPx = -1),
        )) {
            assertNull(
                PanelExpandPolicy.restoreGeometry(
                    saved = bad,
                    screenW = 1080,
                    screenH = 1920,
                    gapPx = 8,
                    minWidthPx = 200,
                    maxWidthPx = 340,
                    minContentHeightPx = 64,
                    maxContentHeightPx = 260,
                ),
            )
        }
    }

    @Test
    fun nonPositiveScreenIsRejected() {
        for (screen in listOf(0, -100)) {
            assertNull(
                PanelExpandPolicy.restoreGeometry(
                    saved = PanelExpandPolicy.Geometry(widthPx = 260, x = 40, y = 100, contentHeightPx = 96),
                    screenW = screen,
                    screenH = 1920,
                    gapPx = 8,
                    minWidthPx = 200,
                    maxWidthPx = 340,
                    minContentHeightPx = 64,
                    maxContentHeightPx = 260,
                ),
            )
            assertNull(
                PanelExpandPolicy.restoreGeometry(
                    saved = PanelExpandPolicy.Geometry(widthPx = 260, x = 40, y = 100, contentHeightPx = 96),
                    screenW = 1080,
                    screenH = screen,
                    gapPx = 8,
                    minWidthPx = 200,
                    maxWidthPx = 340,
                    minContentHeightPx = 64,
                    maxContentHeightPx = 260,
                ),
            )
        }
    }
}
