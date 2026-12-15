package com.myAllVideoBrowser.util

import android.content.Context
import android.content.SharedPreferences
import android.webkit.WebBackForwardList
import android.webkit.WebHistoryItem
import android.webkit.WebView
import com.myAllVideoBrowser.R
import com.myAllVideoBrowser.data.repository.HistoryRepository
import com.myAllVideoBrowser.ui.main.home.browser.webTab.QuickDownloadButton
import com.myAllVideoBrowser.ui.main.home.browser.webTab.QuickDownloadButton.Status
import com.myAllVideoBrowser.ui.main.home.browser.webTab.WebTabViewModel
import com.myAllVideoBrowser.ui.main.progress.ProgressViewModel.DownloadState
import com.myAllVideoBrowser.util.scheduler.BaseSchedulers
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.*

class WebTabLoadProgressTest {
    private val urls = (0..2).map { "https://example.test/article/$it" }
    private val view = mock(WebView::class.java)
    private val history = mock(WebBackForwardList::class.java)
    private val model = WebTabViewModel(mock(HistoryRepository::class.java), mock(BaseSchedulers::class.java))
    private val context = mock(Context::class.java)
    private val previousMode = DiagnosticSettings.mode

    @Before fun setup() {
        val preferences = mock(SharedPreferences::class.java)
        `when`(context.getSharedPreferences("diagnostic_settings", 0)).thenReturn(preferences)
        `when`(preferences.edit()).thenReturn(mock(SharedPreferences.Editor::class.java))
        DiagnosticSettings.set(context, DiagnosticSettings.Mode.OFF)
        `when`(view.copyBackForwardList()).thenReturn(history)
        `when`(history.size).thenReturn(urls.size)
        `when`(view.canGoBackOrForward(-1)).thenReturn(true)
        `when`(view.canGoBackOrForward(-2)).thenReturn(true)
        urls.forEachIndexed { index, url ->
            val item = mock(WebHistoryItem::class.java)
            `when`(item.url).thenReturn(url)
            `when`(history.getItemAtIndex(index)).thenReturn(item)
            model.pageHistory.newNavigation()
            model.pageHistory.observe(index, url, "")
        }
        show(index = 2, progress = 100)
        model.finishPage(urls.last())
    }

    @After fun cleanup() {
        DiagnosticSettings.set(context, previousMode)
    }

    private fun show(index: Int, progress: Int) {
        `when`(history.currentIndex).thenReturn(index)
        val item = history.getItemAtIndex(index)
        `when`(history.currentItem).thenReturn(item)
        `when`(view.url).thenReturn(urls[index])
        `when`(view.progress).thenReturn(progress)
    }

    @Test fun aFullyVisibleHistoryPageFinishesWithoutPageFinished() {
        assertTrue(model.navigateHistory(view, -1, "test"))
        verify(view).copyBackForwardList()
        verify(view).goBackOrForward(-1)
        verify(view, never()).loadUrl(urls[1])
        model.onStartPage(urls[1])
        assertTrue(model.isShowProgress.get())
        show(index = 1, progress = 100)
        model.onHistoryPageVisible(view, urls[1])
        assertFalse(model.isShowProgress.get())
        assertEquals(100, model.progress.get())
        model.onUpdateVisitedHistory(urls[1])
        assertFalse(model.isShowProgress.get())
    }

    @Test fun anOlderCommitCannotEndTwoQuickBackActions() {
        assertTrue(model.navigateHistory(view, -1, "test"))
        assertTrue(model.navigateHistory(view, -1, "test"))
        show(index = 1, progress = 100)
        model.onHistoryPageVisible(view, urls[1])
        assertTrue(model.isShowProgress.get())
        show(index = 0, progress = 100)
        model.onHistoryPageVisible(view, urls[0])
        assertFalse(model.isShowProgress.get())
    }

    @Test fun aSlowHistoryPageAndARefreshContinueShowingProgress() {
        assertTrue(model.navigateHistory(view, -1, "test"))
        show(index = 1, progress = 85)
        model.onHistoryPageVisible(view, urls[1])
        assertTrue(model.isShowProgress.get())
        model.onPageReload(view)
        show(index = 1, progress = 100)
        model.onHistoryPageVisible(view, urls[1])
        assertTrue(model.isShowProgress.get())
        verify(view).reload()
    }

    @Test fun aVisitMissingFromNativeHistoryLoadsTheSavedUrl() {
        model.pageHistory.detachNative()
        model.pageHistory.observe(2, urls.last(), "restored article")
        assertTrue(model.navigateHistory(view, -1, "test"))
        verify(view).loadUrl(urls[1])
        verify(view, never()).goBackOrForward(anyInt())
    }

    @Test fun quickDownloadKeepsTheKnownVideoActionWhileShowingLoadingDots() {
        val loading = QuickDownloadButton.resolve(true, false, listOf(DownloadState.READY))
        assertEquals(Status.LOADING, loading.status)
        assertEquals(R.drawable.more_horiz_24px, loading.status.icon)
        assertEquals(Status.READY, loading.action)
        assertEquals(1, loading.videoCount)
        assertEquals(Status.COMPLETED, QuickDownloadButton.resolve(true, false, listOf(DownloadState.COMPLETED)).action)
    }

    @Test fun quickDownloadDistinguishesDetectionAndAllDownloadOutcomes() {
        assertEquals(Status.DETECTING, QuickDownloadButton.resolve(false, true, emptyList()).status)
        assertEquals(Status.EMPTY, QuickDownloadButton.resolve(false, false, emptyList()).status)
        assertEquals(Status.READY, QuickDownloadButton.resolve(false, true, listOf(DownloadState.READY)).status)
        for ((state, status) in listOf(
            DownloadState.ACTIVE to Status.ACTIVE,
            DownloadState.COMPLETED to Status.COMPLETED,
            DownloadState.PAUSED to Status.PAUSED,
            DownloadState.FAILED to Status.FAILED,
        )) {
            assertEquals(status, QuickDownloadButton.resolve(false, false, listOf(state)).status)
            assertEquals(state, status.downloadState)
        }
        assertEquals(Status.READY, QuickDownloadButton.resolve(false, false,
            listOf(DownloadState.COMPLETED, DownloadState.PAUSED, DownloadState.FAILED, DownloadState.READY)).action)
        assertEquals(Status.ACTIVE, QuickDownloadButton.resolve(false, false,
            listOf(DownloadState.COMPLETED, DownloadState.ACTIVE)).status)
    }

    @Test fun aNewPageResetsBothFloatingButtons() {
        val done = QuickDownloadButton.resolve(false, false, listOf(DownloadState.COMPLETED))
        model.quickDownloadButton.set(done)
        model.pageDownloadButton.set(done)
        model.onStartPage(urls[1])
        assertEquals(QuickDownloadButton(), model.quickDownloadButton.get())
        assertEquals(QuickDownloadButton(), model.pageDownloadButton.get())
    }
}
