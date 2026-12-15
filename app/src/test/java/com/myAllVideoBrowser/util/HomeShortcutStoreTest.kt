package com.myAllVideoBrowser.util

import com.myAllVideoBrowser.data.local.room.dao.PageDao
import com.myAllVideoBrowser.data.local.room.entity.HomeShortcut
import com.myAllVideoBrowser.data.local.room.entity.PageInfo
import org.junit.Assert.*
import org.junit.Test
import org.mockito.Mockito.*

class HomeShortcutStoreTest {
    private val dao = mock(PageDao::class.java, CALLS_REAL_METHODS)

    @Test fun bookmarkingSavesTheSelectedFolderWithoutWritingAHomeShortcut() {
        val bookmark = PageInfo(link = "https://site.test/a", folderPath = listOf("收藏", "参考资料"))
        doReturn(4).`when`(dao).lastBookmarkOrder()

        assertEquals(bookmark.folderPath, dao.saveBookmark(bookmark, alsoOnHome = false))
        val inserted = mockingDetails(dao).invocations.single { it.method.name == "insertBookmark" }
            .getArgument<PageInfo>(0)
        assertEquals(bookmark.folderPath, inserted.folderPath)
        assertEquals(5, inserted.order)
        verify(dao, never()).getHomeShortcuts()
    }

    @Test fun bookmarkingInBothPlacesSavesAnExplicitRootAndAddsTheShortcut() {
        val bookmark = PageInfo(name = "网页", link = "https://site.test/a", folderPath = emptyList())

        assertEquals(emptyList<String>(), dao.saveBookmark(bookmark, alsoOnHome = true))

        val inserted = mockingDetails(dao).invocations.single { it.method.name == "insertBookmark" }
            .getArgument<PageInfo>(0)
        assertEquals(emptyList<String>(), inserted.folderPath)
        val shortcut = mockingDetails(dao).invocations.single { it.method.name == "insertHomeShortcut" }
            .getArgument<HomeShortcut>(0)
        assertEquals(bookmark.link, shortcut.link)
        assertEquals(bookmark.name, shortcut.name)
    }

    @Test fun bookmarkingAgainKeepsTheExistingFolderWhenAddingTheHomeShortcut() {
        val existing = PageInfo(link = "https://site.test/a", folderPath = listOf("参考资料"))
        doReturn(existing).`when`(dao).getBookmark(existing.link)

        assertEquals(existing.folderPath, dao.saveBookmark(existing.copy(folderPath = emptyList()), alsoOnHome = true))

        assertFalse(mockingDetails(dao).invocations.any { it.method.name == "insertBookmark" })
        assertTrue(mockingDetails(dao).invocations.any { it.method.name == "insertHomeShortcut" })
    }

    @Test fun addingFromBookmarksCopiesNameLinkAndIconAndSkipsDuplicates() {
        val existing = HomeShortcut("已有", "https://site.test/a", position = 3)
        val bookmark = PageInfo(name = "书签", link = "https://site.test/b", favicon = "https://site.test/icon")
        doReturn(listOf(existing)).`when`(dao).getHomeShortcuts()

        assertEquals(1, dao.addHomeBookmarks(listOf(PageInfo(link = existing.link), bookmark, bookmark)))
        val inserted = mockingDetails(dao).invocations.single { it.method.name == "insertHomeShortcut" }
            .getArgument<HomeShortcut>(0)
        assertEquals("书签", inserted.name)
        assertEquals(bookmark.link, inserted.link)
        assertEquals(bookmark.favicon, inserted.favicon)
        assertEquals(4, inserted.position)
        assertNotEquals(bookmark.id, inserted.id)
    }

    @Test fun savingOnlyWritesShortcutsAndAStaleDraftLeavesTheNewListIntact() {
        val first = HomeShortcut("首页 A", "https://site.test/a", position = 0)
        val second = HomeShortcut("首页 B", "https://site.test/b", position = 1)
        val original = listOf(first, second)
        val edited = second.copy(name = "别名", link = "https://site.test/edited")
        doReturn(original).`when`(dao).getHomeShortcuts()

        assertTrue(dao.saveHomeShortcuts(original, listOf(edited)))
        verify(dao).insertHomeShortcuts(listOf(edited.copy(position = 0)))
        verify(dao).clearHomeShortcuts()
        assertFalse(mockingDetails(dao).invocations.any { it.method.name in setOf("editBookmark", "deleteBookmark") })

        clearInvocations(dao)
        doReturn(listOf(first)).`when`(dao).getHomeShortcuts()
        assertFalse(dao.saveHomeShortcuts(original, listOf(edited)))
        verify(dao, never()).clearHomeShortcuts()
    }
}
