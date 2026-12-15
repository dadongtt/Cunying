package com.myAllVideoBrowser.util

import org.junit.Assert.*
import org.junit.Test

class HomePageHistoryTest {
    @Test fun homeCanReturnToTheExactPageWithoutLoadingANewUrl() {
        val history = HomePageHistory()
        history.enter("tab-a", 3, "https://site.test/article")
        assertEquals("tab-a", history.anchor?.tabId)
        assertEquals(3, history.anchor?.index)
        assertTrue(history.canReturnHome("tab-a", 3, "https://site.test/article", false))
    }
    @Test fun nativeForwardHistoryKeepsPriority() {
        val history = HomePageHistory()
        history.enter("a", 2, "https://site.test/b")
        assertFalse(history.canReturnHome("a", 2, "https://site.test/b", true))
        assertFalse(history.canReturnHome("a", 1, "https://site.test/a", false))
        history.validate("a", 1, "https://site.test/b")
        assertNotNull(history.anchor)
    }
    @Test fun newNavigationDiscardsTheObsoleteHomeForwardBranch() {
        val history = HomePageHistory()
        history.enter("a", 2, "https://site.test/b")
        history.validate("a", 3, "https://site.test/b")
        assertNull(history.anchor)
        history.enter("a", 2, "https://site.test/b")
        history.validate("a", 2, "https://site.test/new")
        assertNull(history.anchor)
    }
    @Test fun aDifferentTabCannotConsumeTheHomeHistory() {
        val history = HomePageHistory()
        history.enter("a", 1, "https://site.test/b")
        history.validate("other", 10, null)
        assertNotNull(history.anchor)
        assertFalse(history.canReturnHome("other", 1, "https://site.test/b", false))
        history.clear()
        assertNull(history.anchor)
    }
}
