package com.dshbox.app.sandbox

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.ServerSocket

/**
 * 健康检查对 DSH 0.1.2-rc.1 认证行为的兼容性回归。
 * DSH 新版 webserver 对无 token 请求返回 401/302——任何 HTTP 响应都说明
 * webserver 存活，只有连不上/超时才判不健康（修复前只认 200..299，
 * 401 导致 DSH 被误判未就绪、120s 超时、进程残留占端口）。
 */
class HttpHealthCheckerTest {

    /** 起一个只回固定状态码的单请求 HTTP 服务，跑完即关。 */
    private suspend fun withResponse(
        statusLine: String,
        block: suspend (HttpHealthChecker) -> Unit,
    ) {
        val server = ServerSocket(0)
        val thread = Thread {
            try {
                // 循环 accept：健康检查会先做一次端口探测连接（无请求、直接关闭），
                // 再发起真正的 HTTP 请求——每个连接都要被消费。
                while (true) {
                    val socket = try {
                        server.accept()
                    } catch (_: Exception) {
                        break
                    }
                    try {
                        socket.use { s ->
                            val reader = s.getInputStream().bufferedReader()
                            var gotRequest = false
                            while (true) {
                                val line = reader.readLine() ?: break
                                gotRequest = true
                                if (line.isEmpty()) break
                            }
                            if (gotRequest) {
                                s.getOutputStream().write(
                                    "$statusLine\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(),
                                )
                            }
                        }
                    } catch (_: Exception) {
                        // per-connection failure: keep serving
                    }
                }
            } catch (_: Exception) {
                // server closed
            }
        }
        thread.isDaemon = true
        thread.start()
        try {
            val checker = HttpHealthChecker(
                port = server.localPort,
                connectTimeoutMs = 1_000,
                readTimeoutMs = 2_000,
            )
            block(checker)
        } finally {
            server.close()
            thread.join(2_000)
        }
    }

    @Test
    fun `HTTP 401（认证要求）视为 webserver 存活`() = runBlocking {
        withResponse("HTTP/1.1 401 Unauthorized") { checker ->
            assertTrue(checker.check().webUiReady)
        }
    }

    @Test
    fun `HTTP 302（重定向）视为 webserver 存活`() = runBlocking {
        withResponse("HTTP/1.1 302 Found") { checker ->
            assertTrue(checker.check().webUiReady)
        }
    }

    @Test
    fun `HTTP 200 视为存活`() = runBlocking {
        withResponse("HTTP/1.1 200 OK") { checker ->
            assertTrue(checker.check().webUiReady)
        }
    }

    @Test
    fun `HTTP 500 视为存活（服务在处理请求即算活着）`() = runBlocking {
        withResponse("HTTP/1.1 500 Internal Server Error") { checker ->
            assertTrue(checker.check().webUiReady)
        }
    }

    @Test
    fun `端口未监听视为不健康`() = runBlocking {
        val checker = HttpHealthChecker(
            port = 1, // 无服务监听的端口
            connectTimeoutMs = 500,
            readTimeoutMs = 500,
        )
        assertFalse(checker.check().webUiReady)
    }

    @Test
    fun `404 路由缺失视为存活（SPA 路由由前端处理）`() = runBlocking {
        withResponse("HTTP/1.1 404 Not Found") { checker ->
            assertTrue(checker.check().webUiReady)
        }
    }

    // ── 占用者甄别（token 探活口径）─────────────────────────────

    /** 起一个只回固定状态码并记录首个请求行的单请求 HTTP 服务，跑完即关。 */
    private suspend fun withResponseCapturingRequest(
        statusLine: String,
        block: suspend (HttpHealthChecker, List<String>) -> Unit,
    ) {
        val server = ServerSocket(0)
        val requestLines = java.util.Collections.synchronizedList(mutableListOf<String>())
        val thread = Thread {
            try {
                while (true) {
                    val socket = try {
                        server.accept()
                    } catch (_: Exception) {
                        break
                    }
                    try {
                        socket.use { s ->
                            val reader = s.getInputStream().bufferedReader()
                            var gotRequest = false
                            while (true) {
                                val line = reader.readLine() ?: break
                                if (!gotRequest) requestLines.add(line)
                                gotRequest = true
                                if (line.isEmpty()) break
                            }
                            if (gotRequest) {
                                s.getOutputStream().write(
                                    "$statusLine\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(),
                                )
                            }
                        }
                    } catch (_: Exception) {
                        // per-connection failure: keep serving
                    }
                }
            } catch (_: Exception) {
                // server closed
            }
        }
        thread.isDaemon = true
        thread.start()
        try {
            val checker = HttpHealthChecker(
                port = server.localPort,
                connectTimeoutMs = 1_000,
                readTimeoutMs = 2_000,
                tokenProvider = { "probe-token" },
            )
            block(checker, requestLines)
        } finally {
            server.close()
            thread.join(2_000)
        }
    }

