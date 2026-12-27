package com.dshbox.browser.runtime

import java.net.URI

/** Returns a safe address-field value when a WebView has not reported its current URL yet. */
internal fun browserAddressText(rawUrl: String?): String {
    val candidate = rawUrl?.takeIf { it.isNotBlank() } ?: "about:blank"
    val uri = runCatching { URI(candidate) }.getOrNull() ?: return "about:blank"
    val scheme = uri.scheme?.lowercase() ?: return "about:blank"
    if (scheme == "about") return if (candidate == "about:blank") candidate else "about:blank"
    if (scheme !in setOf("http", "https") || uri.host.isNullOrBlank() || uri.rawUserInfo != null) return "about:blank"
    return candidate
}

/**
 * Strips query, fragment and userinfo from a page URL for the page list payload, matching the CLI
 * page-url schema so a tab URL never leaks tokens.
 */
internal fun browserSafePageUrl(rawUrl: String, maxChars: Int = 2048): String {
    if (rawUrl == "about:blank") return rawUrl
    return runCatching {
        val uri = URI(rawUrl)
        val scheme = uri.scheme?.lowercase(java.util.Locale.ROOT) ?: return@runCatching "about:blank"
        val host = uri.host?.lowercase(java.util.Locale.ROOT) ?: return@runCatching "about:blank"
        if (scheme !in setOf("http", "https")) return@runCatching "about:blank"
        val authorityHost = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host
        val defaultPort = (scheme == "http" && uri.port == 80) || (scheme == "https" && uri.port == 443)
        val port = if (uri.port >= 0 && !defaultPort) ":${uri.port}" else ""
        "$scheme://$authorityHost$port/"
    }.getOrDefault("about:blank").take(maxChars)
}
