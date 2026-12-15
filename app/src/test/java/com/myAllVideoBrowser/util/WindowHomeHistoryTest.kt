package com.myAllVideoBrowser.util

import com.google.gson.Gson
import com.myAllVideoBrowser.ui.main.home.browser.webTab.WebTab
import org.junit.Assert.*
import org.junit.Test

class WindowHomeHistoryTest {
    @Test fun bookmarkConsumesTheLegacyHomeWithoutGivingAWebsiteItsReservedIdentity() {
        val requested = WebTab("https://site.test/a", "a")
        val pages = listOf(WebTab.HOME_TAB)
        val destination = com.myAllVideoBrowser.ui.main.home.browser.WindowTabs.openBookmark(pages.single(), requested)
        val updated = pages.map { if (it.id == "home") destination else it }
        assertEquals(1, updated.size)
        assertEquals("https://site.test/a", updated.single().getUrl())
        assertNotEquals("home", updated.single().id)
    }

    @Test fun bookmarkUsesTheSameIdentityAsAnExplicitNewHomeWindow() {
        val home = WebTab(BrowserSession.START_URL, "主页", id = "new-window")
        val destination = com.myAllVideoBrowser.ui.main.home.browser.WindowTabs.openBookmark(home, WebTab("https://site.test/a", "a"))
        assertEquals("new-window", destination.id)
        assertFalse(destination.showsHome())
    }

    @Test fun bookmarkFromHomeRetainsTheExistingPageAndQueuesItsNewNavigation() {
        val page = WebTab("https://site.test/a", "a", id = "kept")
        page.pageHistory.observe(0, page.getUrl(), "a")
        page.pageHistory.remember(0, page.getUrl(), 0, 1600)
        page.showHome(true)
        val destination = com.myAllVideoBrowser.ui.main.home.browser.WindowTabs.openBookmark(page, WebTab("https://site.test/b", "b"))
        assertSame(page, destination)
        assertFalse(page.homeVisible)
        assertEquals("https://site.test/b", page.pendingNavigation)
        assertEquals(1600, page.pageHistory.current?.y)
        assertEquals("https://site.test/a", page.pageHistory.current?.url)
    }

    @Test fun homeDisplayKeepsTheSameWindowAndAllReadingHistory() {
        val page = WebTab("https://site.test/a", "a", id = "kept")
        page.pageHistory.observe(0, "https://site.test/a", "a")
        page.pageHistory.observe(1, "https://site.test/b", "b")
        page.pageHistory.remember(1, "https://site.test/b", 0, 1600)
        page.showHome(allowBack = true)
        assertTrue(page.showsHome())
        assertTrue(page.homeBackEnabled)
        assertEquals("kept", page.id)
        page.resumePage()
        assertFalse(page.showsHome())
        assertTrue(page.pageHistory.canBack)
        assertEquals(1600, page.pageHistory.current?.y)
        assertEquals("https://site.test/a", page.pageHistory.request(-1)?.url)
    }

    @Test fun homeReachedByBackStopsBackButRetainsItsForwardPage() {
        val page = WebTab("https://site.test/a", "a")
        page.pageHistory.observe(0, page.getUrl(), "a")
        page.showHome(allowBack = false)
        assertTrue(page.homeVisible)
        assertFalse(page.homeBackEnabled)
        page.resumePage()
        assertEquals("https://site.test/a", page.pageHistory.current?.url)
        assertFalse(page.pageHistory.canBack)
    }

