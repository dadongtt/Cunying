package com.myAllVideoBrowser.util

import com.google.gson.Gson
import org.junit.Assert.*
import org.junit.Test

class BrowserInteractionTest {
    private fun url(page: String) = "https://site.test/$page"
    private fun history(): PageVisitHistory = PageVisitHistory().apply {
        for ((index, page) in listOf("a", "b", "c").withIndex()) {
            observe(index, url(page), page)
            remember(index, url(page), 0, (index+1)*100)
        }
    }

    @Test fun backwardAndForwardRestoreEachVisitPosition() {
        val h = history()
        assertEquals(PageVisitHistory.Target(url("b"), 1), h.request(-1))
        h.observe(1, url("b"), "b")
        assertEquals(200, h.positionForRestore(url("b"))?.y)
        h.restored()
        assertEquals(PageVisitHistory.Target(url("c"), 2), h.request(1))
        h.observe(2, url("c"), "c")
        assertEquals(300, h.positionForRestore(url("c"))?.y)
    }

    @Test fun repeatedUrlVisitsHaveDifferentPositions() {
        val h = PageVisitHistory()
        h.observe(0, url("same"), "first"); h.remember(0, url("same"), 0, 120)
        h.observe(1, url("b"), "b"); h.remember(1, url("b"), 0, 240)
        h.observe(2, url("same"), "second"); h.remember(2, url("same"), 0, 900)
        h.request(-1); h.observe(1, url("b"), "b"); h.restored()
        h.request(-1); h.observe(0, url("same"), "first")
        assertEquals(120, h.positionForRestore(url("same"))?.y)
        h.restored(); h.request(1); h.observe(1, url("b"), "b"); h.restored()
        h.request(1); h.observe(2, url("same"), "second")
        assertEquals(900, h.positionForRestore(url("same"))?.y)
    }

    @Test fun returningToTheDirectoryRestoresItsAddressBarBeforeItsScrollPosition() {
        val history = PageVisitHistory()
        history.observe(0, url("directory"), "Directory")
        history.remember(0, url("directory"), 0, 640, addressBarExpanded = true)
        history.observe(1, url("article"), "Article")
        history.remember(1, url("article"), 0, 1280, addressBarExpanded = false)

        history.request(-1)
        history.observe(0, url("directory"), "Directory")
        assertEquals(VisitedPagePositions.Position(0, 640, true), history.positionForRestore(url("directory")))
        history.restored()

        history.request(1)
        history.observe(1, url("article"), "Article")
        assertEquals(VisitedPagePositions.Position(0, 1280, false), history.positionForRestore(url("article")))
    }

    @Test fun savingScrollWithoutAnAddressBarSampleKeepsTheLastMeasuredState() {
        val history = PageVisitHistory()
        val directory = url("directory")
        history.observe(0, directory, "Directory")
        history.remember(0, directory, 0, 640, addressBarExpanded = false)
        history.remember(0, directory, 0, 660)
        assertEquals(false, history.current?.addressBarExpanded)
        assertEquals(660, history.current?.y)

        history.remember(0, directory, 0, 680, addressBarExpanded = true)
        assertEquals(true, history.current?.addressBarExpanded)
    }

    @Test fun nativeHistoryBindingChecksOnlySavedEntriesAndSkipsAnAlreadyBoundView() {
        val history = PageVisitHistory(listOf(PageVisitHistory.Saved(url("directory"))))
        val requested = mutableListOf<Int>()
        history.bindNativeHistory(40, 20) { index ->
            requested += index
            url("directory")
        }
        assertEquals(listOf(20), requested)
        history.observe(20, url("directory"), "Directory")
        history.bindNativeHistory(40, 20) { error("History is already bound") }
    }

    @Test fun aNewBranchDropsTheOldForwardVisit() {
        val h = history()
        h.request(-1); h.observe(1, url("b"), "b"); h.restored()
        h.newNavigation(); h.observe(2, url("new"), "new")
        assertFalse(h.canForward)
        assertEquals(listOf(url("a"), url("b"), url("new")), h.snapshot().map { it.url })
    }

