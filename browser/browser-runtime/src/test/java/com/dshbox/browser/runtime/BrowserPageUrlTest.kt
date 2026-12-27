package com.dshbox.browser.runtime

import org.junit.Assert.assertEquals
import org.junit.Test

class BrowserPageUrlTest {
    @Test
    fun missingOrInvalidWebViewUrlFallsBackToAboutBlank() {
        assertEquals("about:blank", browserAddressText(null))
        assertEquals("about:blank", browserAddressText(""))
        assertEquals("about:blank", browserAddressText("javascript:alert(1)"))
        assertEquals("about:blank", browserAddressText("https://user:pass@example.test/"))
    }

    @Test
    fun supportedPageUrlIsPreservedAndAboutBlankRemainsValid() {
        assertEquals("about:blank", browserAddressText("about:blank"))
        assertEquals("https://example.test/path?q=1", browserAddressText("https://example.test/path?q=1"))
    }
}

/**
 * The page list publishes a sanitized URL: the query, the fragment and the userinfo never leave
 * the device, and only the origin remains. The CLI and the plugin validate the same shape.
 */
class BrowserSafePageUrlTest {
    @Test
    fun defaultPortsAreStripped() {
        assertEquals("http://example.com/", browserSafePageUrl("http://example.com:80/path"))
        assertEquals("https://example.com/", browserSafePageUrl("https://example.com:443/path"))
    }

    @Test
    fun aNonDefaultPortIsKept() {
        assertEquals("http://example.com:8080/", browserSafePageUrl("http://example.com:8080/path"))
        assertEquals("https://example.com:8443/", browserSafePageUrl("https://example.com:8443/"))
    }

    @Test
    fun anIpv6HostKeepsItsBrackets() {
        assertEquals("http://[::1]/", browserSafePageUrl("http://[::1]/path"))
        assertEquals("http://[::1]:8080/", browserSafePageUrl("http://[::1]:8080/path"))
    }

    @Test
    fun theQueryTheFragmentAndTheUserinfoAreStripped() {
        assertEquals("https://example.com/", browserSafePageUrl("https://example.com/path?token=secret"))
        assertEquals("https://example.com/", browserSafePageUrl("https://example.com/path#fragment"))
        assertEquals(
            "https://example.com/",
            browserSafePageUrl("https://user:password@example.com/path?token=secret#fragment"),
        )
    }

    @Test
    fun aNonHttpUrlFallsBackToAboutBlank() {
        assertEquals("about:blank", browserSafePageUrl("ftp://example.com/"))
        assertEquals("about:blank", browserSafePageUrl("data:text/html,<p>x</p>"))
        assertEquals("about:blank", browserSafePageUrl("javascript:alert(1)"))
        assertEquals("about:blank", browserSafePageUrl("file:///etc/passwd"))
        assertEquals("about:blank", browserSafePageUrl(""))
        assertEquals("about:blank", browserSafePageUrl("not a url"))
    }

    @Test
    fun aboutBlankIsKept() {
        assertEquals("about:blank", browserSafePageUrl("about:blank"))
    }

    @Test
    fun aHostlessUrlFallsBackToAboutBlank() {
        assertEquals("about:blank", browserSafePageUrl("http:///path"))
    }

    @Test
    fun anOverlongUrlIsTruncated() {
        // The sanitizer keeps only the origin, so an overlong path never reaches the payload.
        val long = "https://example.com/" + "a".repeat(100)

        val result = browserSafePageUrl(long, maxChars = 12)

        assertEquals("https://exam", result)
    }

    @Test
    fun aLongOriginIsTruncatedToTheLimit() {
        val long = "https://" + "a".repeat(100) + ".com/"

        val result = browserSafePageUrl(long, maxChars = 32)

        assertEquals(32, result.length)
    }

    @Test
    fun theSchemeIsNormalizedToLowerCase() {
        assertEquals("https://example.com/", browserSafePageUrl("HTTPS://example.com/path"))
        assertEquals("http://example.com/", browserSafePageUrl("HTTP://example.com/path"))
    }

    @Test
    fun theHostIsNormalizedToLowerCase() {
        assertEquals("https://example.com/", browserSafePageUrl("https://EXAMPLE.COM/path"))
    }
}
