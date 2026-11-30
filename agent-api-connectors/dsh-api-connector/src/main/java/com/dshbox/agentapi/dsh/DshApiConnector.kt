package com.dshbox.agentapi.dsh

import android.util.Log
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/**
 * DSH API 接入器：宿主通过本机 DSH 的 API 接入会话、事件与发送能力。
 *
 * 协议（本机 DSH 0.2.x，已实测）：
 * 1. `GET /connect?token=<launchToken>` → 302 + `Set-Cookie`；
 * 2. 一元方法：`POST /api/<method>`，请求体
 *    `{"type":"client-request","rpcId":...,"method":...,"payload":{"args":{…}}}`；
 *    args 里的参数名随方法而定：`session/prompt` 用 `request`，`session/list` 用 `_request`；
 * 3. 会话流：`ws://host/api/remote.mux`（带 cookie），
 *    `{"type":"open","streamId":…,"endpoint":"session/follow","payload":{"args":{"request":{…}}}}`。
 *
 * 端口/令牌会随 DSH 重启变化，cookie 又按 authority 绑定：上层在端点变化时
 * 调用 [start] 即可；本类会丢弃旧 cookie 并重新换票、重连、重开 follow。
 */
class DshApiConnector(
    private val http: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false)
        .build(),
) {
    private val gson = com.google.gson.Gson()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val cookieMutex = Mutex()

    /** 串行化 start/stop/selectSession：三者来自不同线程，必须与重连代际一起原子更新。 */
    private val lifecycleLock = Any()

    private val _state = MutableStateFlow(DshConnectionState.STOPPED)
    val state: StateFlow<DshConnectionState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<DshApiEvent>(
        replay = 0,
        extraBufferCapacity = 512,
    )
    val events: SharedFlow<DshApiEvent> = _events.asSharedFlow()

    /** 事件先入无界通道再由协程串行转发：WS 回调线程不会因消费者慢而丢帧。 */
    private val eventQueue = Channel<DshApiEvent>(Channel.UNLIMITED)

    init {
        scope.launch {
            for (event in eventQueue) _events.emit(event)
        }
    }

    @Volatile
    private var endpoint: DshApiEndpoint? = null

    @Volatile
    private var cookie: String? = null

    @Volatile
    private var cookieRoot: String? = null

    @Volatile
    private var selectedSession: String? = null

    private var loopJob: Job? = null
    @Volatile
    private var socket: WebSocket? = null

    @Volatile
    private var generation = 0

    /** 当前跟随的会话（null = 只保持鉴权，不建流）。 */
    val currentSession: String? get() = selectedSession

    /**
     * 接入/切换 DSH 端点。重复传入相同端点且循环在跑时不会重建。
     * 端点变化（端口/令牌）会丢弃旧 cookie 并重新鉴权。
     */
    fun start(endpoint: DshApiEndpoint) {
        synchronized(lifecycleLock) {
            val old = this.endpoint
            if (old == endpoint && loopJob?.isActive == true) return
            this.endpoint = endpoint
            cookie = null
            cookieRoot = null
            restartLoopLocked()
        }
    }

    /** 停止并清空端点（DSH 停止/应用退出）。 */
    fun stop() {
        synchronized(lifecycleLock) {
            endpoint = null
            selectedSession = null
            cookie = null
            cookieRoot = null
            generation++
            loopJob?.cancel()
            loopJob = null
            socket?.cancel()
            socket = null
            _state.value = DshConnectionState.STOPPED
        }
    }

    /** 切换跟随的会话；null 表示只鉴权不建流。 */
    fun selectSession(sessionId: String?) {
        synchronized(lifecycleLock) {
            if (selectedSession == sessionId) return
            selectedSession = sessionId
            if (endpoint != null) restartLoopLocked()
        }
    }

    /**
     * 拉取会话列表（HTTP 一元 RPC）。失败返回空列表，由 UI 显示空态。
     */
    suspend fun listSessions(): List<DshSessionSummary> = withContext(Dispatchers.IO) {
        val runtime = endpoint ?: return@withContext emptyList()
        val value = rpc(runtime, "session/list", JsonObject().apply { add("_request", JsonObject()) })
            ?: return@withContext emptyList()
        DshFollowParser.parseSessionList(value.asJsonObjectOrNull())
    }

    /**
     * 向会话发送一条文本输入。
     * @param steer true = 插入下一步；false = 排一个后续 turn。
     * @return 是否被 DSH 接受。
     */
    suspend fun prompt(sessionId: String, text: String, steer: Boolean = false): Boolean =
        withContext(Dispatchers.IO) {
        if (text.isBlank()) return@withContext false
        val runtime = endpoint ?: return@withContext false
        val request = buildPromptRequest(
            sessionId = sessionId,
            text = text,
            requestId = UUID.randomUUID().toString(),
            steer = steer,
        )
        val value = rpc(runtime, "session/prompt", buildPromptArgs(request))
        value?.asJsonObjectOrNull()?.get("accepted")?.asBoolean == true
    }

    /** 释放协程与连接（进程退出/模块卸载）。 */
    fun close() {
        stop()
        scope.cancel()
    }

    // ---- 连接循环 ----

    private fun restartLoopLocked() {
        generation++
        val gen = generation
        socket?.cancel()
        socket = null
        loopJob?.cancel()
        loopJob = scope.launch {
            var backoff = 1_000L
            while (isActive && gen == generation) {
                val runtime = endpoint ?: break
                _state.value = DshConnectionState.CONNECTING
                val ticket = ensureCookie(runtime)
                if (gen != generation) break
                if (ticket == null) {
                    _state.value = DshConnectionState.RETRYING
                    delay(backoff)
                    backoff = (backoff * 2).coerceAtMost(MAX_BACKOFF_MS)
                    continue
                }
                _state.value = DshConnectionState.CONNECTED
                backoff = 1_000L
                val sessionId = selectedSession
                if (sessionId == null) {
                    // 鉴权成功但未选会话：挂起等待 selectSession 触发重启。
                    awaitCancellation()
                }
                val failure = followOnce(runtime, ticket, sessionId, gen)
                if (gen != generation) break
                if (failure is AuthFailure) invalidateCookie()
                _state.value = DshConnectionState.RETRYING
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(MAX_BACKOFF_MS)
            }
        }
    }

    private suspend fun invalidateCookie() = cookieMutex.withLock {
        cookie = null
        cookieRoot = null
    }

    private suspend fun ensureCookie(runtime: DshApiEndpoint): String? = cookieMutex.withLock {
        val existing = cookie
        if (existing != null && cookieRoot == runtime.root) return@withLock existing
        val fresh = authenticate(runtime) ?: return@withLock null
        cookie = fresh
        cookieRoot = runtime.root
        fresh
    }

    private fun authenticate(runtime: DshApiEndpoint): String? {
        val url = "${runtime.root}/connect?token=${encodeQuery(runtime.token)}"
        val request = Request.Builder().url(url).get().build()
        return try {
            http.newCall(request).execute().use { response ->
                if (response.code !in 300..399) return null
                val setCookie = response.headers("Set-Cookie").firstOrNull() ?: return null
                setCookie.substringBefore(';').takeIf { it.isNotBlank() }
            }
        } catch (_: IOException) {
            null
        }
    }

    /** 打开一次 follow，直到 socket 关闭/失败；返回失败原因（正常关闭返回 null）。 */
    private suspend fun followOnce(
        runtime: DshApiEndpoint,
        ticket: String,
        sessionId: String,
        gen: Int,
    ): Throwable? = suspendCancellableCoroutine { continuation ->
        val settled = AtomicBoolean(false)
        val request = Request.Builder()
            .url("${runtime.websocketRoot}/api/remote.mux")
            .header("Cookie", ticket)
            .header("Origin", runtime.root)
            .build()
        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (gen != generation) {
                    webSocket.close(1000, null)
                    return
                }
                _state.value = DshConnectionState.CONNECTED
                val payload = JsonObject().apply {
                    addProperty("type", "open")
                    addProperty("streamId", "follow-1")
                    addProperty("endpoint", "session/follow")
                    add("payload", JsonObject().apply {
                        add("args", JsonObject().apply {
                            add("request", JsonObject().apply {
                                add("address", JsonObject().apply {
                                    addProperty("kind", "session")
                                    addProperty("sessionId", sessionId)
                                })
                                addProperty("assistantStream", true)
                                addProperty("maxMessages", FOLLOW_MAX_MESSAGES)
                            })
                        })
                    })
                }
                webSocket.send(gson.toJson(payload))
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (gen != generation) return
                val events = runCatching { DshFollowParser.parseFrame(text, sessionId) }.getOrDefault(emptyList())
                for (event in events) eventQueue.trySend(event)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val auth = response?.code == 401 || response?.code == 403
                if (settled.compareAndSet(false, true)) {
                    continuation.resumeWith(Result.success(if (auth) AuthFailure() else t))
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (settled.compareAndSet(false, true)) {
                    continuation.resumeWith(Result.success(null))
                }
            }
        }
        val ws = http.newWebSocket(request, listener)
        // 旧代际的 follow 可能在新循环启动后才返回：只登记仍属当前代际的 socket。
        val current = synchronized(lifecycleLock) {
            if (gen == generation) {
                socket = ws
                true
            } else {
                false
            }
        }
        if (!current) ws.cancel()
        continuation.invokeOnCancellation {
            ws.cancel()
            synchronized(lifecycleLock) {
                if (socket === ws) socket = null
            }
        }
    }

    // ---- 一元 RPC ----

    private suspend fun rpc(
        runtime: DshApiEndpoint,
        method: String,
        args: JsonObject,
        retryOnAuthFailure: Boolean = true,
    ): JsonElement? {
        val ticket = ensureCookie(runtime) ?: return null
        val envelope = JsonObject().apply {
            addProperty("type", "client-request")
            addProperty("rpcId", UUID.randomUUID().toString())
            addProperty("method", method)
            add("payload", JsonObject().apply { add("args", args) })
        }
        val request = Request.Builder()
            .url("${runtime.root}/api/$method")
            .header("Cookie", ticket)
            .header("Origin", runtime.root)
            .header("Content-Type", "application/json")
            .post(gson.toJson(envelope).toRequestBody(JSON_MEDIA))
            .build()
        return try {
            http.newCall(request).execute().use { response ->
                if ((response.code == 401 || response.code == 403) && retryOnAuthFailure) {
                    invalidateCookie()
                    return rpc(runtime, method, args, retryOnAuthFailure = false)
                }
                if (!response.isSuccessful) {
                    Log.w(TAG, "rpc $method failed: http=${response.code}")
                    return null
                }
                val body = response.body?.string() ?: return null
                val root = runCatching { JsonParser.parseString(body).asJsonObject }.getOrNull()
                if (root == null) {
                    Log.w(TAG, "rpc $method failed: response is not a JSON object")
                    return null
                }
                val result = root.getAsJsonObject("result")
                if (result == null) {
                    Log.w(TAG, "rpc $method failed: response has no result")
                    return null
                }
                if (result.get("ok")?.asBoolean != true) {
                    val error = result.get("error")?.asJsonObjectOrNull()
                    Log.w(
                        TAG,
                        "rpc $method rejected: code=${error?.optString("code")}, " +
                            "message=${error?.optString("message")}",
                    )
                    return null
                }
                result.get("value")
            }
        } catch (_: IOException) {
            null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            null
        }
    }

    private class AuthFailure : Exception("DSH remote authentication rejected")

    private fun encodeQuery(value: String): String =
        java.net.URLEncoder.encode(value, "UTF-8")

    private companion object {
        const val TAG = "DshApiConnector"
        const val MAX_BACKOFF_MS = 10_000L
        const val FOLLOW_MAX_MESSAGES = 40
        val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }
}

/**
 * 组装 `session/prompt` 的请求对象：requestId 由调用方生成，保持纯函数便于单测。
 */
internal fun buildPromptRequest(
    sessionId: String,
    text: String,
    requestId: String,
    steer: Boolean,
): JsonObject = JsonObject().apply {
    addProperty("requestId", requestId)
    addProperty("sessionId", sessionId)
    addProperty("mode", if (steer) "steer" else "queue")
    add("content", com.google.gson.JsonArray().apply {
        add(JsonObject().apply {
            addProperty("type", "text")
            addProperty("text", text)
        })
    })
}

/** `session/prompt` 的 args：wire 参数名是 `request`（`session/list` 才用 `_request`）。 */
internal fun buildPromptArgs(request: JsonObject): JsonObject =
    JsonObject().apply { add("request", request) }

private fun JsonElement.asJsonObjectOrNull(): JsonObject? =
    if (isJsonObject) asJsonObject else null

private fun JsonObject.optString(name: String): String? =
    get(name)?.takeIf { it.isJsonPrimitive }?.asString