    @Test fun coldRestorationReloadsAnEvictedPageAndReusesNewlyKnownNativeEntries() {
        val original = history()
        original.request(-1); original.observe(1, url("b"), "b")
        val h = PageVisitHistory(original.snapshot(), original.snapshotIndex())
        h.bindNativeHistory(1, 0) { url("b") }
        h.observe(0, url("b"), "b"); h.restored()
        assertEquals(-1, h.request(-1)?.nativeIndex)
        h.observe(1, url("a"), "a")
        assertEquals(100, h.positionForRestore(url("a"))?.y)
        h.restored()
        // Logical forward can be a native jump backwards after the older URL was reloaded.
        assertEquals(0, h.request(1)?.nativeIndex)
        h.observe(0, url("b"), "b")
        assertEquals(200, h.positionForRestore(url("b"))?.y)
    }

    @Test fun nativeBundleRestorationRebindsRepeatedUrlsByIndex() {
        val h = history()
        h.detachNative()
        val nativeUrls = listOf(url("a"), url("b"), url("c"))
        h.bindNativeHistory(nativeUrls.size, 2) { nativeUrls[it] }
        h.observe(2, url("c"), "c"); h.restored()
        assertEquals(1, h.request(-1)?.nativeIndex)
    }

    @Test fun initialReloadOfARestoredMiddleVisitKeepsBothDirections() {
        val original = history()
        original.request(-1); original.observe(1, url("b"), "b"); original.restored()
        val h = PageVisitHistory(original.snapshot(), original.snapshotIndex())
        h.detachNative()
        h.observe(0, url("b"), "b")
        assertTrue(h.canBack)
        assertTrue(h.canForward)
        assertEquals(200, h.positionForRestore(url("b"))?.y)
        assertEquals(listOf(url("a"), url("b"), url("c")), h.snapshot().map { it.url })
    }

    @Test fun quickDoubleBackIgnoresTheOlderNavigationCommit() {
        val h = history()
        h.request(-1)
        assertTrue(h.canBack)
        h.request(-1)
        h.observe(1, url("b"), "late b")
        assertTrue(h.isMoving)
        assertEquals(url("a"), h.current?.url)
        h.observe(0, url("a"), "a")
        assertFalse(h.isMoving)
        assertFalse(h.canBack)
        assertEquals(100, h.positionForRestore(url("a"))?.y)
    }

    @Test fun redirectedHistoryRequestKeepsItsPositionAndCommitsTheFinalUrl() {
        val h = history()
        h.request(-1)
        h.observe(3, url("b-new"), "b", url("b"))
        assertEquals(url("b-new"), h.current?.url)
        assertEquals(200, h.positionForRestore(url("b-new"))?.y)
    }

    @Test fun transientNativeScrollResetCannotOverwriteTheRememberedPosition() {
        val h = history()
        h.request(-1); h.observe(1, url("b"), "b")
        h.remember(1, url("b"), 0, 0)
        assertEquals(200, h.positionForRestore(url("b"))?.y)
        h.restored(); h.remember(1, url("b"), 0, 1600)
        h.requestCurrentPosition()
        assertEquals(1600, h.positionForRestore(url("b"))?.y)
    }

    @Test fun failedHistoryLoadDoesNotLeaveNavigationPermanentlyBlocked() {
        val h = history()
        h.request(-1); h.navigationFailed()
        assertFalse(h.isMoving)
        assertTrue(h.canBack)
        assertTrue(h.canForward)
        assertEquals(url("a"), h.request(-1)?.url)
    }

    @Test fun aNewAddressAfterAFailedLoadDoesNotReplaceTheFailedHistoryEntry() {
        val h = history()
        h.request(-1); h.navigationFailed()
        h.newNavigation(); h.observe(4, url("new"), "new")
        assertEquals(listOf(url("a"), url("b"), url("new")), h.snapshot().map { it.url })
        assertEquals(url("b"), h.request(-1)?.url)
    }

    @Test fun titlesAndPositionsSurviveSessionSerializationWithoutAWebView() {
        val h = history()
        val session = BrowserSession(listOf(BrowserSession.Page("home", BrowserSession.START_URL, "主页", 0, 0),
            BrowserSession.Page("tab", url("c"), "c", 0, 300,
            h.snapshot(), h.snapshotIndex())), "tab", mapOf("tab" to "home"))
        val restored = BrowserSession.decode(Gson().toJson(session))
        assertEquals(session, restored)
        assertEquals(300, restored.pages.first { it.id == "tab" }.visits.last().y)
    }

