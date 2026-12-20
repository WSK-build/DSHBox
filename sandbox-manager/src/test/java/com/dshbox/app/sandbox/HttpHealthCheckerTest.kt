package com.dshbox.app.sandbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HttpHealthCheckerTest {

    @Test
    fun extractProbeCookieKeepsNameValueOnly() {
        val header = "dsh_auth_abc=xyz123; Max-Age=2592000; Path=/; Expires=Wed, 21 Jan 2027 00:00:00 GMT; HttpOnly; SameSite=Strict"
        assertEquals("dsh_auth_abc=xyz123", extractProbeCookie(listOf(header)))
    }

    @Test
    fun extractProbeCookieSkipsDeletionCookies() {
        val expired = "old_auth=; Max-Age=0; Path=/; Expires=Thu, 01 Jan 1970 00:00:00 GMT"
        val valid = "new_auth=tokenValue; Path=/; HttpOnly"
        assertEquals("new_auth=tokenValue", extractProbeCookie(listOf(expired, valid)))
        assertNull(extractProbeCookie(listOf(expired)))
    }

    @Test
    fun extractProbeCookieHandlesMissingHeaders() {
        assertNull(extractProbeCookie(null))
        assertNull(extractProbeCookie(emptyList()))
        assertNull(extractProbeCookie(listOf("", "garbage", "=value", "name=")))
    }

    @Test
    fun classifyWebUiProbeMatchesTokenOccupantRule() {
        assertTrue(classifyWebUiProbe(303, tokenAvailable = true))
        assertTrue(classifyWebUiProbe(200, tokenAvailable = true))
        assertFalse(classifyWebUiProbe(401, tokenAvailable = true))
        assertFalse(classifyWebUiProbe(403, tokenAvailable = true))
        assertFalse(classifyWebUiProbe(null, tokenAvailable = true))
        assertTrue(classifyWebUiProbe(401, tokenAvailable = false))
    }
}
