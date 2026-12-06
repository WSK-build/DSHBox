package com.dshbox.app.ui.onboarding

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** DSH 引导的 RC 版本过滤：只收 rc、排除 alpha、无稳定版兜底、rc 数字按语义排序。 */
class OnboardingDshVersionTest {

    @Test
    fun picksHighestRcAndSkipsAlpha() {
        assertEquals(
            "0.3.0-rc.2",
            latestRcVersion(
                listOf(
                    "0.3.0-alpha.2",
                    "0.3.0-rc.1",
                    "0.3.0-rc.2",
                    "0.2.9",
                ),
            ),
        )
    }

    @Test
    fun returnsNullWhenOnlyAlphaAndStableExist() {
        assertNull(latestRcVersion(listOf("0.3.0-alpha.2", "0.2.9")))
        assertNull(latestRcVersion(listOf("0.2.9")))
        assertNull(latestRcVersion(emptyList()))
    }

    @Test
    fun rejectsAlphaSubstringEvenIfRcIsPresent() {
        assertNull(latestRcVersion(listOf("1.0.0-rcalpha")))
        assertNull(latestRcVersion(listOf("1.0.0-rc.1-alpha.2")))
        assertNull(latestRcVersion(listOf("1.0.0-rc.1-next")))
    }

    @Test
    fun comparesRcNumbersSemantically() {
        assertEquals(
            "0.3.0-rc.10",
            latestRcVersion(listOf("0.3.0-rc.9", "0.3.0-rc.10")),
        )
    }
}
