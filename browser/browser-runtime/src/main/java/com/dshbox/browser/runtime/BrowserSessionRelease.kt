package com.dshbox.browser.runtime

import com.dshbox.browser.api.BrowserCloseReason

/**
 * Ends a session together with the window that adopted it.
 *
 * A window that the user closes explicitly must not leave the session behind: the session is
 * closed and dropped from the registries, so a later command starts a fresh session instead of
 * addressing the closed one. The session's own rendering override ends with it, so the next
 * session starts from the user's own settings again.
 */
internal object BrowserSessionRelease {
    /**
     * Closes the session and clears the registries that point at it. The session UI host is
     * detached first, so the close does not re-enter the window that asked for it.
     */
    fun end(gateway: BrowserSessionGateway, reason: BrowserCloseReason) {
        runCatching { gateway.setUiHost(null) }
        runCatching { gateway.close(reason) }
        BrowserSessionGatewayRegistry.clear(gateway)
        BrowserSessionHostRegistry.clear(gateway.host)
    }
}
