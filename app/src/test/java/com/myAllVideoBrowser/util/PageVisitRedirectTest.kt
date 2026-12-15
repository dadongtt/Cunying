package com.myAllVideoBrowser.util

import org.junit.Assert.*
import org.junit.Test

class PageVisitRedirectTest {
    private val list = "https://old.test/category/list/"
    private val movedList = "https://new.test/category/list/"
    private val first = "https://article.test/archives/1/"
    private val second = "https://new.test/archives/2/"
    private fun history() = PageVisitHistory().apply {
        observe(0, list, "list"); remember(0, list, 0, 1511)
        newNavigation(); observe(1, first, "first")
    }

    @Test fun backToRedirectedNativeEntrySettlesEvenWhenOriginalUrlHasChanged() {
        val h = history()
        assertEquals(0, h.request(-1)?.nativeIndex)
        h.observe(0, movedList, "list", movedList)
        assertFalse("A committed redirect at the requested native slot must finish the back operation", h.isMoving)
        assertEquals(movedList, h.current?.url)
        assertEquals(1511, h.positionForRestore(movedList)?.y)
        h.restored()
        h.newNavigation(); h.observe(1, second, "second")
        assertTrue("The list must remain behind the next article", h.canBack)
        assertEquals(movedList, h.request(-1)?.url)
    }

    @Test fun explicitVisitAtReusedNativeIndexCannotReplaceItsSourcePage() {
        val h = history()
        h.request(-1)
        h.observe(0, movedList, "list", movedList) // Reproduce a back redirected to another domain.
        h.newNavigation()
        h.observe(1, second, "second") // WebView reuses index 1 after discarding its old forward entry.
        assertTrue("Reused native index must not erase the previous logical visit", h.canBack)
        assertEquals(listOf(movedList, second), h.snapshot().map { it.url })
    }

    @Test fun homeBookmarkRedirectUpdatesTheRestoredDirectoryInsteadOfAddingABackStep() {
        val h = PageVisitHistory(listOf(PageVisitHistory.Saved(list, y = 1511)))
        h.newNavigation(homeBookmarkUrl = list)
        h.observe(0, movedList, "directory", list)
        assertEquals(1511, h.positionForRestore(movedList)?.y)
        h.restored()

        h.newNavigation()
        h.observe(1, second, "article")
        assertEquals(PageVisitHistory.Target(movedList, 0), h.request(-1))
        h.observe(0, movedList, "directory")
        assertFalse(h.canBack)
        assertTrue(h.canForward)
        assertFalse(h.canRecoverNativeBack(listOf(movedList, second), 0))
    }

    @Test fun reopeningADirectoryFromHomeRepairsItsExistingConsecutiveBookmarkCopies() {
        val h = PageVisitHistory()
        h.observe(0, list, "old directory")
        h.newNavigation()
        h.observe(1, movedList, "directory", list)
        h.remember(1, movedList, 0, 700, addressBarExpanded = false)

        h.newNavigation(homeBookmarkUrl = list)
        h.observe(2, movedList, "directory", list)

        assertEquals(listOf(movedList), h.snapshot().map { it.url })
        assertEquals(VisitedPagePositions.Position(0, 700, false), h.positionForRestore(movedList))
        assertFalse(h.canBack)
        assertFalse(h.recoverNativeBack(listOf(list, movedList, movedList), 2, originalUrl = list))
    }

    @Test fun nativePrefixRecoverySkipsCopiesButKeepsAnEarlierDifferentPage() {
        val h = PageVisitHistory().apply { observe(2, movedList, "directory") }
        val native = listOf(first, movedList, movedList)

        assertTrue(h.recoverNativeBack(native, 2))
        assertEquals(PageVisitHistory.Target(first, 0), h.request(-1))
    }

    @Test fun aDifferentHomeBookmarkKeepsTheOlderVisitAndStartsFromHome() {
        val h = PageVisitHistory().apply { observe(0, movedList, "directory") }
        h.newNavigation(homeBookmarkUrl = second)
        h.observe(1, second, "article")

        assertEquals(listOf(movedList, second), h.snapshot().map { it.url })
        assertTrue(h.startsAtHome)
        assertNull(h.request(-1))
    }

