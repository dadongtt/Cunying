package com.myAllVideoBrowser.util

import androidx.recyclerview.widget.RecyclerView
import com.myAllVideoBrowser.ui.component.adapter.WebTabsAdapter
import com.myAllVideoBrowser.ui.component.adapter.WebTabsListener
import com.myAllVideoBrowser.ui.main.home.browser.webTab.WebTab
import org.junit.Assert.*
import org.junit.Test

class WindowPreviewAdapterTest {
    private val listener = object : WebTabsListener {
        override fun onCloseTabClicked(webTab: WebTab) {}
        override fun onSelectTabClicked(webTab: WebTab) {}
    }
    private fun page(id: String) = WebTab("https://site.test/$id", id, id = id)
    private fun adapter(
        pages: List<WebTab>,
        observers: ArrayList<RecyclerView.AdapterDataObserver> = arrayListOf(),
    ): WebTabsAdapter = WebTabsAdapter(pages, listener).also {
        // The mockable Android jar stubs Observable initialization and registration.
        // Supply the same observer list that RecyclerView uses on device.
        val field = androidx.recyclerview.widget.RecyclerView.Adapter::class.java.getDeclaredField("mObservable")
        field.isAccessible = true
        val observerField = android.database.Observable::class.java.getDeclaredField("mObservers")
        observerField.isAccessible = true
        observerField.set(field.get(it), observers)
    }

    @Test fun swipePositionsReferToThePreviewOrderRatherThanTheLiveWindowIndex() {
        val pages = listOf(page("a"), page("b"), page("c"))
        val adapter = adapter(pages)
        assertEquals(2, adapter.prepareOverview(pages, 0))
        assertEquals("b", adapter.pageAt(0)?.id)
        assertEquals("a", adapter.pageAt(2)?.id)
        assertNull(adapter.pageAt(-1))
    }

    @Test fun closingDuringOverviewPreservesOtherCardsUntilTheNextOverview() {
        val pages = listOf(page("a"), page("b"), page("c"))
        val adapter = adapter(pages)
        adapter.prepareOverview(pages, 0)
        adapter.setSelectedTab(2)
        adapter.setData(listOf(pages[0], pages[2]))
        assertEquals(listOf("c", "a"), (0 until adapter.itemCount).map { adapter.pageAt(it)?.id })
        adapter.prepareOverview(listOf(pages[0], pages[2]), 1)
        assertEquals(listOf("a", "c"), (0 until adapter.itemCount).map { adapter.pageAt(it)?.id })
    }

    @Test fun completedCaptureRefreshesOnlyTheMatchingCardInPreviewOrder() {
        val pages = listOf(page("a"), page("b"), page("c"))
        val changes = mutableListOf<Pair<Int, Int>>()
        val observer = object : RecyclerView.AdapterDataObserver() {
            override fun onItemRangeChanged(positionStart: Int, itemCount: Int) {
                changes.add(positionStart to itemCount)
            }
        }
        val adapter = adapter(pages, arrayListOf(observer))
        adapter.prepareOverview(pages, 0)

        adapter.refreshPreview("a")
        adapter.refreshPreview("closed")

        assertEquals(listOf(2 to 1), changes)
    }
}
