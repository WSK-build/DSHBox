package com.dshbox.app.sandbox

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections

/**
 * 探活 Cookie 复用：DSH 0.3.0 起无 Cookie 的 token 探测每次都会新增一条设备凭证
 * 并重写 .credentials.yaml。这里用按请求内容应答的本地假服务固定探测顺序：
 * 首次用 token 兑换 Cookie，之后只带 Cookie、不带 token。
 */
class HttpHealthCheckerCookieTest {

    private val mintedCookie = "dsh-auth-" + "a".repeat(43)
    private val staleCookie = "dsh-auth-" + "b".repeat(43)
    private val otherCookie = "dsh-auth-" + "c".repeat(43)

    private data class ProbeRequest(
        val requestLine: String,
        val headers: Map<String, String>,
    ) {
        val target: String get() = requestLine.split(' ').getOrElse(1) { "" }
        val cookie: String? get() = headers["cookie"]
    }

    private data class FakeResponse(
        val statusLine: String,
        val headers: List<Pair<String, String>> = emptyList(),
    )

    private class FakeDshServer(
        private val responder: (ProbeRequest) -> FakeResponse,
    ) : AutoCloseable {
        private val server = ServerSocket(0)
        val port: Int get() = server.localPort
        val requests: MutableList<ProbeRequest> = Collections.synchronizedList(mutableListOf())
        private val thread = Thread {
            try {
                while (true) {
                    val socket = try {
                        server.accept()
                    } catch (_: Exception) {
                        break
                    }
                    try {
                        socket.use { handle(it) }
                    } catch (_: Exception) {
                        // 单个连接失败不影响后续
                    }
                }
            } catch (_: Exception) {
                // server closed
            }
        }.apply {
            isDaemon = true
            start()
        }

        private fun handle(socket: Socket) {
            val reader = socket.getInputStream().bufferedReader()
            val requestLine = reader.readLine() ?: return
            val headers = linkedMapOf<String, String>()
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                val separator = line.indexOf(':')
                if (separator > 0) {
                    headers[line.substring(0, separator).trim().lowercase()] =
                        line.substring(separator + 1).trim()
                }
            }
            val request = ProbeRequest(requestLine, headers)
            requests.add(request)
            val response = responder(request)
            val body = buildString {
                append(response.statusLine).append("\r\n")
                for ((name, value) in response.headers) {
                    append(name).append(": ").append(value).append("\r\n")
                }
                append("Content-Length: 0\r\nConnection: close\r\n\r\n")
            }
            socket.getOutputStream().write(body.toByteArray())
            socket.getOutputStream().flush()
        }

