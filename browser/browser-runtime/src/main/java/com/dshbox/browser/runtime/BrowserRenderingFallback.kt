package com.dshbox.browser.runtime

import org.json.JSONObject

/**
 * Serves a rendering command for a window that owns no session.
 *
 * Such a window has nowhere to keep a session policy: a read reports the user's own settings and
 * a write is refused. The user's long-term settings are never written from a tool call, so an
 * AI command can never change them behind the user's back.
 */
internal object BrowserRenderingFallback {
    fun execute(
        args: JSONObject,
        authorized: () -> Boolean,
        baseline: () -> BrowserRenderingSettings,
    ): JSONObject {
        if (!authorized()) {
            return JSONObject().put("code", "SESSION_REVOKED").put("executed", false)
                .put("data", JSONObject())
        }
        val settings = baseline()
        val data = JSONObject()
            .put("settings", JSONObject()
                .put("userAgentMode", settings.userAgentMode.wireValue)
                .put("layoutWidthMode", settings.layoutWidthMode.wireValue)
                .put("overviewMode", settings.overviewMode)
                .put("textScalePercent", settings.textScalePercent)
                .put("revision", settings.revision))
            .put("changed", false).put("reloadRequired", false)
            .put("invalidatesVisualReferences", false).put("persisted", false)
        if (args.optString("operation") == "get") {
            return JSONObject().put("code", "OK").put("executed", false).put("data", data)
        }
        return JSONObject().put("code", "SETTINGS_PERSISTENCE_FAILED").put("executed", JSONObject.NULL)
            .put("data", data)
    }
}
