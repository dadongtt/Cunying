package com.myAllVideoBrowser.util

import com.google.gson.Gson
import org.junit.Assert.*
import org.junit.Test

class BrowserSessionTest {
    @Test fun restoreLimitKeepsTheCurrentAndNewestWindows() {
        val pages = (1..35).map { BrowserSession.Page("tab$it", "https://site.test/$it", "$it", 0, it * 100) }
        val restored = BrowserSession.decode(Gson().toJson(BrowserSession(pages, "tab35")))
        assertEquals("tab35", restored.selectedId)
        assertEquals((5..35).map { "tab$it" }, restored.pages.map { it.id })
        assertEquals(3500, restored.pages.last().y)
        assertEquals(restored, BrowserSession.decode(Gson().toJson(restored)))
    }
    @Test fun restoreLimitUsesRecentVisitsWithoutReorderingLiveWindows() {
        val pages = (1..35).map { BrowserSession.Page("tab$it", "https://site.test/$it", "$it", 0, it) }
        val recent = (2..35).filterNot { it == 3 }.map { "tab$it" } + listOf("tab3", "tab1")
        val session = BrowserSession(pages, "tab1", previewOrder = recent)
        val restored = BrowserSession.decode(Gson().toJson(session))
        assertEquals("tab1", restored.selectedId)
        assertEquals(listOf("tab1", "tab3") + (7..35).map { "tab$it" }, restored.pages.map { it.id })
        assertEquals(recent.filter { id -> restored.pages.any { it.id == id } }, restored.previewOrder)
        assertEquals(restored, BrowserSession.decode(Gson().toJson(restored)))
    }
    @Test fun migratingThirtyLegacyWebWindowsDoesNotDropTheLastOne() {
        val pages = (1..30).joinToString(",") { """{"id":"tab$it","url":"https://site.test/$it","title":"$it","x":0,"y":$it}""" }
        val migrated = BrowserSession.decode("""{"pages":[$pages],"selectedId":"tab30"}""")
        assertEquals(31, migrated.pages.size)
        assertEquals("tab30", migrated.selectedId)
        assertEquals(30, migrated.pages.last().y)
        assertEquals(migrated, BrowserSession.decode(Gson().toJson(migrated)))
    }
    @Test fun closedHomeDoesNotReappearWhenTheCurrentWindowIsRestored() {
        val page = BrowserSession.Page("kept", "https://site.test/kept", "kept", 0, 1700)
        val session = BrowserSession(listOf(page), "kept")
        val restored = BrowserSession.decode(Gson().toJson(session))
        assertEquals(listOf(page), restored.pages)
        assertEquals("kept", restored.selectedId)
        assertEquals(restored, BrowserSession.decode(Gson().toJson(restored)))
    }
    @Test fun aLegacyImplicitHomeIsMigratedOnceAndThenBecomesClosable() {
        val old = """{"pages":[{"id":"article","url":"https://site.test/a","title":"a","x":0,"y":1200}],"selectedId":"article"}"""
        val migrated = BrowserSession.decode(old)
        assertEquals(listOf("home", "article"), migrated.pages.map { it.id })
        assertEquals("article", migrated.selectedId)
        assertEquals(migrated, BrowserSession.decode(Gson().toJson(migrated)))
        val homeClosed = migrated.copy(pages = migrated.pages.filterNot { it.id == "home" })
        assertEquals(listOf("article"), BrowserSession.decode(Gson().toJson(homeClosed)).pages.map { it.id })
    }
    @Test fun newStartWindowsRestoreIndependentlyAlongsideVisitedPages() {
        val pages = listOf(BrowserSession.Page("new-window", BrowserSession.START_URL, "主页", 0, 0),
            BrowserSession.Page("article", "https://site.test/article", "article", 0, 1100))
        val restored = BrowserSession.decode(Gson().toJson(BrowserSession(pages, "new-window")))
        assertEquals(pages, restored.pages)
        assertEquals("new-window", restored.selectedId)
        assertEquals(1100, restored.pages[1].y)
    }
    @Test fun sessionRetainsSelectedTabAndScrollPosition() {
        val original = BrowserSession(listOf(BrowserSession.Page("tab1", "https://site.test/page", "title", 0, 1200)), "tab1")
        assertEquals(original, BrowserSession.decode(Gson().toJson(original)))
    }
    @Test fun invalidOrLocalUrlsCannotBeRestoredAsBrowserPages() {
        assertEquals(BrowserSession(), BrowserSession.decode("invalid"))
        val session = BrowserSession(listOf(BrowserSession.Page("bad", "file:///sdcard/file", "", 0, 0)), "bad")
        assertEquals(BrowserSession(), BrowserSession.decode(Gson().toJson(session)))
    }
    @Test fun historyPositionRemainsAvailableWhileSlowImagesAreStillLoading() {
        val positions = VisitedPagePositions()
        positions.remember(0, "https://site.test/", 0, 1800)
        positions.request(0, "https://site.test/")
        assertNull(positions.peek(1, "https://site.test/other"))
        assertEquals(1800, positions.peek(0, "https://site.test/")?.y)
        assertEquals(1800, positions.peek(0, "https://site.test/")?.y)
        positions.completed(0, "https://site.test/")
        assertNull(positions.peek(0, "https://site.test/"))
    }
}
