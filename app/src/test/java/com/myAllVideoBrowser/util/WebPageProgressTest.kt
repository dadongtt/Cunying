package com.myAllVideoBrowser.util

import com.myAllVideoBrowser.data.repository.HistoryRepository
import com.myAllVideoBrowser.ui.main.home.browser.webTab.WebTabViewModel
import com.myAllVideoBrowser.util.scheduler.BaseSchedulers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock

class WebPageProgressTest {
    private val page = WebTabViewModel(mock(HistoryRepository::class.java), mock(BaseSchedulers::class.java))

    @Test fun newPageResetsThePreviousProgress() {
        page.onStartPage("https://example.org/previous")
        page.updateWebProgress(80)

        page.onStartPage("https://example.org/next")

        assertTrue(page.isShowProgress.get())
        assertEquals(0, page.progress.get())
    }

    @Test fun completionHidesTheBarAndIgnoresLateUpdates() {
        page.startLoading()
        page.updateWebProgress(100)
        page.updateWebProgress(80)

        assertFalse(page.isShowProgress.get())
        assertEquals(100, page.progress.get())
    }

    @Test fun stoppingKeepsTheBarClosedUntilTheNextNavigation() {
        page.startLoading()
        page.updateWebProgress(30)
        page.onPageStop(null)
        page.updateWebProgress(35)

        assertFalse(page.isShowProgress.get())
        assertEquals(30, page.progress.get())
        page.startLoading()
        page.updateWebProgress(12)
        assertTrue(page.isShowProgress.get())
        assertEquals(12, page.progress.get())
    }
}
