package com.myAllVideoBrowser.ui.component.adapter

import com.myAllVideoBrowser.data.local.room.entity.HistoryItem
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryItemDiffTest {
    private val visit = HistoryItem(id = "visit", url = "https://example.org", datetime = 1000)

    @Test
    fun samePageVisitedAgainIsADistinctRow() {
        assertFalse(HistoryItemDiff.areItemsTheSame(visit, visit.copy(id = "another-visit")))
    }

    @Test
    fun sameVisitUpdatesItsTitleAndFavicon() {
        val titled = visit.copy(title = "Page title")
        val withIcon = titled.copy(faviconUrl = "https://example.org/icon.png")

        assertTrue(HistoryItemDiff.areItemsTheSame(visit, withIcon))
        assertFalse(HistoryItemDiff.areContentsTheSame(visit, titled))
        assertFalse(HistoryItemDiff.areContentsTheSame(titled, withIcon))
        assertTrue(HistoryItemDiff.areContentsTheSame(withIcon, withIcon.copy()))
    }
}
