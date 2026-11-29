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
     * 仅供"占用者甄别"探活使用；token 一旦轮换，下一次探测取现值。
     */
    private val tokenProvider: (() -> String?)? = null,
) : SandboxHealthChecker {

    /** 是否启用带 token 的探活规则（最小暴露，仅测试用于固定检查器接线）。 */
    internal val usesTokenProbe: Boolean get() = tokenProvider != null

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

    private fun httpProbe(): Boolean =
        try {
            val token = tokenProvider?.invoke()?.takeIf { it.isNotBlank() }
            val probeUrl = if (token == null) {
                "http://$host:$port$path"
            } else {
                // 与 WebView 首载 `/?token=<值>` 使用同一规则：本应用的 DSH 返回 2xx/3xx，
                // 不识别该 token 的占用者返回 401/403。
                "http://$host:$port${tokenProbePath(path, token)}"
            }
            val connection = URL(probeUrl).openConnection() as HttpURLConnection
            connection.requestMethod = "GET"
            connection.connectTimeout = connectTimeoutMs
            connection.readTimeout = readTimeoutMs
            connection.instanceFollowRedirects = false
            val code = connection.responseCode
            connection.disconnect()
            classifyWebUiProbe(
                httpCode = code,
                tokenAvailable = token != null,
            )
        } catch (_: Exception) {
            false
        }

    private fun tokenProbePath(path: String, token: String): String {
        val encoded = URLEncoder.encode(token, Charsets.UTF_8.name())
        val separator = if (path.contains('?')) '&' else '?'
        return "$path${separator}token=$encoded"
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
