package com.dshbox.browser.runtime

import android.util.Log

/**
 * Diagnostic logging that stays usable on a host runtime, where the platform log is absent.
 * The message carries no request payload, so a diagnostic never leaks user content.
 */
internal object BrowserDiagnostics {
    fun warn(tag: String, message: String) {
        runCatching { Log.w(tag, message) }
    }
}
