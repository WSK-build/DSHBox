package com.dshbox.app.sandbox

import com.dshbox.app.common.AppError
import com.dshbox.app.common.AppResult
import com.dshbox.app.common.Constants
import kotlinx.coroutines.Dispatchers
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
 * 探活 Cookie 缓存（修复 .credentials.yaml 无限膨胀）：DSH 的 `/?token=<launchToken>`
 * 是“用启动令牌换浏览器 Cookie”的登录交换入口——**不带 Cookie 的每次请求都会换发
 * 一个新 nonce 的会话 Cookie**，并在 DSH 的凭证账本里新增一条
 * `host-authentication-token/device-credentials-*` 绑定；健康循环每 2~3 秒探测一次，
 * 几千次探测后单条 YAML 记录涨到 MB 级，DSH 启动时解析该 YAML 会把主线程卡死
 * （表现为“DSH 启动失败 / 运行环境异常”）。因此本检查器只在**首次**探测时走
 * `/?token=` 交换并缓存响应里的会话 Cookie；之后的探测只带该 Cookie 请求 [path]，
 * 由 DSH 按续期/已登录路径直接返回页面，不再新增凭证绑定。Cookie 失效（401/403）
 * 或 token 轮换时自动回退到一次 token 交换重新取 Cookie。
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
     * 仅供“占用者甄别”探活使用；token 一旦轮换，下一次探测取现值。
     */
    private val tokenProvider: (() -> String?)? = null,
) : SandboxHealthChecker {

    /** 是否启用带 token 的探活规则（最小暴露，仅测试用于固定检查器接线）。 */
    internal val usesTokenProbe: Boolean get() = tokenProvider != null

    /** 探活会话 Cookie 缓存（仅内存，实例随本轮启动/端口重建）。 */
    private val probeCookieLock = Any()
    private var probeCookie: String? = null
    private var probeCookieToken: String? = null

    override suspend fun check(): SandboxHealth = withContext(Dispatchers.IO) {
        val portOpen = isPortOpen(host, port, connectTimeoutMs)
        val httpAlive = if (portOpen) httpProbe() else false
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
        if (token == null) {
            // 无 token 口径：沿用原规则，任何 HTTP 响应都算 webserver 存活。
            val response = request(path = path, cookie = null)
            return classifyWebUiProbe(httpCode = response.code, tokenAvailable = false)
        }

        // 已有本轮 token 交换得到的会话 Cookie：直接带 Cookie 访问首页。
        // DSH 对已登录浏览器不再走换发流程（不写凭证账本），只是返回页面。
        val cachedCookie = cookieForToken(token)
        if (cachedCookie != null) {
            val cookieResponse = request(path = path, cookie = cachedCookie)
            val cookieCode = cookieResponse.code
            if (cookieCode == null) return false // 无响应：本轮直接判不健康，不再重复请求
            if (cookieCode !in 401..403) {
                rememberProbeCookie(token, extractProbeCookie(cookieResponse.setCookies))
                return classifyWebUiProbe(httpCode = cookieCode, tokenAvailable = true)
            }
            // Cookie 失效（如 DSH 重置了登录账本）：清掉后回退一次 token 交换。
            forgetProbeCookie(token)
        }

        // 首次（或 Cookie 失效后的回退）：走 `/?token=<值>` 交换会话 Cookie。
        // 与 WebView 首载 `/?token=<值>` 使用同一规则：本应用的 DSH 返回 2xx/3xx，
        // 不识别该 token 的占用者返回 401/403。响应里的 Set-Cookie 只缓存下来
        // 供后续探活复用，避免每次探活都换发新 Cookie、新增一条凭证绑定。
        val exchangeResponse = request(
            path = tokenProbePath(path, token),
            cookie = null,
        )
        rememberProbeCookie(token, extractProbeCookie(exchangeResponse.setCookies))
        return classifyWebUiProbe(
            httpCode = exchangeResponse.code,
            tokenAvailable = true,
        )
    }

    private data class ProbeResponse(
        val code: Int?,
        val setCookies: List<String>,
    )

    private fun request(path: String, cookie: String?): ProbeResponse =
        try {
            val connection = URL("http://$host:$port$path").openConnection() as HttpURLConnection
            try {
                connection.requestMethod = "GET"
                connection.connectTimeout = connectTimeoutMs
                connection.readTimeout = readTimeoutMs
                connection.instanceFollowRedirects = false
                if (cookie != null) connection.setRequestProperty("Cookie", cookie)
                val code = connection.responseCode
                ProbeResponse(code, setCookiesOf(connection))
            } finally {
                connection.disconnect()
            }
        } catch (_: Exception) {
            ProbeResponse(code = null, setCookies = emptyList())
        }

    private fun setCookiesOf(connection: HttpURLConnection): List<String> {
        val headers = connection.headerFields ?: return emptyList()
        val values = ArrayList<String>(1)
        for ((name, headerValues) in headers) {
            if (name == null || !name.equals("Set-Cookie", ignoreCase = true)) continue
            if (headerValues == null) continue
            for (value in headerValues) {
                if (value != null) values += value
            }
        }
        return values
    }

    private fun cookieForToken(token: String): String? = synchronized(probeCookieLock) {
        if (probeCookieToken == token) probeCookie else null
    }

    private fun rememberProbeCookie(token: String, cookie: String?) {
        if (cookie == null) return
        synchronized(probeCookieLock) {
            probeCookie = cookie
            probeCookieToken = token
        }
    }

    private fun forgetProbeCookie(token: String) {
        synchronized(probeCookieLock) {
            if (probeCookieToken == token) probeCookie = null
        }
    }

    private fun tokenProbePath(path: String, token: String): String {
        val encoded = URLEncoder.encode(token, Charsets.UTF_8.name())
        val separator = if (path.contains('?')) '&' else '?'
        return "$path${separator}token=$encoded"
    }
}

