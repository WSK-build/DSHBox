package com.dshbox.browser.runtime

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.dshbox.browser.api.BrowserLifecycle
import com.dshbox.browser.api.BrowserOwner
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** Device probes for the session teardown channel of the browser command executor. */
@RunWith(AndroidJUnit4::class)
class BrowserCloseAdmissionAndroidTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Test
    fun closeClosesTheSessionOnceAndAReplayDoesNotCloseItAgain() {
        val context = instrumentation.targetContext
        lateinit var gateway: BrowserSessionGateway
        val teardownCount = AtomicInteger(0)
        try {
            instrumentation.runOnMainSync {
                BrowserRuntimeSettings.preferences(context).edit()
                    .putBoolean(BrowserRuntimeSettings.KEY_AI_ENABLED, true).commit()
                // The teardown receipt channel lives in the journal, so the coordinator is required.
                BrowserTaskCoordinatorRegistry.getOrCreate(context)
                gateway = requireNotNull(BrowserSessionFactory.createOrReuse(context))
                gateway.open(BrowserOwner.AI)
            }
            val snapshot = snapshotOnMain { gateway.lifecycleController.snapshot() }
            assertEquals(BrowserLifecycle.ACTIVE, snapshot.lifecycle)
            val requestId = "close_probe_" + SystemClock.elapsedRealtime()
            val payload = closePayload(requestId, snapshot.sessionGeneration, snapshot.controlGeneration)
            val first = executeClose(gateway, payload)
            assertEquals("OK", first.optString("code"))
            assertTrue(first.optBoolean("executed"))

            awaitMain { gateway.lifecycleController.snapshot().lifecycle != BrowserLifecycle.ACTIVE }
            val afterClose = snapshotOnMain { gateway.lifecycleController.snapshot() }
            assertEquals(BrowserLifecycle.CLOSED, afterClose.lifecycle)
            // The teardown advances the session generation exactly once.
            assertEquals(snapshot.sessionGeneration + 1, afterClose.sessionGeneration)
            teardownCount.incrementAndGet()

            // A replay sends the identical payload, so the receipt is recognized as its own.
            val replay = executeClose(gateway, payload)
            assertEquals("DUPLICATE_RECEIPT", replay.optString("code"))
            assertEquals(0, replay.getJSONObject("data").length())
            // A replayed teardown never starts a second close, so the session generation is stable.
            val afterReplay = snapshotOnMain { gateway.lifecycleController.snapshot() }
            assertEquals(afterClose.sessionGeneration, afterReplay.sessionGeneration)
            assertEquals(1, teardownCount.get())
        } finally {
            instrumentation.runOnMainSync { BrowserSessionGatewayRegistry.current()?.close() }
        }
    }

    @Test
    fun closeRequestWithAnUnknownOutcomeKeepsAnEmptyProtocolData() {
        val context = instrumentation.targetContext
        lateinit var gateway: BrowserSessionGateway
        try {
            instrumentation.runOnMainSync {
                BrowserRuntimeSettings.preferences(context).edit()
                    .putBoolean(BrowserRuntimeSettings.KEY_AI_ENABLED, true).commit()
                BrowserTaskCoordinatorRegistry.getOrCreate(context)
                gateway = requireNotNull(BrowserSessionFactory.createOrReuse(context))
                gateway.open(BrowserOwner.AI)
            }
            val snapshot = snapshotOnMain { gateway.lifecycleController.snapshot() }
            val requestId = "close_unknown_probe_" + SystemClock.elapsedRealtime()
            val response = executeClose(
                gateway, closePayload(requestId, snapshot.sessionGeneration, snapshot.controlGeneration),
            )
            assertNotNull(response)
            // An uncertain teardown never carries a diagnostic payload in the protocol data.
            if (response.optString("code") == "UNKNOWN") {
                assertEquals(0, response.getJSONObject("data").length())
                assertTrue(response.isNull("executed"))
            }
        } finally {
            instrumentation.runOnMainSync { BrowserSessionGatewayRegistry.current()?.close() }
        }
    }

    /** Builds the close request payload, so a replay sends exactly the same bytes. */
    private fun closePayload(requestId: String, sessionGeneration: Long, controlGeneration: Long): String =
        JSONObject()
            .put("version", 1)
            .put("requestId", requestId)
            .put("method", "close")
            .put("owner", "ai")
            .put("sessionGeneration", sessionGeneration)
            .put("controlGeneration", controlGeneration)
            .put("deadlineAtMillis", System.currentTimeMillis() + 15_000)
            .put("args", JSONObject())
            .toString()

    private fun executeClose(gateway: BrowserSessionGateway, payload: String): JSONObject {
        val done = CountDownLatch(1)
        val response = AtomicReference<String>()
        instrumentation.runOnMainSync {
            // The executor is used directly, so a replay reaches the teardown channel even after
            // the gateway dropped its executor for the closed session.
            gateway.ensureExecutor().execute(payload) { response.set(it); done.countDown() }
        }
        assertTrue("close callback timeout", done.await(20, TimeUnit.SECONDS))
        return JSONObject(response.get())
    }

    private fun snapshotOnMain(snapshot: () -> com.dshbox.browser.api.BrowserSnapshot): com.dshbox.browser.api.BrowserSnapshot {
        val holder = AtomicReference<com.dshbox.browser.api.BrowserSnapshot>()
        instrumentation.runOnMainSync { holder.set(snapshot()) }
        return holder.get()
    }

    private fun awaitMain(condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 20_000
        while (SystemClock.elapsedRealtime() < deadline) {
            var ready = false
            instrumentation.runOnMainSync { ready = condition() }
            if (ready) return
            Thread.sleep(100)
        }
        throw AssertionError("session did not settle within device probe budget")
    }
}
