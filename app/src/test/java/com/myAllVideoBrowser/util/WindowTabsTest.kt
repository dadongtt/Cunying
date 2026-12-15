package com.myAllVideoBrowser.util

import com.myAllVideoBrowser.ui.main.home.browser.WindowTabs
import com.myAllVideoBrowser.ui.main.home.browser.webTab.WebTab
import org.junit.Assert.*
import org.junit.Test

class WindowTabsTest {
    private fun page(id: String) = WebTab("https://site.test/$id", id, id = id)

    @Test fun homeClosesWhileOtherWindowsAndTheirPositionsSurvive() {
        val a = page("a"); val b = page("b")
        a.visitedPositions.remember(0, a.getUrl(), 0, 1800)
        val result = WindowTabs.close(listOf(WebTab.HOME_TAB, a, b), "a", "home")
        assertEquals(listOf(a, b), result.pages)
        assertEquals(0, result.selected)
        assertSame(a, result.pages.first())
        a.visitedPositions.request(0, a.getUrl())
        assertEquals(1800, a.visitedPositions.peek(0, a.getUrl())?.y)
    }

    @Test fun closeOthersKeepsOnlyTheCurrentWindowAndItsHistory() {
        val a = page("a"); val b = page("b")
        b.pageHistory.observe(0, b.getUrl(), "b")
        b.pageHistory.observe(1, "https://site.test/next", "next")
        val result = WindowTabs.closeOthers(listOf(WebTab.HOME_TAB, a, b), "b")
        assertEquals(listOf(b), result.pages)
        assertEquals(listOf(WebTab.HOME_TAB, a), result.removed)
        assertSame(b, result.pages.single())
        assertTrue(result.pages.single().pageHistory.canBack)
    }

    @Test fun theFirstOrdinaryWindowCanCloseAndTheSelectedWindowStaysSelected() {
        val a = page("a"); val b = page("b")
        val result = WindowTabs.close(listOf(a, b), "b", "a")
        assertEquals(listOf(b), result.pages)
        assertEquals(0, result.selected)
    }

    @Test fun closingTheLastWindowProducesExactlyOneHome() {
        val result = WindowTabs.close(listOf(page("only")), "only", "only")
        assertEquals(1, result.pages.size)
        assertTrue(result.pages.single().isHome())
        assertEquals(0, result.selected)
        val again = WindowTabs.close(result.pages, "home", "home")
        assertEquals(1, again.pages.size)
        assertTrue(again.pages.single().isHome())
    }

    @Test fun viewRecreationUsesIdentityAfterEarlierWindowsClose() {
        val a = page("a"); val b = page("b")
        val pages = WindowTabs.close(listOf(WebTab.HOME_TAB, a, b), "b", "home").pages
        assertSame(b, WindowTabs.find(pages, "b", 2))
        assertNull(WindowTabs.find(pages, "home", 0))
        assertSame(a, WindowTabs.find(pages, null, 0))
    }

    @Test fun closeAllRemovesEveryWindowAndOpensOneFreshHome() {
        val oldHome = WebTab(com.myAllVideoBrowser.util.BrowserSession.START_URL, "主页")
        val pages = listOf(WebTab.HOME_TAB, oldHome, page("a"), page("b"))
        val result = WindowTabs.closeAll(pages)
        assertEquals(pages.map { it.id }, result.removed.map { it.id })
        assertEquals(1, result.pages.size)
        assertTrue(result.pages.single().isStartPage())
        assertTrue(pages.none { it.id == result.pages.single().id })
        assertFalse(result.pages.single().pageHistory.canBack)
        assertEquals(0, result.selected)
    }

    @Test fun repeatedCloseAllNeverReusesThePreviousHomeOrLeavesAnEmptyList() {
        val first = WindowTabs.closeAll(emptyList())
        val second = WindowTabs.closeAll(first.pages)
        assertEquals(1, first.pages.size)
        assertEquals(1, second.pages.size)
        assertEquals(first.pages.map { it.id }, second.removed.map { it.id })
        assertNotEquals(first.pages.single().id, second.pages.single().id)
        assertTrue(second.pages.single().isStartPage())
    }
}
