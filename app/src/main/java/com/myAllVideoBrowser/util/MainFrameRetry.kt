package com.myAllVideoBrowser.util

/** Only one retry of a failed GET navigation; never replay form submissions. */
class MainFrameRetry {
    private var currentUrl = ""
    private var retried = false
    private var retryLoaded = false
    fun start(url: String) {
        if (url != currentUrl) { retried = false; retryLoaded = false }
        else if (retried) retryLoaded = true
        currentUrl = url
    }
    fun reset() { currentUrl = ""; retried = false; retryLoaded = false }
    fun success(url: String) { if (url == currentUrl) { retried = false; retryLoaded = false } }
    fun didRetry(url: String) = url == currentUrl && retried && retryLoaded
    fun allow(url: String, method: String, mainFrame: Boolean, description: String): Boolean {
        if (!mainFrame || !method.equals("GET", true) || url != currentUrl || retried ||
            !description.contains("ERR_CONNECTION_RESET", true)) return false
        retried = true
        return true
    }
}
