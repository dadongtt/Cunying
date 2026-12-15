package com.myAllVideoBrowser.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class PageVideoTitlesTest {
    @Test
    fun singleVideoUsesPageTitleInsteadOfMediaTitle() {
        val names = PageVideoTitles().update("文章标题", listOf("a" to "random-media-id"), emptyMap())
        assertEquals(mapOf("a" to "文章标题"), names)
    }

    @Test
    fun additionalVideosNumberAllDefaultTitlesAndKeepDetectionOrder() {
        val titles = PageVideoTitles()
        val first = titles.update("文章标题", listOf("a" to "media-a"), emptyMap())
        val second = titles.update(
            "文章标题", listOf("a" to "media-a", "b" to "media-b"), first
        )
        val reordered = titles.update(
            "文章标题", listOf("b" to "media-b", "a" to "media-a", "c" to "media-c"), second
        )
        assertEquals(mapOf("a" to "1-文章标题", "b" to "2-文章标题", "c" to "3-文章标题"), reordered)
    }

    @Test
    fun manualRenameSurvivesLateTitleAndAdditionalVideo() {
        val titles = PageVideoTitles()
        titles.update(null, listOf("a" to "media-a"), emptyMap())
        val names = titles.update(
            "文章标题", listOf("a" to "media-a", "b" to "media-b"), mapOf("a" to "自定义名称")
        )
        assertEquals("自定义名称", names["a"])
        assertEquals("2-文章标题", names["b"])
    }

    @Test
    fun realPageTitleReplacesFallbackWhenItArrives() {
        val titles = PageVideoTitles()
        val fallback = titles.update("  ", listOf("a" to "media-a"), emptyMap())
        assertEquals("media-a", fallback["a"])
        assertEquals(
            "文章标题",
            titles.update("文章标题", listOf("a" to "media-a"), fallback)["a"]
        )
    }

    @Test
    fun longNamesKeepTheirIndexesAfterFinalFilenameCleaning() {
        val names = PageVideoTitles().update(
            "文".repeat(120) + "/:*?", listOf("a" to "", "b" to ""), emptyMap()
        )
        assertEquals("1-" + "文".repeat(98), names["a"])
        assertEquals("2-" + "文".repeat(98), names["b"])
        assertNotEquals(names["a"], names["b"])
        names.values.forEach { assertEquals(it, FileNameCleaner.cleanFileName(it)) }
    }

    @Test
    fun repeatedDetectionOfSameVideoDoesNotAddAnIndex() {
        val names = PageVideoTitles().update(
            "文章标题", listOf("a" to "format-a", "a" to "format-b"), emptyMap()
        )
        assertEquals(mapOf("a" to "文章标题"), names)
    }

    @Test
    fun newPageDoesNotInheritNamesOrManualEdits() {
        val titles = PageVideoTitles()
        titles.update("旧标题", listOf("a" to "", "b" to ""), emptyMap())
        titles.clear()
        assertEquals(
            mapOf("a" to "新标题"),
            titles.update("新标题", listOf("a" to "media"), emptyMap())
        )
    }
}