    @Test fun threeReloadsKeepTheSameVisitAndItsForwardHistory() {
        val h = history()
        h.request(-1)
        h.observe(0, list, "list")
        repeat(3) {
            h.reloadCurrentPosition()
            h.observe(0, list, "reloaded list")
        }
        assertEquals(listOf(list, first), h.snapshot().map { it.url })
        assertFalse(h.canBack)
        assertTrue(h.canForward)
        assertEquals(1511, h.positionForRestore(list)?.y)
    }

    @Test fun aReloadReportedAtAnotherNativeSlotReplacesTheVisit() {
        val h = PageVisitHistory().apply { observe(0, list, "list"); remember(0, list, 0, 550) }
        h.observe(1, movedList, "redirected list", list, isReload = true)
        assertEquals(listOf(movedList), h.snapshot().map { it.url })
        assertFalse(h.canRecoverNativeBack(listOf(list, movedList), 1, originalUrl = list))
        assertEquals(550, h.positionForRestore(movedList)?.y)
    }

    @Test fun theSameHomeBookmarkCanRedirectToThreeDifferentMirrors() {
        val mirror = "https://another.test/category/list/"
        val h = PageVisitHistory().apply { observe(0, movedList, "list", list) }
        h.remember(0, movedList, 0, 510)
        // A round-trip through saved session data must retain the entry URL.
        val restored = PageVisitHistory(h.snapshot())
        restored.newNavigation(homeBookmarkUrl = list)
        restored.observe(0, mirror, "list", mirror)
        restored.newNavigation(homeBookmarkUrl = list)
        restored.observe(1, list, "list", list)
        assertEquals(listOf(list), restored.snapshot().map { it.url })
        assertEquals(510, restored.positionForRestore(list)?.y)
        assertFalse(restored.canBack)
    }

    @Test fun fallbackBackLoadDoesNotResurrectItsForwardPageAsAnOlderVisit() {
        val h = PageVisitHistory(listOf(PageVisitHistory.Saved(list), PageVisitHistory.Saved(movedList)), selected = 1)
        h.observe(0, movedList, "list")
        assertEquals(PageVisitHistory.Target(list, -1), h.request(-1))
        val mirror = "https://another.test/category/list/"
        h.observe(1, mirror, "list", list)
        assertFalse(h.canRecoverNativeBack(listOf(movedList, mirror), 1, originalUrl = list))
        assertFalse(h.canBack)
        assertEquals(PageVisitHistory.Target(movedList, 0), h.request(1))
    }

    @Test fun aUserVisitReplacingANativeSlotStillKeepsItsLogicalSourceAndPosition() {
        val h = PageVisitHistory()
        h.observe(0, list, "list"); h.remember(0, list, 0, 967)
        h.newNavigation(); h.observe(0, second, "article")
        assertTrue(h.canBack)
        assertEquals(PageVisitHistory.Target(list, -1), h.request(-1))
        h.observe(1, list, "list")
        assertEquals(967, h.positionForRestore(list)?.y)
    }

    @Test fun aLateDifferentNativeSlotCannotStealAQuickDoubleBack() {
        val h = history()
        h.newNavigation(); h.observe(2, second, "second")
        h.request(-1); h.request(-1)
        h.observe(1, first, "late first")
        assertTrue(h.isMoving)
        assertEquals(list, h.current?.url)
        h.observe(0, movedList, "redirected list", movedList)
        assertFalse(h.isMoving)
        assertEquals(movedList, h.current?.url)
        assertEquals(1511, h.positionForRestore(movedList)?.y)
    }