    @Test fun oldSessionsWithoutVisitRecordsRemainReadable() {
        val restored = BrowserSession.decode("""{"pages":[{"id":"tab","url":"https://site.test/a","title":"a","x":0,"y":1200}],"selectedId":"tab"}""")
        assertEquals("tab", restored.selectedId)
        assertEquals(1200, restored.pages.first { it.id == "tab" }.y)
        assertTrue(restored.pages.first { it.id == "tab" }.visits.isEmpty())
        assertEquals(1, restored.pages.count { it.id == "home" })
    }

    @Test fun childWindowBackAndForwardStayLinkedToTheirSource() {
        val links = TabVisitLinks()
        val ids = setOf("home", "list", "article", "detail")
        links.opened("list", "home"); links.opened("article", "list"); links.opened("detail", "article")
        assertEquals("article", links.parent("detail", ids))
        links.returned("detail", "article", 2, url("article"))
        assertEquals("detail", links.forward("article", 2, url("article"), ids))
        links.returned("list", "home", 0, "")
        assertEquals("list", links.forward("home", 0, "", ids))
    }

    @Test fun sourceNavigationAndClosingTabsRemoveStaleForwardStops() {
        val links = TabVisitLinks(); val ids = setOf("home", "a", "b", "c")
        links.opened("a", "home"); links.opened("b", "a"); links.opened("c", "b")
        links.returned("b", "a", 1, url("a"))
        links.validate("a", 2, url("new"))
        assertNull(links.forward("a", 1, url("a"), ids))
        links.closed("b")
        assertEquals("a", links.parent("c", ids - "b"))
        links.closed("a")
        assertEquals("home", links.parent("c", setOf("home", "c")))
    }

    @Test fun invalidSourceCyclesCannotTrapTheBackButton() {
        val links = TabVisitLinks()
        links.opened("a", "b"); links.opened("b", "a")
        assertEquals("home", links.parent("b", setOf("home", "a", "b")))
    }

    @Test fun urlRecognitionAndSearchShareTheSameInput() {
        assertEquals("https://example.com/path?q=x", BrowserInput.resolve("example.com/path?q=x", BrowserSearchEngine.BAIDU))
        assertEquals("https://example.com/a@b", BrowserInput.resolve("example.com/a@b", BrowserSearchEngine.GOOGLE))
        assertEquals("http://127.0.0.1:8080/a", BrowserInput.resolve(" HTTP://127.0.0.1:8080/a ", BrowserSearchEngine.BAIDU))
        assertEquals("https://localhost:8080/", BrowserInput.resolve("localhost:8080/", BrowserSearchEngine.BING))
        assertTrue(BrowserInput.resolve("中文 空格 &测试", BrowserSearchEngine.GOOGLE)!!.startsWith("https://www.google.com/search?q=%E4%B8%AD"))
        assertTrue(BrowserInput.resolve("person@example.com", BrowserSearchEngine.BING)!!.startsWith("https://www.bing.com/search?q="))
        assertNull(BrowserInput.resolve("  ", BrowserSearchEngine.BAIDU))
    }

    @Test fun unicodeHostNamesRemainUrlsAndSearchIsEncoded() {
        assertTrue(BrowserInput.resolve("例子.中国/路径", BrowserSearchEngine.BAIDU)!!.startsWith("https://xn--"))
        for (engine in BrowserSearchEngine.entries) {
            val result = BrowserInput.resolve("a b&c", engine)!!
            assertTrue(result, result.contains("a+b%26c"))
            assertFalse(result, result.contains("a b"))
        }
        assertEquals(BrowserSearchEngine.BAIDU, BrowserSearchEngine.from("removed-engine"))
    }

    @Test fun documentLocationsRespectEachActualParentDirectory() {
        assertEquals("primary:003/视频", FileLocations.parentDocumentId("primary:003/视频/name.mp4"))
        assertEquals("primary:", FileLocations.parentDocumentId("primary:name.jpg"))
        assertEquals("/storage/emulated/0/003/图片", FileLocations.readableDocumentId("primary:003/图片"))
        assertEquals("/storage/ABCD-1234/Movies", FileLocations.readableDocumentId("ABCD-1234:Movies"))
        assertNull(FileLocations.parentDocumentId("opaque-provider-id"))
    }
}
