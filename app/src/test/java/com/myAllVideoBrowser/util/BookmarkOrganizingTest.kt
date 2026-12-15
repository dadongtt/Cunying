package com.myAllVideoBrowser.util

import com.myAllVideoBrowser.data.local.room.entity.BookmarkFolderPathConverter
import com.myAllVideoBrowser.data.local.room.entity.PageInfo
import com.myAllVideoBrowser.ui.component.adapter.BookmarkRow
import com.myAllVideoBrowser.ui.component.adapter.bookmarkFolderPaths
import com.myAllVideoBrowser.ui.component.adapter.bookmarkRows
import com.myAllVideoBrowser.ui.component.adapter.searchBookmarks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BookmarkOrganizingTest {
    private val root = PageInfo(name = "Android help", link = "https://site.test")
    private val deep = PageInfo(
        name = "相册",
        link = "https://photos.test/a",
        folderPath = listOf("收藏", "参考资料"),
        homeOrder = 4,
    )
    private val sibling = PageInfo(
        name = "工作手册",
        link = "https://work.test/guide",
        folderPath = listOf("收藏", "工作"),
    )
    private val pages = listOf(root, deep, sibling)

    @Test fun searchesAcrossFoldersByNameAddressOrFolder() {
        assertEquals(listOf(root.link), searchBookmarks(pages, "  ANDROID  ").map(PageInfo::link))
        assertEquals(listOf(deep.link), searchBookmarks(pages, "photos.test").map(PageInfo::link))
        assertEquals(listOf(deep.link, sibling.link), searchBookmarks(pages, "收藏").map(PageInfo::link))
        assertEquals(deep.folderPath, searchBookmarks(pages, "相册").single().folderPath)
        assertEquals(emptyList<PageInfo>(), searchBookmarks(pages, "不存在"))
    }

    @Test fun includesRootAndEveryParentAsMoveDestinations() {
        assertEquals(
            listOf(emptyList(), listOf("收藏"), listOf("收藏", "参考资料"), listOf("收藏", "工作")),
            bookmarkFolderPaths(pages),
        )
        assertEquals(listOf(BookmarkRow.Folder("收藏"), BookmarkRow.Link(root)), bookmarkRows(pages, emptyList()))
    }

    @Test fun explicitRootRemainsDistinctFromAnUnassignedFolderOnImport() {
        val converter = BookmarkFolderPathConverter()
        assertNull(converter.toJson(null))
        assertNull(converter.fromJson(null))
        assertEquals("[]", converter.toJson(emptyList()))
        assertEquals(emptyList<String>(), converter.fromJson("[]"))
        assertEquals(deep.folderPath, converter.fromJson(converter.toJson(deep.folderPath)))
    }
}
