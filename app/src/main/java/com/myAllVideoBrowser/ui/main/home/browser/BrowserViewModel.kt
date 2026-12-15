package com.myAllVideoBrowser.ui.main.home.browser

import androidx.databinding.*
import androidx.lifecycle.MutableLiveData
import com.myAllVideoBrowser.data.local.room.entity.VideoInfo
import com.myAllVideoBrowser.ui.main.base.BaseViewModel
import com.myAllVideoBrowser.ui.main.home.browser.webTab.WebTab
import com.myAllVideoBrowser.util.SingleLiveEvent
import com.myAllVideoBrowser.ui.main.settings.SettingsViewModel
import javax.inject.Inject

//@OpenForTesting
class BrowserViewModel @Inject constructor(private val preferences: com.myAllVideoBrowser.util.SharedPrefHelper) : BaseViewModel() {
    private var sessionLoaded = false
    var lastStableTabId = "home"
    val homeHistory = com.myAllVideoBrowser.util.HomePageHistory()
    val visitLinks = com.myAllVideoBrowser.util.TabVisitLinks()
    val previewOrder = com.myAllVideoBrowser.util.WindowPreviewOrder()

    fun saveSession() {
        val pages = tabs.get().orEmpty().filterNot { it.refreshToken != null }.map { tab ->
            val view = tab.getWebView()
            val saved = tab.restoredPosition
            if (view != null) tab.pageHistory.remember(view.copyBackForwardList().currentIndex, view.url, view.scrollX, view.scrollY)
            val current = tab.pageHistory.current
            com.myAllVideoBrowser.util.BrowserSession.Page(tab.id,
                if (tab.isHome()) com.myAllVideoBrowser.util.BrowserSession.START_URL else current?.url ?: view?.url ?: tab.getUrl(),
                current?.title ?: view?.title ?: tab.getTitle(), current?.x ?: view?.scrollX ?: saved?.x ?: 0,
                current?.y ?: view?.scrollY ?: saved?.y ?: 0, tab.pageHistory.snapshot(), tab.pageHistory.snapshotIndex(),
                tab.homeVisible, tab.homeBackEnabled)
        }
        val selected = tabs.get()?.getOrNull(currentTab.get())
        val active = (if (selected?.refreshToken != null) lastStableTabId else selected?.id)
            ?.takeIf { id -> pages.any { it.id == id } } ?: pages.firstOrNull()?.id ?: "home"
        previewOrder.used(active, pages.map { it.id })
        preferences.saveBrowserSession(com.myAllVideoBrowser.util.BrowserSession(pages, active,
            visitLinks.parentSnapshot(), visitLinks.forwardSnapshot(), homeHistory.anchor,
            previewOrder = previewOrder.snapshot(pages.map { it.id })))
    }

    companion object {
        const val SEARCH_URL = "https://duckduckgo.com/?t=ffab&q=%s"

        var instance: BrowserViewModel? = null
    }

    var settingsModel: SettingsViewModel? = null

    val openPageEvent = SingleLiveEvent<WebTab>()

    val closePageEvent = SingleLiveEvent<WebTab>()

    val selectWebTabEvent = SingleLiveEvent<WebTab>()

    val updateWebTabEvent = SingleLiveEvent<WebTab>()

    val workerM3u8MpdEvent = MutableLiveData<DownloadButtonState>()

    val progress = ObservableInt(0)

    val tabs = ObservableField(listOf(WebTab.HOME_TAB))

    val currentTab = ObservableInt(0)

    override fun start() {
        if (!sessionLoaded) {
            sessionLoaded = true
            if (preferences.restoreBrowserSession() && tabs.get().orEmpty().size == 1) {
                val session = preferences.loadBrowserSession()
                val restored = session.pages.map { page -> if (page.id == "home") WebTab.HOME_TAB else WebTab(page.url, page.title, id = page.id,
                    pageHistory = com.myAllVideoBrowser.util.PageVisitHistory(page.visits.orEmpty().ifEmpty {
                        listOf(com.myAllVideoBrowser.util.PageVisitHistory.Saved(page.url, page.title, page.x, page.y))
                    }, page.currentVisit)).apply {
                    restoredPosition = com.myAllVideoBrowser.util.VisitedPagePositions.Position(page.x, page.y)
                    homeVisible = page.homeVisible
                    homeBackEnabled = page.homeBackEnabled
                } }
                val windows = WindowTabs.withFallback(restored)
                val ids = windows.map { it.id }.toSet()
                previewOrder.restore(session.previewOrder, windows.map { it.id })
                visitLinks.restore(session.parents, session.forwards, ids)
                session.homeAnchor?.let { homeHistory.enter(it.tabId, it.index, it.url) }
                tabs.set(windows)
                currentTab.set(tabs.get().orEmpty().indexOfFirst { it.id == session.selectedId }.coerceAtLeast(0))
            }
        }
        instance = this
    }

    override fun stop() {
        instance = null
    }
}

abstract class DownloadButtonState

class DownloadButtonStateLoading : DownloadButtonState()

class DownloadButtonStateCanDownload(val info: VideoInfo?) : DownloadButtonState()
class DownloadButtonStateCanNotDownload : DownloadButtonState()
