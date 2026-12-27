package com.dshbox.browser.runtime

import com.dshbox.browser.api.BrowserCloseReason
import com.dshbox.browser.api.BrowserLifecycle
import com.dshbox.browser.api.BrowserLifecycleController
import com.dshbox.browser.api.BrowserOwner
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A session that already knows why it closes must not lose that reason while the window ends it.
 *
 * The reason reaches the user through the published status, so an idle timeout that turns into
 * UNKNOWN would report a wrong cause.
 */
class BrowserSessionReleaseReasonTest {
    @Test fun anIdleTimeoutKeepsItsReasonWhenTheWindowEndsTheSession() {
        var now = 0L
        val controller = BrowserLifecycleController(clock = { now })
        controller.open(BrowserOwner.AI)
        controller.setVisible(false)
        // The hidden lease runs out.
        now += 300_000L
        val closing = controller.expireIfNeeded()

        assertEquals(BrowserLifecycle.CLOSING, closing.lifecycle)
        assertEquals(BrowserCloseReason.IDLE_TIMEOUT, closing.closeReason)

        // The window ends the session with the reason the snapshot already carries.
        controller.close(closing.closeReason)

        assertEquals(BrowserCloseReason.IDLE_TIMEOUT, controller.snapshot().closeReason)
    }

    @Test fun anExplicitUserCloseKeepsItsReason() {
        val controller = BrowserLifecycleController(clock = { 0L })
        controller.open(BrowserOwner.HUMAN)

        controller.close(BrowserCloseReason.USER_CLOSE)

        assertEquals(BrowserCloseReason.USER_CLOSE, controller.snapshot().closeReason)
    }

    @Test fun aSessionClosedByTheAiKeepsItsReason() {
        val controller = BrowserLifecycleController(clock = { 0L })
        controller.open(BrowserOwner.AI)

        controller.close(BrowserCloseReason.AI_CLOSE)

        assertEquals(BrowserCloseReason.AI_CLOSE, controller.snapshot().closeReason)
    }

    @Test fun aRendererGoneKeepsItsReason() {
        val controller = BrowserLifecycleController(clock = { 0L })
        controller.open(BrowserOwner.AI)

        controller.close(BrowserCloseReason.RENDERER_GONE)

        assertEquals(BrowserCloseReason.RENDERER_GONE, controller.snapshot().closeReason)
    }
}
