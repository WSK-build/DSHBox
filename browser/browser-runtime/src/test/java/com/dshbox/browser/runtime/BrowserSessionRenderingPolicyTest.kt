package com.dshbox.browser.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The session policy layers a session-only override on top of the user's long-term settings.
 * The user's baseline is never modified by the policy, and an override the AI already set is
 * never reset by a later preset attempt.
 */
class BrowserSessionRenderingPolicyTest {
    @Test fun withoutAnOverrideTheUserBaselineIsEffective() {
        val baseline = BrowserRenderingSettings(
            BrowserRenderingSettings.UserAgentMode.MOBILE,
            BrowserRenderingSettings.LayoutWidthMode.DEVICE,
            false, 120, 7,
        )
        val policy = BrowserSessionRenderingPolicy { baseline }

        assertFalse(policy.hasOverride())
        assertEquals(baseline, policy.effective())
        assertEquals(baseline, policy.baseline())
    }

    @Test fun theAiPresetSwitchesToDesktopWideOverviewAndKeepsScaleAndRevision() {
        val baseline = BrowserRenderingSettings(
            BrowserRenderingSettings.UserAgentMode.MOBILE,
            BrowserRenderingSettings.LayoutWidthMode.DEVICE,
            false, 120, 7,
        )
        val policy = BrowserSessionRenderingPolicy { baseline }

        val preset = policy.enterAiDesktopPreset()

        assertEquals(BrowserRenderingSettings.UserAgentMode.DESKTOP, preset.userAgentMode)
        assertEquals(BrowserRenderingSettings.LayoutWidthMode.WIDE, preset.layoutWidthMode)
        assertTrue(preset.overviewMode)
        assertEquals(120, preset.textScalePercent)
        assertEquals(7L, preset.revision)
        assertEquals(preset, policy.effective())
        assertTrue(policy.hasOverride())
        assertEquals(baseline, policy.baseline())
    }

    @Test fun anExistingOverrideIsNeverResetByThePreset() {
        val policy = BrowserSessionRenderingPolicy { BrowserRenderingSettings() }
        val custom = BrowserRenderingSettings(
            BrowserRenderingSettings.UserAgentMode.MOBILE,
            BrowserRenderingSettings.LayoutWidthMode.DEVICE,
            false, 130, 3,
        )
        policy.writeAi(custom)

        val preset = policy.enterAiDesktopPreset()

        assertEquals(custom, preset)
        assertEquals(custom, policy.effective())
    }

    @Test fun writingTheAiPolicyChangesTheOverrideOnly() {
        var baseline = BrowserRenderingSettings(textScalePercent = 100, revision = 1)
        val policy = BrowserSessionRenderingPolicy { baseline }
        val written = BrowserRenderingSettings(
            BrowserRenderingSettings.UserAgentMode.DESKTOP,
            BrowserRenderingSettings.LayoutWidthMode.WIDE,
            true, 150, 2,
        )

        assertTrue(policy.writeAi(written))

        assertEquals(written, policy.effective())
        assertEquals(baseline, policy.baseline())
        assertEquals(100, baseline.textScalePercent)
        assertEquals(1L, baseline.revision)
    }

    @Test fun discardingTheOverrideFallsBackToTheUserBaseline() {
        var baseline = BrowserRenderingSettings(textScalePercent = 110, revision = 2)
        val policy = BrowserSessionRenderingPolicy { baseline }
        policy.enterAiDesktopPreset()
        assertTrue(policy.hasOverride())

        policy.discard()

        assertFalse(policy.hasOverride())
        assertEquals(baseline, policy.effective())
    }

    @Test fun theBaselineIsReadFreshSoLaterUserChangesReachANewSession() {
        var baseline = BrowserRenderingSettings()
        val policy = BrowserSessionRenderingPolicy { baseline }
        assertEquals(BrowserRenderingSettings(), policy.effective())

        baseline = baseline.copy(textScalePercent = 175)

        assertEquals(175, policy.effective().textScalePercent)
    }

    @Test fun theAiPresetSwitchIsEvaluatedOnlyOnceForTheSession() {
        val policy = BrowserSessionRenderingPolicy { BrowserRenderingSettings() }
        assertFalse(policy.isAiPresetEvaluated())

        val applied = policy.evaluateAiDesktopPreset(aiDesktopDefaultEnabled = true)

        assertTrue(policy.isAiPresetEvaluated())
        assertEquals(BrowserRenderingSettings.UserAgentMode.DESKTOP, applied?.userAgentMode)
        assertEquals(BrowserRenderingSettings.LayoutWidthMode.WIDE, applied?.layoutWidthMode)
        assertEquals(true, applied?.overviewMode)
        assertEquals(applied, policy.effective())
    }

    @Test fun aSessionThatStartedWithTheSwitchOffKeepsItsShapeWhenTheSwitchComesOn() {
        val policy = BrowserSessionRenderingPolicy { BrowserRenderingSettings() }

        // The session starts while the switch is off.
        assertEquals(null, policy.evaluateAiDesktopPreset(aiDesktopDefaultEnabled = false))
        assertTrue(policy.isAiPresetEvaluated())
        assertFalse(policy.hasOverride())

        // The user turns the switch on later: the running session keeps the user's own settings.
        assertEquals(null, policy.evaluateAiDesktopPreset(aiDesktopDefaultEnabled = true))
        assertFalse(policy.hasOverride())
        assertEquals(BrowserRenderingSettings(), policy.effective())
    }

    @Test fun aSecondEvaluationNeverChangesTheSession() {
        val policy = BrowserSessionRenderingPolicy { BrowserRenderingSettings() }
        val applied = policy.evaluateAiDesktopPreset(aiDesktopDefaultEnabled = true)

        assertEquals(null, policy.evaluateAiDesktopPreset(aiDesktopDefaultEnabled = true))
        assertEquals(applied, policy.effective())
    }

    @Test fun anExistingOverrideSurvivesTheEvaluation() {
        val policy = BrowserSessionRenderingPolicy { BrowserRenderingSettings() }
        val custom = BrowserRenderingSettings(
            BrowserRenderingSettings.UserAgentMode.MOBILE,
            BrowserRenderingSettings.LayoutWidthMode.DEVICE,
            false, 130, 3,
        )
        policy.writeAi(custom)

        assertEquals(null, policy.evaluateAiDesktopPreset(aiDesktopDefaultEnabled = true))
        assertEquals(custom, policy.effective())
    }

    @Test fun aNewSessionEvaluatesTheSwitchAgain() {
        val policy = BrowserSessionRenderingPolicy { BrowserRenderingSettings() }
        assertEquals(null, policy.evaluateAiDesktopPreset(aiDesktopDefaultEnabled = false))
        assertTrue(policy.isAiPresetEvaluated())

        policy.discard()

        assertFalse(policy.isAiPresetEvaluated())
        assertEquals(
            BrowserRenderingSettings.UserAgentMode.DESKTOP,
            policy.evaluateAiDesktopPreset(aiDesktopDefaultEnabled = true)?.userAgentMode,
        )
    }
}
