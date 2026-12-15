package com.myAllVideoBrowser.ui.main.home.browser

interface BrowserListener {
    fun onBrowserMenuClicked()

    fun onBrowserReloadClicked()

    fun onTabCloseClicked()

    fun onBrowserStopClicked()

    fun onShowLogsClicked()
    fun onCopyUrlClicked() {}
}
