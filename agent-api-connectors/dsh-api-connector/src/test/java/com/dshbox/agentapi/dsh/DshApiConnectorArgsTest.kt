package com.dshbox.agentapi.dsh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `session/prompt` 的 wire 契约：args 的参数名是 `request`（`session/list` 才用 `_request`）。
 * 参数名写错会被 gateway 以 arguments-invalid 拒绝、所有发送都失败，必须有测试锁住。
 */
class DshApiConnectorArgsTest {

    @Test
    fun promptArgsCarryOnlyRequestKey() {
        val request = buildPromptRequest(
            sessionId = "session-1",
            text = "帮我修键盘",
            requestId = "rid-1",
            steer = false,
        )
        val args = buildPromptArgs(request)

        assertEquals(setOf("request"), args.keySet())
        assertFalse(args.has("_request"))
        assertEquals(request, args.getAsJsonObject("request"))
    }

    @Test
    fun promptRequestKeepsContentShape() {
        val request = buildPromptRequest(
            sessionId = "session-1",
            text = "帮我修键盘",
            requestId = "rid-1",
            steer = true,
        )
        assertEquals("rid-1", request.get("requestId").asString)
        assertEquals("session-1", request.get("sessionId").asString)
        assertEquals("steer", request.get("mode").asString)
        val content = request.getAsJsonArray("content")
        assertEquals(1, content.size())
        val part = content[0].asJsonObject
        assertEquals("text", part.get("type").asString)
        assertEquals("帮我修键盘", part.get("text").asString)
    }

    @Test
    fun queueModeIsUsedWhenNotSteering() {
        val request = buildPromptRequest(
            sessionId = "session-1",
            text = "你好",
            requestId = "rid-2",
            steer = false,
        )
        assertEquals("queue", request.get("mode").asString)
    }
}
