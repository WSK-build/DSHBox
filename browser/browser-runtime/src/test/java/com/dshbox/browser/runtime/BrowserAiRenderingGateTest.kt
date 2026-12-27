package com.dshbox.browser.runtime

import com.dshbox.browser.api.BrowserCloseReason
import com.dshbox.browser.api.BrowserLifecycle
import com.dshbox.browser.api.BrowserOwner
import com.dshbox.browser.api.BrowserSnapshot
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The AI preset may only shape a session for a request that drives the browser and that
 * the session would accept. A rejected request must leave the session's shape alone.
 */
class BrowserAiRenderingGateTest {
    @Test fun bookkeepingRequestsNeverShapeTheSession() {
        assertFalse(operation(BrowserCommandMethod.STATUS))
        assertFalse(operation(BrowserCommandMethod.CONTROL))
        assertFalse(operation(BrowserCommandMethod.TASK))
        assertFalse(operation(BrowserCommandMethod.CLOSE))
        assertFalse(operation(BrowserCommandMethod.PAGE, JSONObject().put("action", "list")))
        assertFalse(operation(BrowserCommandMethod.FILE, JSONObject().put("action", "list")))
        assertFalse(operation(BrowserCommandMethod.FILE, JSONObject().put("action", "status")))
        assertFalse(operation(BrowserCommandMethod.DEBUG, JSONObject().put("action", "status")))
    }

    @Test fun realBrowserOperationsMayShapeTheSession() {
        assertTrue(operation(BrowserCommandMethod.OPEN))
        assertTrue(operation(BrowserCommandMethod.OBSERVE))
        assertTrue(operation(BrowserCommandMethod.WAIT))
        assertTrue(operation(BrowserCommandMethod.NAVIGATE))
        assertTrue(operation(BrowserCommandMethod.NETWORK))
        assertTrue(operation(BrowserCommandMethod.PAGE, JSONObject().put("action", "new")))
        assertTrue(operation(BrowserCommandMethod.FILE, JSONObject().put("action", "start")))
        assertTrue(operation(BrowserCommandMethod.DEBUG, JSONObject().put("action", "rendering")))
        assertTrue(operation(BrowserCommandMethod.DEBUG, JSONObject().put("action", "console")))
    }

    @Test fun anExpiredDeadlineNeverShapesTheSession() {
        assertFalse(shouldApply(deadlineAtElapsedMillis = 1_000L, nowElapsedMillis = 1_000L))
        assertFalse(shouldApply(deadlineAtElapsedMillis = 999L, nowElapsedMillis = 1_000L))
        assertTrue(shouldApply(deadlineAtElapsedMillis = 1_001L, nowElapsedMillis = 1_000L))
    }

    @Test fun disabledAutomationNeverShapesTheSession() {
        assertFalse(shouldApply(automationEnabled = false))
    }

    @Test fun aHumanOwnedOrEndedSessionIsNeverShaped() {
        assertFalse(shouldApply(snapshot = snapshot(owner = BrowserOwner.HUMAN)))
        assertFalse(shouldApply(snapshot = snapshot(lifecycle = BrowserLifecycle.CLOSING)))
        assertFalse(shouldApply(snapshot = snapshot(lifecycle = BrowserLifecycle.CLOSED)))
    }

    @Test fun aBusySessionIsNeverShaped() {
        assertFalse(shouldApply(snapshot = snapshot(inFlightOperationId = "ai-request-1")))
    }

    @Test fun staleGenerationsNeverShapeTheSession() {
        assertFalse(shouldApply(requestSessionGeneration = 4L, requestControlGeneration = 9L))
        assertFalse(shouldApply(requestSessionGeneration = 6L))
        assertFalse(shouldApply(requestControlGeneration = 3L))
    }

    @Test fun aForeignOwnerNeverShapesTheSession() {
        assertFalse(shouldApply(requestOwner = "human"))
    }

    @Test fun anOpenMustAddressTheSessionItDrives() {
        // Without both generations the request is answered with STALE_SESSION, so it must not
        // change the session's shape.
        assertFalse(shouldApply(method = BrowserCommandMethod.OPEN))
        assertFalse(shouldApply(method = BrowserCommandMethod.OPEN, requestSessionGeneration = 7L))
        assertFalse(shouldApply(method = BrowserCommandMethod.OPEN, requestControlGeneration = 2L))
        // The matching generations of the running session are accepted.
        assertTrue(shouldApply(method = BrowserCommandMethod.OPEN, requestSessionGeneration = 7L,
            requestControlGeneration = 2L))
        assertTrue(shouldApply(method = BrowserCommandMethod.OPEN, requestSessionGeneration = 7L,
            requestControlGeneration = 2L, requestOwner = "ai"))
        assertFalse(shouldApply(method = BrowserCommandMethod.OPEN, requestSessionGeneration = 6L,
            requestControlGeneration = 2L))
        assertFalse(shouldApply(method = BrowserCommandMethod.OPEN, requestSessionGeneration = 7L,
            requestControlGeneration = 3L))
        assertFalse(shouldApply(method = BrowserCommandMethod.OPEN, requestSessionGeneration = 7L,
            requestControlGeneration = 2L, requestOwner = "human"))
    }

    @Test fun matchingGenerationsAndOwnerShapeTheSession() {
        assertTrue(shouldApply(requestSessionGeneration = 7L, requestControlGeneration = 2L))
        assertTrue(shouldApply(requestOwner = "ai"))
    }

    private fun operation(method: BrowserCommandMethod, args: JSONObject = JSONObject()): Boolean =
        BrowserAiRenderingGate.isBrowserOperationRequest(method, args)

    private fun shouldApply(
        method: BrowserCommandMethod = BrowserCommandMethod.OBSERVE,
        args: JSONObject = JSONObject(),
        requestSessionGeneration: Long? = null,
        requestControlGeneration: Long? = null,
        requestOwner: String? = null,
        deadlineAtElapsedMillis: Long = 10_000L,
        nowElapsedMillis: Long = 1_000L,
        automationEnabled: Boolean = true,
        snapshot: BrowserSnapshot = snapshot(),
    ): Boolean = BrowserAiRenderingGate.shouldApplyAiPreset(
        method = method,
        args = args,
        requestSessionGeneration = requestSessionGeneration,
        requestControlGeneration = requestControlGeneration,
        requestOwner = requestOwner,
        deadlineAtElapsedMillis = deadlineAtElapsedMillis,
        nowElapsedMillis = nowElapsedMillis,
        automationEnabled = automationEnabled,
        snapshot = snapshot,
    )

    private fun snapshot(
        lifecycle: BrowserLifecycle = BrowserLifecycle.ACTIVE,
        owner: BrowserOwner = BrowserOwner.AI,
        inFlightOperationId: String? = null,
    ) = BrowserSnapshot(
        sessionGeneration = 7L,
        controlGeneration = 2L,
        operationGeneration = 0L,
        lifecycle = lifecycle,
        owner = owner,
        visible = false,
        inFlightOperationId = inFlightOperationId,
        hiddenAtMillis = null,
        lastEffectiveOperationCompletedAtMillis = null,
        idleTimeoutMillis = 300_000L,
        operationDeadlineAtMillis = null,
        closeReason = BrowserCloseReason.UNKNOWN,
    )
}