    @Test
    fun `带 token 探活请求落在 token 查询参数上`() = runBlocking {
        withResponseCapturingRequest("HTTP/1.1 200 OK") { checker, requestLines ->
            checker.check()
            assertTrue(
                "probe request line: $requestLines",
                requestLines.any { it.contains("token=probe-token") },
            )
        }
    }

    @Test
    fun `占用者对 token 探活回 401 判不健康（不是自己的 DSH）`() = runBlocking {
        withResponseCapturingRequest("HTTP/1.1 401 Unauthorized") { checker, _ ->
            assertFalse(checker.check().webUiReady)
        }
    }

    @Test
    fun `自己的 DSH 对 token 探活回 200 判存活`() = runBlocking {
        withResponseCapturingRequest("HTTP/1.1 200 OK") { checker, _ ->
            assertTrue(checker.check().webUiReady)
        }
    }

    @Test
    fun `token 探活回 302 判存活（网关或跳转中间层）`() = runBlocking {
        withResponseCapturingRequest("HTTP/1.1 302 Found") { checker, _ ->
            assertTrue(checker.check().webUiReady)
        }
    }

    // ── 检查器重建接线（占用者甄别口径恒注入）──────────────────

    @get:Rule
    val tmp = TemporaryFolder()

    /**
     * 启动路径按端口重建检查器时恒注入 token 口径（含第一空闲端口恰为 3080
     * 的常见场景）——端口未变不是跳过重建的理由，否则「占用者甄别」在端口
     * 未挪动时不生效。
     */
    @Test
    fun `dshHealthCheckerForPort 任意端口恒带 token 探活口径`() {
        val manager = DefaultSandboxManager(SandboxConfig(appFilesDir = tmp.newFolder("app-files")))
        assertTrue(manager.dshHealthCheckerForPort(3080).usesTokenProbe)
        assertTrue(manager.dshHealthCheckerForPort(3099).usesTokenProbe)
    }

    // ── 响应分类纯函数（口径钉死）──────────────────────────────

    @Test
    fun `无 token 口径：任何 HTTP 响应都算存活，无响应不健康`() {
        assertTrue(classifyWebUiProbe(httpCode = 200, tokenAvailable = false))
        assertTrue(classifyWebUiProbe(httpCode = 401, tokenAvailable = false))
        assertTrue(classifyWebUiProbe(httpCode = 404, tokenAvailable = false))
        assertTrue(classifyWebUiProbe(httpCode = 500, tokenAvailable = false))
        assertFalse(classifyWebUiProbe(httpCode = null, tokenAvailable = false))
    }

    @Test
    fun `有 token 口径：401 到 403 判不是自己，其余响应算存活`() {
        assertTrue(classifyWebUiProbe(httpCode = 200, tokenAvailable = true))
        assertTrue(classifyWebUiProbe(httpCode = 302, tokenAvailable = true))
        assertTrue(classifyWebUiProbe(httpCode = 404, tokenAvailable = true))
        assertTrue(classifyWebUiProbe(httpCode = 500, tokenAvailable = true))
        assertFalse(classifyWebUiProbe(httpCode = 401, tokenAvailable = true))
        assertFalse(classifyWebUiProbe(httpCode = 403, tokenAvailable = true))
        assertFalse(classifyWebUiProbe(httpCode = null, tokenAvailable = true))
    }


    @Test
    fun `探活 Cookie 只保留 name=value，跳过属性与删除型 Cookie`() {
        val header = "dsh_auth_abc=xyz123; Max-Age=2592000; Path=/; Expires=Wed, 21 Jan 2027 00:00:00 GMT; HttpOnly; SameSite=Strict"
        assertEquals("dsh_auth_abc=xyz123", extractProbeCookie(listOf(header)))
        val expired = "old_auth=; Max-Age=0; Path=/; Expires=Thu, 01 Jan 1970 00:00:00 GMT"
        val valid = "new_auth=tokenValue; Path=/; HttpOnly"
        assertEquals("new_auth=tokenValue", extractProbeCookie(listOf(expired, valid)))
        assertNull(extractProbeCookie(listOf(expired)))
        assertNull(extractProbeCookie(null))
        assertNull(extractProbeCookie(emptyList()))
        assertNull(extractProbeCookie(listOf("", "garbage", "=value", "name=")))
    }

}