package com.myAllVideoBrowser.ui.main.home.browser

import com.myAllVideoBrowser.ui.main.home.browser.webTab.WebTab

/** Window identity policies. Retained WebTabs keep their WebView, visits and reading positions. */
object WindowTabs {
    data class Result(val pages: List<WebTab>, val selected: Int, val removed: List<WebTab>)

    fun withFallback(pages: List<WebTab>): List<WebTab> = pages.ifEmpty { listOf(WebTab.HOME_TAB) }

    fun find(pages: List<WebTab>, id: String?, legacyIndex: Int): WebTab? =
        if (id == null) pages.getOrNull(legacyIndex) else pages.firstOrNull { it.id == id }

    fun close(pages: List<WebTab>, selectedId: String?, closingId: String): Result {
        val closing = pages.indexOfFirst { it.id == closingId }
        val removed = pages.filter { it.id == closingId }
        val remaining = withFallback(pages.filterNot { it.id == closingId })
        val selected = remaining.indexOfFirst { it.id == selectedId }.takeIf { it >= 0 }
            ?: (closing - 1).coerceIn(0, remaining.lastIndex)
        return Result(remaining, selected, removed)
    }

    fun closeOthers(pages: List<WebTab>, selectedId: String?): Result {
        val current = pages.firstOrNull { it.id == selectedId } ?: pages.firstOrNull()
        return Result(withFallback(listOfNotNull(current)), 0, pages.filter { it !== current })
    }

    fun closeAll(pages: List<WebTab>): Result = Result(
        listOf(WebTab(com.myAllVideoBrowser.util.BrowserSession.START_URL, "主页")), 0, pages.toList()
    )

    fun openBookmark(current: WebTab, requested: WebTab): WebTab {
        if (current.isHome() || current.isStartPage()) {
            // The legacy home identity is reserved for the local home, never a website.
            if (!current.isHome()) requested.id = current.id
            return requested
        }
        val url = requested.getUrl()
        if (current.homeVisible && !current.homeBackEnabled) current.pageHistory.replaceForwardFromHome(url)
        current.pendingNavigation = url
        current.resumePage()
        return current
    }
}
