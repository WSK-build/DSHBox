package com.dshbox.browser.runtime

import android.app.ActivityManager
import android.content.Context

/**
 * Resolves the live-WebView ceiling of the device. The gateway and the activity both read the
 * same value, so the two layers never disagree about how many surfaces may stay alive.
 */
internal object BrowserLiveCapacity {
    fun forContext(context: Context): Int {
        val appContext = context.applicationContext ?: context
        val memoryClass = runCatching {
            appContext.getSystemService(ActivityManager::class.java)?.memoryClass
        }.getOrNull() ?: 0
        return BrowserPageCapacity.liveCapacityForMemoryClass(memoryClass)
    }
}
