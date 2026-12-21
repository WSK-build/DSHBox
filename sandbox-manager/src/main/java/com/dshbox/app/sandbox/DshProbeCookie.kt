package com.dshbox.app.sandbox

/** DSH 探活用的浏览器会话 Cookie（`name=value` 原样）。 */
data class DshAuthCookie(val name: String, val value: String)

/**
 * 健康探活 Cookie 缓存：按 host:port 记住 launchToken 兑换出的浏览器会话 Cookie。
 *
 * DSH 0.3.0 起 host-authentication-token 会把每次无 Cookie 的 token 兑换持久化为
 * 一条设备凭证；由管理器持有一份并注入每个重建的健康检查器，端口不变时重启后
 * 仍可直接复用同一份 Cookie。
 */
class DshProbeCookieStore {
    private val cookies = HashMap<String, DshAuthCookie>()

    @Synchronized
    fun get(host: String, port: Int): DshAuthCookie? = cookies[key(host, port)]

    @Synchronized
    fun put(host: String, port: Int, cookie: DshAuthCookie) {
        cookies[key(host, port)] = cookie
    }

    @Synchronized
    fun clear(host: String, port: Int) {
        cookies.remove(key(host, port))
    }

    private fun key(host: String, port: Int): String = "$host:$port"
}

/** DSH 生成的 Cookie 名精确格式：`dsh-auth-` 加无填充 base64url 的 SHA-256（43 字符）。 */
private val DSH_AUTH_COOKIE_NAME = Regex("^dsh-auth-[A-Za-z0-9_-]{43}$")

/** DSH 会话 Cookie 值只含 `v1.<payload>.<signature>` 这类 base64url 字符，排除头注入。 */
private val DSH_AUTH_COOKIE_VALUE = Regex("^[A-Za-z0-9._-]{1,4096}$")

/**
 * 从响应头中挑选可用的 DSH 会话 Cookie。
 *
 * 兑换响应可能带多条 `Set-Cookie`：minted 在前，同名的 superseded（`Max-Age=0`、
 * 空值）在后；这里按出现顺序取第一条有效且未立即过期的 DSH 会话 Cookie。
 */
internal fun parseDshAuthCookie(setCookieHeaders: List<String>): DshAuthCookie? {
    for (header in setCookieHeaders) {
        val attributes = header.split(';')
        val pair = attributes.first().trim()
        val separator = pair.indexOf('=')
        if (separator <= 0) continue
        val name = pair.substring(0, separator).trim()
        val value = pair.substring(separator + 1).trim()
        if (!DSH_AUTH_COOKIE_NAME.matches(name) || !DSH_AUTH_COOKIE_VALUE.matches(value)) continue
        if (isImmediatelyExpired(attributes.drop(1))) continue
        return DshAuthCookie(name, value)
    }
    return null
}

private fun isImmediatelyExpired(attributes: List<String>): Boolean = attributes.any { attribute ->
    val trimmed = attribute.trim()
    if (!trimmed.startsWith("Max-Age=", ignoreCase = true)) return@any false
    val seconds = trimmed.substringAfter('=').trim().toLongOrNull()
    seconds != null && seconds <= 0
}
