package com.dshbox.browser.runtime

import android.graphics.Bitmap
import com.dshbox.browser.api.BrowserOperationToken
import com.dshbox.browser.api.BrowserTaskPageIdentity
import org.json.JSONObject

/**
 * Execution callbacks that genuinely need a visible Browser window or user input. The mounted
 * activity registers one so the background session can reconnect to the full, existing handlers
 * (upload activate/submit/chooser, page UI, visual input) without duplicating them. When no host
 * is mounted these operations must fail closed with an explicit "requires visible UI" code rather
 * than starting the activity or faking success.
 */
internal interface BrowserSessionUiHost {
    /** Ends the window after its session-owned surfaces have been disposed. */
    fun onSessionClosed(reason: com.dshbox.browser.api.BrowserCloseReason)

    /** True while a user control-transfer confirmation is pending: mutating tools must pause. */
    val controlTransferPending: Boolean

    /** Notes AI tool activity for the on-screen indicator while a window is mounted. */
    fun onAiToolActivity()

    /** Installs the mounted window's page callbacks on a surface (keeps app-context creation). */
    fun installMountedCallbacks(view: android.webkit.WebView)

    /**
     * Shows a tab in the foreground and synchronizes the window UI with it: the host surface is
     * moved first, then the container, the pause/resume cycle, the address bar, the navigation
     * buttons, the advanced controller and the action gate. False when the window refuses the
     * switch, e.g. while a capture still owns the surface.
     *
     * [restoredUrl] carries the last committed URL of a restored tab; its fresh surface has no
     * committed document, so the address bar and the document identity must use the real URL.
     */
    fun activatePage(pageId: String, restoredUrl: String? = null): Boolean = false

    /**
     * Releases a page surface the session reclaimed. The window must drop its own page-level
     * state for that surface without ending the session. False when the host cannot handle it.
     */
    fun releasePageSurface(view: android.webkit.WebView, pageId: String): Boolean = false

    /** Reports a page-set failure to the user with a localized message resource. */
    fun onPageFailure(messageRes: Int) {}

    /** Refreshes window chrome that mirrors the tab count after a session-side page change. */
    fun onPagesChanged() {}

    /** Full page command handling when a window is mounted; null if the host cannot serve it. */
    fun executePage(action: String, args: JSONObject): BrowserPageCommandResult?

    /** Full `browser_file` handling when a window is mounted; false if not served. */
    fun executeFile(
        action: String,
        args: JSONObject,
        deadlineElapsedMillis: Long,
        authorized: () -> Boolean,
        callback: (JSONObject) -> Unit,
    ): Boolean

    /** Full `browser_upload` handling when a window is mounted; false if not served. */
    fun executeUpload(
        request: BrowserCommandRequest,
        identity: BrowserTaskPageIdentity,
        token: BrowserOperationToken,
        authorized: () -> Boolean,
        callback: (JSONObject) -> Unit,
    ): Boolean

    /** Full advanced debug/network handling when a window is mounted; false if not served. */
    fun executeAdvanced(
        family: String,
        args: JSONObject,
        deadlineElapsedMillis: Long,
        authorized: () -> Boolean,
        callback: (JSONObject) -> Unit,
    ): Boolean

    /** Human-visible screenshot capture when a window is mounted; false if not served. */
    fun capture(deadlineElapsedMillis: Long, callback: (Bitmap?, String) -> Unit): Boolean

    /**
     * The session's rendering policy changed. A mounted window drops the state that depends on
     * the old layout, e.g. an open element picker.
     */
    fun onRenderingPolicyChanged() {}
}
