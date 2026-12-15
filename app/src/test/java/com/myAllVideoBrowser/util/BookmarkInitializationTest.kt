package com.myAllVideoBrowser.util

import android.net.Uri
import com.myAllVideoBrowser.data.local.TopPagesLocalDataSource
import com.myAllVideoBrowser.data.local.room.dao.PageDao
import com.myAllVideoBrowser.data.local.room.entity.PageInfo
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.*

class BookmarkInitializationTest {
    private val preferences = mock(SharedPrefHelper::class.java)
    private val pages = mock(PageDao::class.java)
    private val repository = TopPagesLocalDataSource(pages, preferences)
    private var firstStart = true

    @Before fun setup() {
        `when`(preferences.getIsFirstStart()).thenAnswer { firstStart }
        doAnswer { firstStart = false; null }.`when`(preferences).setIsFirstStart(false)
    }

    @Test fun firstBookmarkReadSeedsOnceWithoutOpeningHelp() = runBlocking<Unit> {
        val uri = mock(Uri::class.java)
        `when`(uri.host).thenReturn("site.test")
        var rows = emptyList<PageInfo>()
        `when`(pages.getPageInfos()).thenAnswer { rows }
        doAnswer { rows = it.getArgument(0); null }.`when`(pages).seedBookmarks(anyList())

        mockStatic(Uri::class.java).use { uris ->
            uris.`when`<Uri> { Uri.parse(anyString()) }.thenReturn(uri)
            val initial = repository.getTopPages()
            assertTrue(initial.isNotEmpty())
            assertEquals(initial.indices.toList(), initial.map(PageInfo::order))
            assertTrue(initial.none { it.homeOrder != null })
            assertFalse(firstStart)

            rows = emptyList()
            assertTrue(repository.getTopPages().isEmpty())
            verify(pages).seedBookmarks(anyList())
        }
    }

    @Test fun aPopulatedBookmarkListIsKeptOnTheFirstRead() = runBlocking<Unit> {
        val saved = listOf(PageInfo(link = "https://site.test/"))
        `when`(pages.getPageInfos()).thenReturn(saved)
        assertEquals(saved, repository.getTopPages())
        assertFalse(firstStart)
        verify(pages, never()).seedBookmarks(anyList())
    }
}
