package com.dshbox.app.keepalive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 悬浮球贴边/收边几何单测：[BallSnapPolicy] 的落点契约（与页内悬浮球
 * `BallRetractionGeometryTest` 同一口径）。
 *
 *  - 判缘以球心为准、贴边判定取**严格小于**：恰在阈值上不吸附；
 *  - 收边后只露直径 1/4：球心悬在屏缘之外 0.5r，不 coerce 夹回；
 *  - 球心越界用负距离表达，天然命中；屏幕非正宽时不吸附。
 */
class BallSnapPolicyTest {

    private val screenW = 360f
    private val inset = 24f
    private val radius = 24f

    // ── 贴边判定 ─────────────────────────────────────────────────────────

    @Test
    fun nearLeftEdgeRetracts() {
        assertTrue(BallSnapPolicy.shouldRetract(x = 10f, edgeInset = inset, screenW = screenW))
    }

    @Test
    fun nearRightEdgeRetracts() {
        assertTrue(BallSnapPolicy.shouldRetract(x = 350f, edgeInset = inset, screenW = screenW))
    }

    @Test
    fun middleDoesNotRetract() {
        for (x in listOf(180f, 100f, 260f)) {
            assertFalse(BallSnapPolicy.shouldRetract(x = x, edgeInset = inset, screenW = screenW))
        }
    }

    /** **严格小于**口径回归锁：恰在阈值上不吸附。 */
    @Test
    fun exactlyAtThresholdDoesNotSnap() {
        assertFalse(BallSnapPolicy.shouldRetract(x = inset, edgeInset = inset, screenW = screenW))
        assertFalse(
            BallSnapPolicy.shouldRetract(x = screenW - inset, edgeInset = inset, screenW = screenW),
        )
    }

    // ── 落点 ─────────────────────────────────────────────────────────────

    @Test
    fun leftReleaseLandsHalfRadiusOutsideScreen() {
        val result = BallSnapPolicy.settlePosition(10f, inset, screenW, radius)
        assertTrue(result.retracted)
        // 收边球心 = -r·(1-2f) = -0.5r
        assertEquals(-radius / 2f, result.centerX, 0.0001f)
    }

    @Test
    fun rightReleaseLandsHalfRadiusOutsideScreen() {
        val result = BallSnapPolicy.settlePosition(350f, inset, screenW, radius)
        assertTrue(result.retracted)
        assertEquals(screenW + radius / 2f, result.centerX, 0.0001f)
    }

    @Test
    fun farReleaseStaysPut() {
        for (x in listOf(180f, 100f, 260f)) {
            val result = BallSnapPolicy.settlePosition(x, inset, screenW, radius)
            assertEquals(x, result.centerX, 0.0001f)
            assertFalse(result.retracted)
        }
    }

    @Test
    fun centerOutsideScreenStillRetracts() {
        assertTrue(BallSnapPolicy.settlePosition(-5f, inset, screenW, radius).retracted)
        assertTrue(BallSnapPolicy.settlePosition(370f, inset, screenW, radius).retracted)
    }

    // ── 可见量核算 ───────────────────────────────────────────────────────

    /** 收边后屏内可见宽度恰为直径 1/4（左缘）。 */
    @Test
    fun retractedLeavesQuarterOfBallVisibleOnLeft() {
        val center = BallSnapPolicy.retractedCenterX(leftEdge = true, screenW = screenW, radius = radius)
        assertEquals(radius * 0.5f, center + radius, 0.0001f)
        assertEquals(radius * 2f * BallSnapPolicy.VISIBLE_FRACTION, center + radius, 0.0001f)
    }

    /** 右缘镜像：屏内可见宽度同样为直径 1/4。 */
    @Test
    fun retractedLeavesQuarterOfBallVisibleOnRight() {
        val center = BallSnapPolicy.retractedCenterX(leftEdge = false, screenW = screenW, radius = radius)
        assertEquals(radius * 0.5f, screenW - (center - radius), 0.0001f)
    }

    @Test
    fun retractedAlphaAndScaleMatchPageBall() {
        assertEquals(0.45f, BallSnapPolicy.RETRACTED_ALPHA, 0.0001f)
        assertEquals(0.96f, BallSnapPolicy.RETRACTED_SCALE, 0.0001f)
        assertEquals(0.25f, BallSnapPolicy.VISIBLE_FRACTION, 0.0001f)
    }

    @Test
    fun nearestEdgeUsesCenterWithLeftTieBreak() {
        assertTrue(BallSnapPolicy.nearestLeft(0f, screenW))
        assertTrue(BallSnapPolicy.nearestLeft(screenW / 2f, screenW))
        assertFalse(BallSnapPolicy.nearestLeft(screenW / 2f + 1f, screenW))
    }

    // ── 退化输入 ─────────────────────────────────────────────────────────

    @Test
    fun nonPositiveScreenOrRadiusNeverSnaps() {
        for (screen in listOf(0f, -100f)) {
            val result = BallSnapPolicy.settlePosition(5f, inset, screen, radius)
            assertEquals(5f, result.centerX, 0.0001f)
            assertFalse(result.retracted)
            assertFalse(BallSnapPolicy.shouldRetract(5f, inset, screen))
        }
        val zeroRadius = BallSnapPolicy.settlePosition(5f, inset, screenW, 0f)
        assertEquals(5f, zeroRadius.centerX, 0.0001f)
        assertFalse(zeroRadius.retracted)
    }
}
