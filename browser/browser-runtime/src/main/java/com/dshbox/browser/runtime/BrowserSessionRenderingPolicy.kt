package com.dshbox.browser.runtime

/**
 * Session-scoped rendering policy for one Browser session.
 *
 * The user keeps a persistent baseline in the shared preferences; this policy layers a
 * session-only override on top of it. The override holds the full effective snapshot, so an AI
 * change never writes the user's long-term settings and a later user change never silently
 * discards what the AI configured for the running session. The policy ends with the session:
 * a closed session drops its override and the next session starts from the user baseline again.
 *
 * The class is deliberately free of Android dependencies so it can be exercised by JVM tests.
 */
internal class BrowserSessionRenderingPolicy(
    private val baselineProvider: () -> BrowserRenderingSettings,
) {
    private var override: BrowserRenderingSettings? = null
    private var aiPresetEvaluated = false

    /** The user baseline as stored, independent of any session override. */
    fun baseline(): BrowserRenderingSettings = baselineProvider()

    /** True while a session override exists; the baseline is used otherwise. */
    fun hasOverride(): Boolean = override != null

    /** True once the AI preset switch has been read for this session. */
    fun isAiPresetEvaluated(): Boolean = aiPresetEvaluated

    /** The settings that currently apply to the pages of this session. */
    fun effective(): BrowserRenderingSettings = override ?: baseline()

    /**
     * Applies the AI desktop preset (desktop user agent, wide layout, whole-page fit) on top of
     * the current baseline. An existing override is never replaced: a session that the AI already
     * customized keeps its own shape. The text scale and the managed revision stay untouched.
     */
    fun enterAiDesktopPreset(): BrowserRenderingSettings {
        override?.let { return it }
        val preset = baseline().copy(
            userAgentMode = BrowserRenderingSettings.UserAgentMode.DESKTOP,
            layoutWidthMode = BrowserRenderingSettings.LayoutWidthMode.WIDE,
            overviewMode = true,
        )
        override = preset
        return preset
    }

    /**
     * Decides once for this session whether the AI desktop preset applies.
     *
     * The user's switch shapes the sessions that follow it, never the session that is already
     * running: the decision is taken the first time the session is driven by the AI and it stays
     * taken for the rest of the session. Returns the settings that must be applied, or null when
     * the session keeps the shape it already has.
     */
    fun evaluateAiDesktopPreset(aiDesktopDefaultEnabled: Boolean): BrowserRenderingSettings? {
        if (aiPresetEvaluated) return null
        aiPresetEvaluated = true
        if (!aiDesktopDefaultEnabled) return null
        val before = effective()
        val after = enterAiDesktopPreset()
        return if (after == before) null else after
    }

    /**
     * Stores the AI's effective snapshot as the session override. The user's long-term settings
     * are not touched, so the change ends with the session.
     */
    fun writeAi(settings: BrowserRenderingSettings): Boolean {
        override = settings
        return true
    }

    /** Drops the session override; the session falls back to the user baseline. */
    fun discard() {
        override = null
        aiPresetEvaluated = false
    }
}
