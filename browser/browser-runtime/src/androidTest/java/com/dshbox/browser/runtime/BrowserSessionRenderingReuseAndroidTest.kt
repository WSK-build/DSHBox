package com.dshbox.browser.runtime

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.dshbox.browser.api.BrowserCloseReason
import com.dshbox.browser.api.BrowserLifecycle
import com.dshbox.browser.api.BrowserOwner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A session that ended must never be handed to the next user or command: the registry is
 * cleared, the session's own shape is dropped, and the next session starts from the user's
 * own settings.
 */
@RunWith(AndroidJUnit4::class)
class BrowserSessionRenderingReuseAndroidTest {
    @Test fun aClosedSessionIsReplacedByAFreshOneWithoutTheOldShape() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        check(context.packageName.endsWith(".test"))
        instrumentation.runOnMainSync {
            val closed = requireNotNull(BrowserSessionFactory.createOrReuse(context))
            closed.open(BrowserOwner.AI)
            closed.enterAiDesktopRenderingPreset()
            assertTrue(closed.hasRenderingOverride())
            assertEquals(
                BrowserRenderingSettings.UserAgentMode.DESKTOP,
                closed.effectiveRenderingSettings().userAgentMode,
            )

            closed.close(BrowserCloseReason.USER_CLOSE)

            // The closed session is dropped from the registries and loses its own shape.
            assertNull(BrowserSessionGatewayRegistry.current())
            assertFalse(closed.hasRenderingOverride())

            val fresh = requireNotNull(BrowserSessionFactory.createOrReuse(context))
            try {
                assertNotSame(closed, fresh)
                assertSame(fresh, BrowserSessionGatewayRegistry.current())
                assertFalse(fresh.hasRenderingOverride())
                assertEquals(
                    BrowserRenderingSettings.UserAgentMode.DEFAULT,
                    fresh.effectiveRenderingSettings().userAgentMode,
                )
            } finally {
                BrowserSessionGatewayRegistry.current()?.close()
            }
        }
    }

    @Test fun anExpiredSessionIsReplacedInsteadOfBeingAdopted() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        check(context.packageName.endsWith(".test"))
        instrumentation.runOnMainSync {
            val expired = requireNotNull(BrowserSessionFactory.createOrReuse(context))
            expired.open(BrowserOwner.AI)
            expired.enterAiDesktopRenderingPreset()
            // The idle lease has run out: the session is closing and must not be adopted.
            expired.host.lifecycleController.beginClose(BrowserCloseReason.IDLE_TIMEOUT)

            val fresh = requireNotNull(BrowserSessionFactory.createOrReuse(context))
            try {
                assertNotSame(expired, fresh)
                assertSame(fresh, BrowserSessionGatewayRegistry.current())
                // The new session starts from the user's own settings, not from the expired one.
                assertFalse(fresh.hasRenderingOverride())
                fresh.open(BrowserOwner.AI)
                assertEquals(BrowserLifecycle.ACTIVE, fresh.lifecycleController.snapshot().lifecycle)
                assertEquals(
                    BrowserRenderingSettings.UserAgentMode.DEFAULT,
                    fresh.effectiveRenderingSettings().userAgentMode,
                )
            } finally {
                BrowserSessionGatewayRegistry.current()?.close()
            }
        }
    }

    @Test fun aRunningSessionIsReusedAndKeepsItsShape() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        check(context.packageName.endsWith(".test"))
        instrumentation.runOnMainSync {
            val gateway = requireNotNull(BrowserSessionFactory.createOrReuse(context))
            gateway.open(BrowserOwner.AI)
            gateway.enterAiDesktopRenderingPreset()
            try {
                val reused = requireNotNull(BrowserSessionFactory.createOrReuse(context))
                assertSame(gateway, reused)
                assertTrue(reused.hasRenderingOverride())
            } finally {
                BrowserSessionGatewayRegistry.current()?.close()
            }
        }
    }

    /**
     * The window's close path: the session ends with it, so the registries no longer point at it
     * and a later command gets a fresh session.
     */
    @Test fun endingTheSessionWithItsWindowClearsTheRegistries() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        check(context.packageName.endsWith(".test"))
        instrumentation.runOnMainSync {
            val gateway = requireNotNull(BrowserSessionFactory.createOrReuse(context))
            gateway.open(BrowserOwner.AI)
            gateway.enterAiDesktopRenderingPreset()
            assertTrue(gateway.hasRenderingOverride())

            BrowserSessionRelease.end(gateway, BrowserCloseReason.USER_CLOSE)

            assertNull(BrowserSessionGatewayRegistry.current())
            assertNull(BrowserSessionHostRegistry.current())
            assertEquals(BrowserLifecycle.CLOSED, gateway.lifecycleController.snapshot().lifecycle)
            assertFalse(gateway.hasRenderingOverride())

            val fresh = requireNotNull(BrowserSessionFactory.createOrReuse(context))
            try {
                assertNotSame(gateway, fresh)
                assertSame(fresh, BrowserSessionGatewayRegistry.current())
                assertFalse(fresh.hasRenderingOverride())
            } finally {
                BrowserSessionGatewayRegistry.current()?.close()
            }
        }
    }

    /**
     * A session that ended with a known cause keeps that cause: the window must not report an
     * unknown reason for a session that closed because of its idle lease.
     */
    @Test fun endingTheSessionKeepsTheReasonTheSnapshotCarries() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        check(context.packageName.endsWith(".test"))
        instrumentation.runOnMainSync {
            val gateway = requireNotNull(BrowserSessionFactory.createOrReuse(context))
            gateway.open(BrowserOwner.AI)
            // The idle lease ran out: the session is closing and knows why.
            val closing = gateway.lifecycleController.beginClose(BrowserCloseReason.IDLE_TIMEOUT)
            assertEquals(BrowserCloseReason.IDLE_TIMEOUT, closing.closeReason)

            BrowserSessionRelease.end(gateway, closing.closeReason)

            assertEquals(BrowserCloseReason.IDLE_TIMEOUT, gateway.lifecycleController.snapshot().closeReason)
            assertEquals(BrowserLifecycle.CLOSED, gateway.lifecycleController.snapshot().lifecycle)
        }
    }
}