/**
 * 从响应 `Set-Cookie` 头里取第一条可用的 `name=value` 对，用于探活 Cookie 复用。
 * 跳过删除型 Cookie（空值/`Max-Age=0`）与非法条目；取不到时返回 null。
 */
internal fun extractProbeCookie(setCookieHeaders: List<String>?): String? {
    for (raw in setCookieHeaders.orEmpty()) {
        val header = raw.trim()
        if (header.isEmpty()) continue
        // 删除 Cookie（浏览器注销用）不能作为会话凭证缓存。
        if (Regex("(?i)(^|;)\\s*max-age\\s*=\\s*0\\s*(;|$)").containsMatchIn(header)) continue
        val pair = header.substringBefore(';').trim()
        val eq = pair.indexOf('=')
        if (eq <= 0 || eq == pair.length - 1) continue
        val name = pair.substring(0, eq).trim()
        val value = pair.substring(eq + 1).trim()
        if (name.isEmpty() || value.isEmpty()) continue
        return "$name=$value"
    }
    return null
}

/**
 * 健康探测的响应分类（纯函数，便于 JVM 单测固定判据）：
 * - 无 HTTP 响应（连不上/超时，`httpCode == null`）→ 不健康；
 * - 无 token 口径 → 任何 HTTP 响应（含 401/302/404/5xx）都算 webserver 存活——
 *   DSH 0.1.2-rc.1 起 webserver 启用 token 认证（dsh-host-webserver），无 token 时
 *   `/` 返回 401，若只认 200..299，DSH 会被误判「未就绪」：健康循环 120s 超时置
 *   ERROR 后退场，但真实 DSH 进程仍占着 3080，后续一切启动动作全部 EADDRINUSE
 *   （401 + EADDRINUSE 链）。
 * - 有 token 口径 → 401/403 表示"应答者不认这份 token"（或缓存的会话 Cookie 已失效），
 *   即端口上的应答者不是本轮 DSH（典型为占用默认端口的另一个服务实例），判不健康；
 *   其余任何状态码照旧算存活（兼容 3xx 跳转与网关型中间层）。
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