    @Test fun returningFromAnArticleCanCrossHomeToTheOldArticleAndForwardAgain() {
        val olderDirectory = "https://old.test/directory"
        val olderArticle = "https://old.test/article/7"
        val bookmark = "https://entry.test/directory"
        val directory = "https://mirror.test/directory"
        val article = "https://mirror.test/article/8"
        val history = PageVisitHistory(listOf(
            PageVisitHistory.Saved(olderDirectory),
            PageVisitHistory.Saved(olderArticle, y = 800),
        ), selected = 1)
        history.observe(0, olderArticle, "Restored article")
        val page = WebTab(olderArticle, "Restored article", pageHistory = history)
        page.showHome(allowBack = true)
        com.myAllVideoBrowser.ui.main.home.browser.WindowTabs.openBookmark(page, WebTab(bookmark, "Directory"))
        history.newNavigation(homeBookmarkUrl = page.pendingNavigation)
        history.observe(1, directory, "Directory", bookmark)
        repeat(2) {
            history.reloadCurrentPosition()
            history.observe(1, directory, "Refreshed directory", isReload = true)
        }
        history.newNavigation()
        history.observe(2, article, "New article")

        assertEquals(PageVisitHistory.Target(directory, 1), history.request(-1))
        history.observe(1, directory, "Directory")
        assertFalse(history.canBack)
        assertFalse(history.canRecoverNativeBack(listOf(olderArticle, directory, article), 1, bookmark))
        assertNull(history.requestNativeNeighbor(-1, 1, directory, olderArticle))
        assertNull(history.request(-1))
        assertTrue(history.hasPageBeforeHome)
        assertEquals(PageVisitHistory.Target(olderArticle, 0), history.request(-1, fromHome = true))
        history.observe(0, olderArticle, "Restored article")
        assertEquals(800, history.positionForRestore(olderArticle)?.y)
        assertTrue(history.hasHomeBeforeForwardPage)
        assertNull(history.requestNativeNeighbor(1, 0, olderArticle, directory))
        assertEquals(PageVisitHistory.Target(directory, 1), history.request(1, fromHome = true))
        history.observe(1, directory, "Directory")
        assertEquals(PageVisitHistory.Target(article, 2), history.request(1))
    }

    @Test fun theHomeBoundarySurvivesSessionRestoreAndUrlReplacement() {
        val olderArticle = "https://old.test/article/7"
        val directory = "https://mirror.test/directory"
        val replacement = "https://mirror.test/directory?view=grid"
        val history = PageVisitHistory()
        history.observe(0, olderArticle, "Old article")
        history.newNavigation(homeBookmarkUrl = directory)
        history.observe(1, directory, "Directory")
        history.observe(1, replacement, "Replacement directory")
        val session = BrowserSession(listOf(BrowserSession.Page("tab", replacement, "Directory", 0, 0,
            history.snapshot(), history.snapshotIndex())), "tab")
        val saved = BrowserSession.decode(Gson().toJson(session)).pages.single()
        val restored = PageVisitHistory(saved.visits, saved.currentVisit)
        val native = listOf(olderArticle, replacement)
        restored.bindNativeHistory(native.size, 1) { native[it] }
        restored.observe(1, replacement, "Directory")
        assertTrue(restored.startsAtHome)
        assertFalse(restored.canRecoverNativeBack(listOf(olderArticle, replacement), 1))
        assertNull(restored.request(-1))
        assertEquals(PageVisitHistory.Target(olderArticle, 0), restored.request(-1, fromHome = true))
    }

    @Test fun openingAnotherBookmarkFromHomeReplacesTheForwardBranch() {
        val old = "https://site.test/old"
        val directory = "https://site.test/directory"
        val next = "https://site.test/new"
        val page = WebTab(old, "Old")
        val history = page.pageHistory
        history.observe(0, old, "Old")
        history.newNavigation(homeBookmarkUrl = directory)
        history.observe(1, directory, "Directory")
        page.showHome(allowBack = false)
        com.myAllVideoBrowser.ui.main.home.browser.WindowTabs.openBookmark(page, WebTab(next, "New"))
        history.newNavigation(homeBookmarkUrl = next)
        history.observe(2, next, "New")
        assertEquals(listOf(old, next), history.snapshot().map { it.url })
        assertEquals(PageVisitHistory.Target(old, 0), history.request(-1, fromHome = true))
    }

    @Test fun homeDisplayAndPreviewOrderSurviveSessionSerialization() {
        val original = BrowserSession(listOf(BrowserSession.Page("a", "https://site.test/a", "a", 0, 1700,
            listOf(PageVisitHistory.Saved("https://site.test/a", "a", 0, 1700)), 0, true, false)), "a",
            previewOrder = listOf("gone", "a"))
        val decoded = BrowserSession.decode(Gson().toJson(original))
        assertTrue(decoded.pages.single().homeVisible)
        assertFalse(decoded.pages.single().homeBackEnabled)
        assertEquals(1700, decoded.pages.single().visits.single().y)
        assertEquals(listOf("a"), decoded.previewOrder)
    }
}