        override fun close() {
            server.close()
            thread.join(2_000)
        }
    }

    @Test
    fun `首次 token 兑换后复用 Cookie，探测不再携带 token`() = runBlocking {
        FakeDshServer { request ->
            when {
                request.target.contains("token=launch-token") -> FakeResponse(
                    "HTTP/1.1 303 See Other",
                    listOf(
                        "Set-Cookie" to "$mintedCookie=v1.session.value; Path=/; HttpOnly; Max-Age=2592000",
                        "Set-Cookie" to "$staleCookie=v1.stale.value; Path=/; Max-Age=0",
                    ),
                )
                request.cookie == "$mintedCookie=v1.session.value" -> FakeResponse("HTTP/1.1 200 OK")
                else -> FakeResponse("HTTP/1.1 401 Unauthorized")
            }
        }.use { server ->
            val checker = HttpHealthChecker(
                port = server.port,
                connectTimeoutMs = 1_000,
                readTimeoutMs = 2_000,
                tokenProvider = { "launch-token" },
            )
            assertTrue(checker.check().webUiReady)
            assertTrue(checker.check().webUiReady)

            val probeRequests = server.requests.toList()
            assertEquals(2, probeRequests.size)
            assertTrue(probeRequests[0].target.contains("token=launch-token"))
            assertFalse(probeRequests[1].target.contains("token="))
            assertEquals("$mintedCookie=v1.session.value", probeRequests[1].cookie)
        }
    }

    @Test
    fun `Cookie 被拒后重新兑换一次并在后续复用新 Cookie`() = runBlocking {
        var exchanges = 0
        FakeDshServer { request ->
            when {
                request.target.contains("token=") -> {
                    exchanges++
                    FakeResponse(
                        "HTTP/1.1 303 See Other",
                        listOf("Set-Cookie" to "$mintedCookie=v1.exchange$exchanges.value; Path=/; Max-Age=2592000"),
                    )
                }
                request.cookie == "$mintedCookie=v1.exchange2.value" -> FakeResponse("HTTP/1.1 200 OK")
                else -> FakeResponse("HTTP/1.1 401 Unauthorized")
            }
        }.use { server ->
            val checker = HttpHealthChecker(
                port = server.port,
                connectTimeoutMs = 1_000,
                readTimeoutMs = 2_000,
                tokenProvider = { "launch-token" },
            )
            assertTrue(checker.check().webUiReady) // 兑换第一次
            assertTrue(checker.check().webUiReady) // 旧 Cookie 被拒，重新兑换
            assertTrue(checker.check().webUiReady) // 新 Cookie 有效
            assertEquals(2, exchanges)
            assertEquals(
                listOf(
                    null,
                    "$mintedCookie=v1.exchange1.value",
                    null,
                    "$mintedCookie=v1.exchange2.value",
                ),
                server.requests.toList().map { it.cookie },
            )
        }
    }

    @Test
    fun `持续被拒时限制兑换次数并退回普通探活`() = runBlocking {
        var exchanges = 0
        FakeDshServer { request ->
            if (request.target.contains("token=")) {
                exchanges++
                FakeResponse(
                    "HTTP/1.1 303 See Other",
                    listOf("Set-Cookie" to "$mintedCookie=v1.exchange$exchanges.value; Path=/; Max-Age=2592000"),
                )
            } else {
                FakeResponse("HTTP/1.1 401 Unauthorized")
            }
        }.use { server ->
            val checker = HttpHealthChecker(
                port = server.port,
                connectTimeoutMs = 1_000,
                readTimeoutMs = 2_000,
                tokenProvider = { "launch-token" },
            )
            repeat(5) { assertTrue(checker.check().webUiReady) }
            assertEquals(2, exchanges)
            assertEquals(2, server.requests.count { it.target.contains("token=") })
            val tail = server.requests.toList().takeLast(2)
            assertTrue(tail.all { it.target == "/" && it.cookie == null })
        }
    }

    @Test
    fun `兑换成功但没有 Set-Cookie 时达到上限后不再兑换`() = runBlocking {
        var exchanges = 0
        FakeDshServer { request ->
            if (request.target.contains("token=")) {
                exchanges++
                FakeResponse("HTTP/1.1 303 See Other")
            } else {
                FakeResponse("HTTP/1.1 401 Unauthorized")
            }
        }.use { server ->
            val checker = HttpHealthChecker(
                port = server.port,
                connectTimeoutMs = 1_000,
                readTimeoutMs = 2_000,
                tokenProvider = { "launch-token" },
            )
            repeat(4) { assertTrue(checker.check().webUiReady) }
            assertEquals(2, exchanges)
            val tail = server.requests.toList().takeLast(2)
            assertTrue(tail.all { it.target == "/" && it.cookie == null })
        }
    }

    @Test
    fun `端口占用者对 token 回 401 时持续判不健康且不缓存 Cookie`() = runBlocking {
        FakeDshServer { FakeResponse("HTTP/1.1 401 Unauthorized") }.use { server ->
            val store = DshProbeCookieStore()
            val checker = HttpHealthChecker(
                port = server.port,
                connectTimeoutMs = 1_000,
                readTimeoutMs = 2_000,
                tokenProvider = { "launch-token" },
                probeCookieStore = store,
            )
            repeat(3) { assertFalse(checker.check().webUiReady) }
            assertTrue(server.requests.all { it.target.contains("token=launch-token") && it.cookie == null })
            assertNull(store.get("127.0.0.1", server.port))
        }
    }

    @Test
    fun `共享 Cookie 缓存时端口不变的重建检查器直接复用 Cookie`() = runBlocking {
        var exchanges = 0
        FakeDshServer { request ->
            when {
                request.target.contains("token=") -> {
                    exchanges++
                    FakeResponse(
                        "HTTP/1.1 303 See Other",
                        listOf("Set-Cookie" to "$mintedCookie=v1.shared.value; Path=/; Max-Age=2592000"),
                    )
                }
                request.cookie == "$mintedCookie=v1.shared.value" -> FakeResponse("HTTP/1.1 200 OK")
                else -> FakeResponse("HTTP/1.1 401 Unauthorized")
            }
        }.use { server ->
            val store = DshProbeCookieStore()
            val first = HttpHealthChecker(
                port = server.port,
                connectTimeoutMs = 1_000,
                readTimeoutMs = 2_000,
                tokenProvider = { "launch-token" },
                probeCookieStore = store,
            )
            val second = HttpHealthChecker(
                port = server.port,
                connectTimeoutMs = 1_000,
                readTimeoutMs = 2_000,
                tokenProvider = { "launch-token" },
                probeCookieStore = store,
            )
            assertTrue(first.check().webUiReady)
            assertTrue(second.check().webUiReady)
            assertEquals(1, exchanges)
            assertEquals("$mintedCookie=v1.shared.value", server.requests.toList().last().cookie)
        }
    }

    @Test
    fun `并发检查只兑换一次 Cookie`() = runBlocking {
        var exchanges = 0
        FakeDshServer { request ->
            when {
                request.target.contains("token=") -> {
                    exchanges++
                    FakeResponse(
                        "HTTP/1.1 303 See Other",
                        listOf("Set-Cookie" to "$mintedCookie=v1.concurrent.value; Path=/; Max-Age=2592000"),
                    )
                }
                request.cookie == "$mintedCookie=v1.concurrent.value" -> FakeResponse("HTTP/1.1 200 OK")
                else -> FakeResponse("HTTP/1.1 401 Unauthorized")
            }
        }.use { server ->
            val checker = HttpHealthChecker(
                port = server.port,
                connectTimeoutMs = 1_000,
                readTimeoutMs = 2_000,
                tokenProvider = { "launch-token" },
            )
            val results = coroutineScope {
                List(4) { async(Dispatchers.IO) { checker.check().webUiReady } }.awaitAll()
            }
            assertTrue(results.all { it })
            assertEquals(1, exchanges)
            assertTrue(server.requests.any { it.cookie == "$mintedCookie=v1.concurrent.value" })
        }
    }

    @Test
    fun `解析 Set-Cookie 时跳过 superseded 取 minted`() {
        assertEquals(
            DshAuthCookie(mintedCookie, "v1.signed.value"),
            parseDshAuthCookie(
                listOf(
                    "$mintedCookie=v1.signed.value; Path=/; HttpOnly; Max-Age=2592000",
                    "$staleCookie=v1.stale.value; Path=/; Max-Age=0",
                ),
            ),
        )
        assertNull(parseDshAuthCookie(listOf("$staleCookie=v1.stale.value; Path=/; Max-Age=0")))
        assertNull(parseDshAuthCookie(listOf("$mintedCookie=; Path=/; Max-Age=10")))
        assertNull(parseDshAuthCookie(listOf("other=value; Path=/")))
        assertNull(parseDshAuthCookie(listOf("dsh-auth-short=v1.short.value; Path=/")))
        assertNull(parseDshAuthCookie(listOf("$mintedCookie=v1.bad value; Path=/")))
        assertNull(parseDshAuthCookie(listOf("$mintedCookie=v1.bad\nInjected: 1; Path=/")))
        assertEquals(
            DshAuthCookie(otherCookie, "v1.ok.value"),
            parseDshAuthCookie(listOf("$otherCookie=v1.ok.value; Path=/")),
        )
    }

    @Test
    fun `无 token 检查器保持普通探活，不发 token 也不带 Cookie`() = runBlocking {
        FakeDshServer { FakeResponse("HTTP/1.1 401 Unauthorized") }.use { server ->
            val checker = HttpHealthChecker(
                port = server.port,
                connectTimeoutMs = 1_000,
                readTimeoutMs = 2_000,
            )
            assertTrue(checker.check().webUiReady)
            val request = server.requests.single()
            assertEquals("/", request.target)
            assertNull(request.cookie)
        }
    }
}
