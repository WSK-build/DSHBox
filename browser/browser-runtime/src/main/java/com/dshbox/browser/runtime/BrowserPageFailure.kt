package com.dshbox.browser.runtime

/** The user-visible reasons a page operation can fail. */
internal enum class BrowserPageFailure {
    /** The tab ceiling was reached. */
    PAGE_LIMIT,

    /** The live-surface budget is exhausted and no background tab can be reclaimed. */
    CAPACITY_BUSY,

    /** The tab could not be created, restored or shown. */
    PAGE_ERROR,
}
