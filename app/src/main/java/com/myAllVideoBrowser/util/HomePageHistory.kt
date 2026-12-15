package com.myAllVideoBrowser.util

/** The bookmark home is a navigation stop without loading a URL into the page's WebView. */
class HomePageHistory {
    data class Anchor(val tabId: String, val index: Int, val url: String)
    var anchor: Anchor? = null
        private set
    fun enter(tabId: String, index: Int, url: String) { anchor = Anchor(tabId, index, url) }
    fun clear() { anchor = null }
    fun canReturnHome(tabId: String, index: Int, url: String, hasNativeForward: Boolean): Boolean =
        anchor?.let { it.tabId == tabId && it.index == index && it.url == url && !hasNativeForward } == true
    fun validate(tabId: String, currentIndex: Int, anchorUrl: String?) {
        val old = anchor ?: return
        if (old.tabId == tabId && (currentIndex > old.index || anchorUrl != old.url)) clear()
    }
}
