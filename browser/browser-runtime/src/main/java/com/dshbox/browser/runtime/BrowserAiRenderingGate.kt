package com.dshbox.browser.runtime

import com.dshbox.browser.api.BrowserLifecycle
import com.dshbox.browser.api.BrowserOwner
import com.dshbox.browser.api.BrowserSnapshot
import org.json.JSONObject

/**
 * Decides when the AI desktop preset may shape a running session.
 *
 * A rejected request must not change the session: the preset is only applied for a request that
 * would drive the browser and that the session would accept. Status, control and
 * task bookkeeping never change the appearance of the session, and neither does a request whose
 * deadline has passed, whose generations no longer match, or that arrives while another
 * operation owns the session.
 *
 * The decision is pure so the whole matrix can be exercised by JVM tests.
 */
internal object BrowserAiRenderingGate {
    /**
     * True for requests that drive the browser, excluding status and bookkeeping.
     */
    fun isBrowserOperationRequest(method: BrowserCommandMethod, args: JSONObject): Boolean =
        when (method) {
            BrowserCommandMethod.STATUS, BrowserCommandMethod.CONTROL,
            BrowserCommandMethod.TASK, BrowserCommandMethod.CLOSE,
            -> false
            BrowserCommandMethod.OPEN -> true
            BrowserCommandMethod.DEBUG -> args.optString("action") != "status"
            BrowserCommandMethod.NETWORK -> true
            BrowserCommandMethod.PAGE -> args.optString("action") != "list"
            BrowserCommandMethod.FILE -> args.optString("action") !in setOf("list", "status")
            else -> true
        }

    /**
     * True when the request may apply the AI preset to the session it addresses.
     *
     * All conditions must hold: the request drives the browser, its deadline has
     * not passed, automation is enabled, the session is active and owned by the AI, no other
     * operation is in flight, and the generations and owner the request carries match the
     * session.
     */
    fun shouldApplyAiPreset(
        method: BrowserCommandMethod,
        args: JSONObject,
        requestSessionGeneration: Long?,
        requestControlGeneration: Long?,
        requestOwner: String?,
        deadlineAtElapsedMillis: Long,
        nowElapsedMillis: Long,
        automationEnabled: Boolean,
        snapshot: BrowserSnapshot,
    ): Boolean {
        if (!isBrowserOperationRequest(method, args)) return false
        if (nowElapsedMillis >= deadlineAtElapsedMillis) return false
        if (!automationEnabled) return false
        if (snapshot.lifecycle != BrowserLifecycle.ACTIVE) return false
        if (snapshot.owner != BrowserOwner.AI) return false
        if (snapshot.inFlightOperationId != null) return false
        // An open on a running session must address the session it drives: without both
        // generations the request is answered with STALE_SESSION and never reaches the browser.
        // A cold open starts the session and therefore never carries a generation; it does not
        // reach this gate at all, because no session exists yet.
        if (method == BrowserCommandMethod.OPEN &&
            (requestSessionGeneration == null || requestControlGeneration == null)
        ) return false
        if (requestSessionGeneration != null && requestSessionGeneration != snapshot.sessionGeneration) {
            return false
        }
        if (requestControlGeneration != null && requestControlGeneration != snapshot.controlGeneration) {
            return false
        }
        if (requestOwner != null && requestOwner != "ai") return false
        return true
    }
}
