package com.myAllVideoBrowser.util

import com.myAllVideoBrowser.ui.main.home.browser.usableHistoryTitle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HistoryPageTitleTest {
    @Test fun preservesTheWebViewTitleAndRejectsAnAddressPlaceholder() {
        val url = "https://example.test/article/18/"
        assertEquals("Article title", usableHistoryTitle(" Article title ", url))
        assertNull(usableHistoryTitle(null, url))
        assertNull(usableHistoryTitle(" ", url))
        assertNull(usableHistoryTitle(url, url))
        assertNull(usableHistoryTitle("example.test/article/18", url))
    }
}
