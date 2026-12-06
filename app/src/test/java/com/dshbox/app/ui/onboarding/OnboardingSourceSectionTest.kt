package com.dshbox.app.ui.onboarding

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 三层安装页共用的「选择下载源」区（[OnboardingSourceSection]）的纯逻辑测试。
 *
 * 覆盖两件事：
 * 1. 源列表排序口径——「可用于安装 → 可达 → 延迟升序 → 其余」，最优源即首个可用源；
 * 2. DSH 页探测门（[dshProbeShouldRun]）——探测**不随安装开始而取消**，
 *    只随 nodeReady / 页面进入 / retryTick 启停。
 */
class OnboardingSourceSectionTest {

    private fun item(
        url: String,
        reachable: Boolean,
        available: Boolean,
        latencyMs: Long,
        status: OnboardingSourceStatus = if (available) {
            OnboardingSourceStatus.LATENCY
        } else if (!reachable) {
            OnboardingSourceStatus.UNREACHABLE
        } else {
            OnboardingSourceStatus.NO_TARGET
        },
    ) = OnboardingSourceItem(
        url = url,
        name = url,
        reachable = reachable,
        available = available,
        latencyMs = latencyMs,
        status = status,
    )

    @Test
    fun usableSourcesComeFirstThenLatency() {
        val ordered = orderSourceItems(
            listOf(
                item("slow-usable", reachable = true, available = true, latencyMs = 900),
                item("unreachable", reachable = false, available = false, latencyMs = 10),
                item("no-target", reachable = true, available = false, latencyMs = 20),
                item("fast-usable", reachable = true, available = true, latencyMs = 100),
            ),
        )
        assertEquals(
            listOf("fast-usable", "slow-usable", "no-target", "unreachable"),
            ordered.map { it.url },
        )
    }

    @Test
    fun bestSourceIsFirstUsableOne() {
        val ordered = orderSourceItems(
            listOf(
                item("no-target", reachable = true, available = false, latencyMs = 5),
                item("usable", reachable = true, available = true, latencyMs = 800),
            ),
        )
        assertEquals("usable", ordered.firstOrNull { it.available }?.url)
    }

    // ------------------------------------------------------------ DSH 探测门

    @Test
    fun probeRunsWhenNodeReadyAndNothingSettled() {
        assertTrue(
            dshProbeShouldRun(
                nodeReady = true,
                dshReady = false,
                installRunning = false,
                hasSettledResult = false,
                dshStatus = OnboardingLayerStatus.PENDING,
                retryTick = 0,
            ),
        )
    }

    /**
     * 进页时若已有安装在途，不新起一轮探测（避免清空在途安装的源上下文）。
     *
     * 注意：探测协程的 key 不含 installState.running；本函数只表达“进页准入”，
     * 不用于证明已在运行的探测会继续——那个行为由 LaunchedEffect 的 key 保证。
     */
    @Test
    fun probeEntrySkippedWhenInstallAlreadyRunning() {
        assertFalse(
            dshProbeShouldRun(
                nodeReady = true,
                dshReady = false,
                installRunning = true,
                hasSettledResult = false,
                dshStatus = OnboardingLayerStatus.INSTALLING,
                retryTick = 0,
            ),
        )
    }

    @Test
    fun probeRunsAfterFailureRetry() {
        assertTrue(
            dshProbeShouldRun(
                nodeReady = true,
                dshReady = false,
                installRunning = false,
                hasSettledResult = false,
                dshStatus = OnboardingLayerStatus.FAILED,
                retryTick = 1,
            ),
        )
    }

    @Test
    fun probeSkippedWhenNodeNotReadyOrDshReady() {
        assertFalse(
            dshProbeShouldRun(
                nodeReady = false,
                dshReady = false,
                installRunning = false,
                hasSettledResult = false,
                dshStatus = OnboardingLayerStatus.PENDING,
                retryTick = 0,
            ),
        )
        assertFalse(
            dshProbeShouldRun(
                nodeReady = true,
                dshReady = true,
                installRunning = false,
                hasSettledResult = false,
                dshStatus = OnboardingLayerStatus.DONE,
                retryTick = 0,
            ),
        )
    }

    @Test
    fun probeSkippedAfterSettledResultUntilRetry() {
        // 已有成功/失败结果且用户未点重试 → 不重复探测（否则会无提示地重复安装）。
        assertFalse(
            dshProbeShouldRun(
                nodeReady = true,
                dshReady = false,
                installRunning = false,
                hasSettledResult = true,
                dshStatus = OnboardingLayerStatus.FAILED,
                retryTick = 0,
            ),
        )
        // 用户点重试（retryTick 自增）→ 允许重新探测。
        assertTrue(
            dshProbeShouldRun(
                nodeReady = true,
                dshReady = false,
                installRunning = false,
                hasSettledResult = true,
                dshStatus = OnboardingLayerStatus.FAILED,
                retryTick = 1,
            ),
        )
    }
}
