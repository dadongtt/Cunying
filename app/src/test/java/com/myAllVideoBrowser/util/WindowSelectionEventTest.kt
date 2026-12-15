package com.myAllVideoBrowser.util

import android.view.View
import android.widget.LinearLayout
import androidx.arch.core.executor.ArchTaskExecutor
import androidx.arch.core.executor.TaskExecutor
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.myAllVideoBrowser.databinding.FragmentBrowserBinding
import com.myAllVideoBrowser.ui.main.home.MainActivity
import com.myAllVideoBrowser.ui.main.home.browser.BrowserFragment
import com.myAllVideoBrowser.ui.main.home.browser.BrowserViewModel
import com.myAllVideoBrowser.ui.main.home.browser.webTab.WebTab
import org.junit.Assert.*
import org.junit.Test
import org.mockito.Mockito.*

class WindowSelectionEventTest {
    @Test fun selectingTheLegacyHomeCardDoesNotTurnTheCurrentWebsiteIntoHome() = withScreen { model, _ ->
        val page = WebTab("https://site.test/article", "article", id = "article")
        page.pageHistory.observe(0, page.getUrl(), "article")
        page.pageHistory.remember(0, page.getUrl(), 0, 1700)
        model.tabs.set(listOf(WebTab.HOME_TAB, page))
        model.currentTab.set(1)
        model.selectWebTabEvent.value = WebTab.HOME_TAB
        assertEquals(0, model.currentTab.get())
        assertFalse(page.homeVisible)
        assertEquals(1700, page.pageHistory.current?.y)
    }

    @Test fun cardSelectionUsesIdentityAfterPageUpdatesAndIgnoresClosedCards() = withScreen { model, _ ->
        val page = WebTab("https://site.test/article", "updated title", id = "article")
        model.tabs.set(listOf(WebTab.HOME_TAB, WebTab("https://site.test/other", "other"), page))
        model.currentTab.set(0)
        model.selectWebTabEvent.value = WebTab("https://site.test/article", "old title", id = "article")
        assertEquals(2, model.currentTab.get())
        model.selectWebTabEvent.value = WebTab("https://site.test/closed", "closed", id = "gone")
        assertEquals(2, model.currentTab.get())
        assertFalse(page.homeVisible)
    }

    @Test fun closingOtherWindowsRevealsTheRetainedPageAtItsReadingPosition() = withScreen { model, screen ->
        val page = WebTab("https://site.test/article", "article", id = "article")
        page.pageHistory.observe(0, page.getUrl(), "article")
        page.pageHistory.remember(0, page.getUrl(), 0, 1700)
        model.tabs.set(listOf(WebTab.HOME_TAB, page, WebTab("https://site.test/other", "other")))
        model.currentTab.set(1)
        val fragments = mock(FragmentManager::class.java)
        doReturn(emptyList<androidx.fragment.app.Fragment>()).`when`(fragments).fragments
        doReturn(fragments).`when`(screen).childFragmentManager

        BrowserFragment::class.java.getDeclaredMethod("closeOtherTabs").apply { isAccessible = true }.invoke(screen)

        assertSame(page, model.tabs.get()?.single())
        assertEquals(0, model.currentTab.get())
        assertEquals(1700, page.pageHistory.current?.y)
        verify(screen.dataBinding.tabsOverview).visibility = View.GONE
    }

    private fun withScreen(check: (BrowserViewModel, BrowserFragment) -> Unit) {
        val executor = ArchTaskExecutor.getInstance()
        executor.setDelegate(object : TaskExecutor() {
            override fun executeOnDiskIO(runnable: Runnable) = runnable.run()
            override fun postToMainThread(runnable: Runnable) = runnable.run()
            override fun isMainThread() = true
        })
        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this)
            override val lifecycle: Lifecycle get() = registry
        }
        try {
            owner.registry.currentState = Lifecycle.State.STARTED
            val model = BrowserViewModel(mock(SharedPrefHelper::class.java))
            // Execute the screen's real event observer without creating an Activity or WebView.
            val screen = mock(BrowserFragment::class.java, CALLS_REAL_METHODS)
            doReturn(owner).`when`(screen).viewLifecycleOwner
            screen.mainActivity = mock(MainActivity::class.java)
            val binding = mock(FragmentBrowserBinding::class.java)
            FragmentBrowserBinding::class.java.getField("tabsOverview").apply { isAccessible = true }
                .set(binding, mock(LinearLayout::class.java))
            screen.dataBinding = binding
            BrowserFragment::class.java.getDeclaredField("browserViewModel").apply { isAccessible = true }.set(screen, model)
            BrowserFragment::class.java.getDeclaredMethod("handlePressWebTabEvent").apply { isAccessible = true }.invoke(screen)
            check(model, screen)
        } finally {
            owner.registry.currentState = Lifecycle.State.DESTROYED
            executor.setDelegate(null)
        }
    }
}
