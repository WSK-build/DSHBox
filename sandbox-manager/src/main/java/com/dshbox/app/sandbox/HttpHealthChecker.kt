package com.dshbox.app.sandbox

import com.dshbox.app.common.AppError
import com.dshbox.app.common.AppResult
import com.dshbox.app.common.Constants
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.net.URLEncoder

/**
 * HTTP health checker for the local DSH WebUI. A Ready decision requires
 * the port to be open and an HTTP probe to return any HTTP response (not
 * necessarily 200; DSH is an SPA, so 200/302/404 on a local route may still
 * mean the webserver is alive).
 *
 * 端口占用者识别：探测区间内的端口可能被同机其他应用占用，
 * “端口有 HTTP 响应”与“本应用的 DSH 存活”是两回事。注入 [tokenProvider] 后，
 * 探测请求携带本轮启动解析出的 launchToken：
 *  - 本轮 DSH 携带自己的 token 访问返回 2xx/3xx（与首页 token 换 cookie 同一规则）；
 *  - 占用 3080 的**其他**服务（典型为另一个 DSH 实例）不识别该 token，
 *    对带 token 的请求仍返回 401/403——[classifyWebUiProbe] 据此判定“非本应用”，
 *    健康结论为未就绪，不再被端口上的其他响应误导。
 * token 缺失（启动输出尚未解析出、或旧版 DSH 无 token 机制）时退化为原规则：
 * 任何 HTTP 响应均视为存活；该策略允许额外等待一轮健康循环，避免将运行中的 DSH
 * 误判为不可用。
 *
 * Cookie 复用：DSH 0.3.0 起每次无 Cookie 的 token 兑换都会在
 * host-authentication-token 账本新增一条设备凭证并重写整份 `.credentials.yaml`，
 * 2 秒一次的 token 探活会迅速撑大账本。因此有 token 口径的探测先用 launchToken
 * 兑换一次浏览器 Cookie，之后带 Cookie、不带 token 探测（命中已有凭证，不写账本）；
 * 仅在 Cookie 缺失或被拒时才重新兑换，并限制连续兑换次数，避免再次形成写入环路。
 * 兑换次数只统计服务端已接受（非 401/403）的兑换，因此达到上限时端口上必然是
 * 自己的 DSH，退回无 token 普通探测不会把占用者误判为存活。
 */
