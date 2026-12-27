package com.dshbox.browser.runtime

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A window without a session has no session policy to write. A read reports the user's own
 * settings, a write is refused, and neither path changes the user's long-term settings.
 */
class BrowserRenderingFallbackTest {
    @Test fun aReadReportsTheUsersOwnSettings() {
        val baseline = BrowserRenderingSettings(
            BrowserRenderingSettings.UserAgentMode.MOBILE,
            BrowserRenderingSettings.LayoutWidthMode.DEVICE,
            false, 120, 4,
        )
        val result = BrowserRenderingFallback.execute(
            args = JSONObject().put("action", "rendering").put("operation", "get"),
            authorized = { true },
            baseline = { baseline },
        )

        assertEquals("OK", result.getString("code"))
        assertFalse(result.getBoolean("executed"))
        val data = result.getJSONObject("data")
        assertEquals("mobile", data.getJSONObject("settings").getString("userAgentMode"))
        assertEquals("device", data.getJSONObject("settings").getString("layoutWidthMode"))
        assertEquals(120, data.getJSONObject("settings").getInt("textScalePercent"))
        assertEquals(4L, data.getJSONObject("settings").getLong("revision"))
        assertFalse(data.getBoolean("changed"))
        assertFalse(data.getBoolean("persisted"))
    }

    @Test fun aWriteIsRefusedAndTheUsersSettingsStayUntouched() {
        var baseline = BrowserRenderingSettings(textScalePercent = 100, revision = 2)
        val result = BrowserRenderingFallback.execute(
            args = JSONObject().put("action", "rendering").put("operation", "set")
                .put("key", "textScalePercent").put("value", 150).put("expectedRevision", 2),
            authorized = { true },
            baseline = { baseline },
        )

        assertEquals("SETTINGS_PERSISTENCE_FAILED", result.getString("code"))
        assertTrue(result.isNull("executed"))
        assertFalse(result.getJSONObject("data").getBoolean("persisted"))
        // The baseline is untouched: no write path exists without a session.
        assertEquals(BrowserRenderingSettings(textScalePercent = 100, revision = 2), baseline)
    }

    @Test fun aLostAuthorizationIsRefusedWithoutReadingTheSettings() {
        var reads = 0
        val result = BrowserRenderingFallback.execute(
            args = JSONObject().put("action", "rendering").put("operation", "get"),
            authorized = { false },
            baseline = { reads++; BrowserRenderingSettings() },
        )

        assertEquals("SESSION_REVOKED", result.getString("code"))
        assertFalse(result.getBoolean("executed"))
        assertEquals(0, reads)
    }
}
