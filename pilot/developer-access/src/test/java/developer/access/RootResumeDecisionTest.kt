package developer.access

import developer.access.core.RootResumeDecision
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Root 重启恢复的判定规则。
 *
 * 恢复流程本身需要执行 su 预检并启动执行器，无法在纯 JUnit 中验证；判定固定为
 * “标记在位 **且** su 可用”——有标记而无 su 时不应盲试（避免无效授权窗），
 * 有 su 而无标记时不应启动（用户已关闭开关）。
 */
class RootResumeDecisionTest {

    @Test
    fun `标记在位且 su 可用才恢复`() {
        assertTrue(RootResumeDecision.shouldResumeMarker(markerPresent = true, suAvailable = true))
    }

    @Test
    fun `用户已关（标记不在）不恢复`() {
        assertFalse(
            RootResumeDecision.shouldResumeMarker(markerPresent = false, suAvailable = true),
        )
    }

    @Test
    fun `su 消失时不恢复（标记保留给下次进程）`() {
        assertFalse(
            RootResumeDecision.shouldResumeMarker(markerPresent = true, suAvailable = false),
        )
    }

    @Test
    fun `两者皆无自然不恢复`() {
        assertFalse(
            RootResumeDecision.shouldResumeMarker(markerPresent = false, suAvailable = false),
        )
    }
}