class HttpHealthChecker(
    private val host: String = Constants.DSH_DEFAULT_HOST,
    /** 检查目标端口：健康检查必须使用 DSH 的**实际**端口（运行期地址状态）。 */
    val port: Int = Constants.DSH_DEFAULT_PORT,
    private val path: String = "/",
    private val connectTimeoutMs: Int = 2_000,
    private val readTimeoutMs: Int = 3_000,
    /**
     * 本轮 DSH 的进程级 launchToken 取值口（缺省 null = 无 token 口径）。
     * 仅供"占用者甄别"与兑换探活 Cookie 使用；token 一旦轮换，下一次探测取现值。
     */
    private val tokenProvider: (() -> String?)? = null,
    /** 探活 Cookie 缓存（管理器注入共享实例，端口不变时跨检查器重建复用）。 */
    private val probeCookieStore: DshProbeCookieStore = DshProbeCookieStore(),
) : SandboxHealthChecker {

    /** 是否启用带 token 的探活规则（最小暴露，仅测试用于固定检查器接线）。 */
    internal val usesTokenProbe: Boolean get() = tokenProvider != null

    /** 串行化探测，避免并发调用同时发起 token 兑换。 */
    private val probeMutex = Mutex()

    /**
     * 上次「带 Cookie 探测成功」以来，服务端已接受的 token 兑换次数。
     * 正常流程兑换一次后 Cookie 探测成功即清零；若兑换被接受但 Cookie 始终
     * 不可用（响应未带 Cookie 或新 Cookie 仍被拒），达到 [MAX_UNCONFIRMED_EXCHANGES]
     * 后停止兑换、退回无 token 普通探测，避免每轮探活都写一次凭证账本。
     */
    private var unconfirmedExchangeCount = 0

    override suspend fun check(): SandboxHealth = withContext(Dispatchers.IO) {
        val portOpen = isPortOpen(host, port, connectTimeoutMs)
        val httpAlive = if (portOpen) probeMutex.withLock { httpProbe() } else false
        SandboxHealth(
            dshProcessRunning = portOpen,
            portOpen = portOpen,
            webUiReady = httpAlive,
        )
    }

    private fun isPortOpen(host: String, port: Int, timeoutMs: Int): Boolean =
        try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), timeoutMs)
                true
            }
        } catch (_: Exception) {
            false
        }

    private fun httpProbe(): Boolean {
        val token = tokenProvider?.invoke()?.takeIf { it.isNotBlank() }
            ?: return probeWithoutToken()

        if (!isLoopbackHost(host)) {
            // 会话 Cookie 只发给本机回环地址，避免凭证随探测请求离开本机。
            return exchangeToken(token)
        }

        val cookie = probeCookieStore.get(host, port)
        if (cookie != null) {
            val response = request(
                url = baseProbeUrl(),
                cookieHeader = "${cookie.name}=${cookie.value}",
            ) ?: return false
            if (response.code !in 401..403) {
                unconfirmedExchangeCount = 0
                return classifyWebUiProbe(httpCode = response.code, tokenAvailable = true)
            }
            // Cookie 被拒（过期、被撤销，或端口已换成其他应答者）：清掉后尝试重新兑换。
            probeCookieStore.clear(host, port)
            if (unconfirmedExchangeCount >= MAX_UNCONFIRMED_EXCHANGES) {
                return classifyWebUiProbe(httpCode = response.code, tokenAvailable = false)
            }
            return exchangeToken(token)
        }

        if (unconfirmedExchangeCount >= MAX_UNCONFIRMED_EXCHANGES) {
            return probeWithoutToken()
        }
        return exchangeToken(token)
    }

    /** 无 token 口径：任何 HTTP 响应都视为 webserver 存活（与修复前一致）。 */
    private fun probeWithoutToken(): Boolean {
        val response = request(baseProbeUrl(), cookieHeader = null) ?: return false
        return classifyWebUiProbe(httpCode = response.code, tokenAvailable = false)
    }

    /** 用 launchToken 兑换一次浏览器 Cookie；兑换响应同时用于占用者甄别。 */
    private fun exchangeToken(token: String): Boolean {
        val response = request(
            url = "http://$host:$port${tokenProbePath(path, token)}",
            cookieHeader = null,
        ) ?: return false
        val alive = classifyWebUiProbe(httpCode = response.code, tokenAvailable = true)
        if (alive) {
            unconfirmedExchangeCount++
            parseDshAuthCookie(response.setCookieHeaders)?.let { cookie ->
                probeCookieStore.put(host, port, cookie)
            }
        }
        return alive
    }

    private fun baseProbeUrl(): String = "http://$host:$port$path"

    private fun request(url: String, cookieHeader: String?): ProbeResponse? {
        var connection: HttpURLConnection? = null
        return try {
            val opened = URL(url).openConnection() as HttpURLConnection
            connection = opened
            opened.requestMethod = "GET"
            opened.connectTimeout = connectTimeoutMs
            opened.readTimeout = readTimeoutMs
            opened.instanceFollowRedirects = false
            opened.useCaches = false
            if (cookieHeader != null) {
                opened.setRequestProperty("Cookie", cookieHeader)
            }
            val code = opened.responseCode
            // 多条 Set-Cookie 必须整体按出现顺序读取：getHeaderField(String) 在
            // JDK 与 Android 上都只返回最后一条（可能正是 Max-Age=0 的 superseded）。
            val setCookieHeaders = opened.headerFields.entries
                .filter { it.key?.equals("Set-Cookie", ignoreCase = true) == true }
                .flatMap { it.value.orEmpty() }
            ProbeResponse(code = code, setCookieHeaders = setCookieHeaders)
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }

    private fun tokenProbePath(path: String, token: String): String {
        val encoded = URLEncoder.encode(token, Charsets.UTF_8.name())
        val separator = if (path.contains('?')) '&' else '?'
        return "$path${separator}token=$encoded"
    }

    private data class ProbeResponse(val code: Int, val setCookieHeaders: List<String>)

    private companion object {
        /**
         * 自上次带 Cookie 探测成功以来允许的服务端已接受兑换上限；
         * 达到后停止兑换、退回无 token 普通探测。
         */
        const val MAX_UNCONFIRMED_EXCHANGES = 2

        fun isLoopbackHost(host: String): Boolean {
            val normalized = host.removePrefix("[").removeSuffix("]")
            return normalized == "127.0.0.1" ||
                normalized == "::1" ||
                normalized.equals("localhost", ignoreCase = true)
        }
    }
}

/**
 * 健康探测的响应分类（纯函数，便于 JVM 单测固定判据）：
 * - 无 HTTP 响应（连不上/超时，`httpCode == null`）→ 不健康；
 * - 无 token 口径 → 任何 HTTP 响应（含 401/302/404/5xx）都算 webserver 存活——
 *   DSH 0.1.2-rc.1 起 webserver 启用 token 认证（dsh-host-webserver），无 token 时
 *   `/` 返回 401，若只认 200..299，DSH 会被误判「未就绪」：健康循环 120s 超时置
 *   ERROR 后退场，但真实 DSH 进程仍占着 3080，后续一切启动动作全部 EADDRINUSE
 *   （401 + EADDRINUSE 链）。
 * - 有 token 口径 → 401/403 表示"应答者不认这份 token"，即端口上的应答者不是
 *   本轮 DSH（典型为占用默认端口的另一个服务实例），判不健康；其余任何状态码
 *   照旧算存活（兼容 3xx 跳转与网关型中间层）。
 */
internal fun classifyWebUiProbe(httpCode: Int?, tokenAvailable: Boolean): Boolean = when {
    httpCode == null -> false
    !tokenAvailable -> httpCode in 200..599
    httpCode in 401..403 -> false
    else -> httpCode in 200..599
}

fun SandboxHealth.toAppResult(): AppResult<SandboxHealth> =
    if (webUiReady) AppResult.Success(this)
    else AppResult.Failure(AppError("DSH_NOT_READY", "DSH WebUI is not ready", recoverable = true))