    @Test fun repeatedUrlsUseTheNativeSlotAndIgnoreALateCommitAtTheSameUrl() {
        val h = PageVisitHistory().apply {
            observe(0, list, "first occurrence"); remember(0, list, 0, 900)
            observe(1, list, "second occurrence"); remember(1, list, 0, 200)
            observe(2, second, "article")
        }
        assertEquals(PageVisitHistory.Target(list, 1), h.requestNativeNeighbor(-1, 2, second, list))
        assertEquals(PageVisitHistory.Target(list, 0), h.request(-1))
        h.observe(1, list, "late second occurrence")
        assertTrue(h.isMoving)
        assertNull(h.positionForRestore(list))
        h.observe(0, list, "first occurrence")
        assertFalse(h.isMoving)
        assertEquals(900, h.positionForRestore(list)?.y)
    }

    @Test fun aMismatchedNativeNeighborKeepsTheSavedVisitAndRestoresItsPosition() {
        val h = history()
        assertNull(h.requestNativeNeighbor(-1, 1, first, second))
        assertFalse(h.isMoving)
        assertEquals(list, h.request(-1)?.url)
        h.loadingSavedVisit()
        h.observe(0, second, "unrelated native entry")
        assertTrue(h.isMoving)
        h.observe(2, movedList, "restored directory", list)
        assertEquals(1511, h.positionForRestore(movedList)?.y)
    }

    @Test fun aMissingLogicalPrefixCanUseNativeBackAndTheExistingScrollCache() {
        val h = PageVisitHistory()
        val positions = VisitedPagePositions()
        positions.remember(0, movedList, 0, 6442)
        h.observe(1, second, "article"); h.remember(1, second, 0, 200)
        val native = listOf(movedList, second)
        assertFalse(h.canBack)
        assertTrue(h.canRecoverNativeBack(native, 1))
        assertTrue(h.recoverNativeBack(native, 1, positions::saved))
        assertTrue(h.canBack)
        assertEquals(PageVisitHistory.Target(movedList, 0), h.request(-1))
        h.observe(0, movedList, "list")
        assertEquals(6442, h.positionForRestore(movedList)?.y)
        h.restored(); h.request(1); h.observe(1, second, "article")
        assertEquals(200, h.positionForRestore(second)?.y)
    }

    @Test fun prefixRecoveryKeepsLogicalForwardPagesThatAreNotInTheNativeCache() {
        val future = "https://new.test/archives/3/"
        val h = PageVisitHistory(listOf(PageVisitHistory.Saved(second, y = 120), PageVisitHistory.Saved(future, y = 900)))
        h.observe(1, second, "article"); h.restored()
        assertTrue(h.recoverNativeBack(listOf(movedList, second), 1))
        assertEquals(listOf(movedList, second, future), h.snapshot().map { it.url })
        assertTrue(h.canForward)
        assertEquals(PageVisitHistory.Target(future, -1), h.request(1))
        h.observe(2, future, "future")
        assertEquals(900, h.positionForRestore(future)?.y)
    }

    @Test fun validOrPendingLogicalHistoryCannotBeReplacedByANativeSnapshot() {
        val h = history()
        val saved = h.snapshot()
        assertFalse(h.recoverNativeBack(listOf(list, first), 1))
        h.request(-1)
        assertFalse(h.recoverNativeBack(listOf(list, first), 1))
        assertEquals(saved, h.snapshot())
        assertTrue(h.isMoving)
        val root = PageVisitHistory().apply { observe(0, list, "list") }
        assertFalse(root.recoverNativeBack(listOf(first, second), 1))
        assertFalse(root.recoverNativeBack(listOf("about:blank", list), 1))
        assertEquals(listOf(list), root.snapshot().map { it.url })
    }

    @Test fun prefixRecoveryStaysBoundedAndDoesNotTurnLocalPagesIntoVisits() {
        val native = (0..150).map { "https://new.test/page/$it" }
        val h = PageVisitHistory().apply { observe(150, native.last(), "current") }
        assertTrue(h.recoverNativeBack(native, 150))
        assertEquals(100, h.size)
        assertEquals(native.last(), h.current?.url)
        assertEquals(native[149], h.request(-1)?.url)
    }
}
