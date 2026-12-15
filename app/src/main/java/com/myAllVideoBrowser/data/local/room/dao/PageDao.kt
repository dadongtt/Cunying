package com.myAllVideoBrowser.data.local.room.dao

import androidx.room.*
import com.myAllVideoBrowser.data.local.model.BookmarkBackup
import com.myAllVideoBrowser.data.local.room.entity.HomeShortcut
import com.myAllVideoBrowser.data.local.room.entity.PageInfo
import java.util.UUID

@Dao
interface PageDao {

    @Query("SELECT * FROM PageInfo ORDER BY `order` ASC")
    fun getPageInfos(): List<PageInfo>

    @Query("SELECT * FROM PageInfo WHERE link = :link")
    fun getBookmark(link: String): PageInfo?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insertBookmark(bookmark: PageInfo): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun replaceImportedBookmark(bookmark: PageInfo)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insertNewBookmarks(bookmarks: List<PageInfo>): List<Long>

    @Query("SELECT MAX(`order`) FROM PageInfo")
    fun lastBookmarkOrder(): Int?

    @Query("UPDATE PageInfo SET folderPath = :path WHERE link = :link AND folderPath IS NULL")
    fun assignImportedFolder(link: String, path: List<String>): Int

    @Transaction
    fun appendImportedBookmarks(bookmarks: List<PageInfo>): Int {
        val last = lastBookmarkOrder() ?: -1
        require(last.toLong() + bookmarks.size <= Int.MAX_VALUE)
        val ordered = bookmarks.mapIndexed { index, page -> page.copy(order = last + index + 1) }
        val inserted = insertNewBookmarks(ordered)
        return ordered.indices.sumOf { index ->
            val page = ordered[index]
            when {
                inserted[index] != -1L -> 1
                !page.folderPath.isNullOrEmpty() -> assignImportedFolder(page.link, page.folderPath)
                else -> 0
            }
        }
    }

    @Transaction
    fun restoreBookmarks(bookmarks: List<PageInfo>, shortcuts: List<HomeShortcut>) {
        for (bookmark in bookmarks) {
            val existing = getBookmark(bookmark.link)
            replaceImportedBookmark(bookmark.copy(
                id = existing?.id ?: bookmark.id,
                folderPath = bookmark.folderPath ?: existing?.folderPath,
                homeOrder = null,
            ))
        }
        appendHomeShortcuts(shortcuts.sortedBy(HomeShortcut::position))
    }

    @Transaction
    fun saveBookmark(bookmark: PageInfo, alsoOnHome: Boolean): List<String> {
        val existing = getBookmark(bookmark.link)
        if (existing == null) {
            insertBookmark(bookmark.copy(order = (lastBookmarkOrder() ?: -1) + 1))
        }
        if (alsoOnHome) addHomeBookmarks(listOf(bookmark))
        return (existing ?: bookmark).folderPath.orEmpty()
    }

    @Query("UPDATE PageInfo SET favicon = :favicon WHERE link = :link AND id = :id AND favicon IS NULL")
    fun saveFavicon(link: String, id: String, favicon: String): Int

    @Query("UPDATE OR IGNORE PageInfo SET link = :link, name = :name, favicon = CASE WHEN link = :link THEN favicon ELSE :favicon END WHERE link = :oldLink AND id = :id")
    fun editBookmark(oldLink: String, id: String, link: String, name: String, favicon: String?): Int

    @Query("DELETE FROM PageInfo WHERE link = :link AND id = :id")
    fun deleteBookmark(link: String, id: String)

    @Transaction
    fun deleteBookmarks(bookmarks: List<PageInfo>) {
        bookmarks.forEach { deleteBookmark(it.link, it.id) }
    }

    @Query("UPDATE PageInfo SET `order` = :order WHERE link = :link AND id = :id")
    fun updateBookmarkOrder(link: String, id: String, order: Int)

    @Transaction
    fun reorderBookmarks(bookmarks: List<PageInfo>) {
        bookmarks.forEach { updateBookmarkOrder(it.link, it.id, it.order) }
    }

    @Query("UPDATE PageInfo SET folderPath = :path WHERE link = :link AND id = :id AND folderPath IS NOT :path")
    fun updateBookmarkFolder(link: String, id: String, path: List<String>): Int

    @Transaction
    fun moveBookmarks(bookmarks: List<PageInfo>, path: List<String>): Int =
        bookmarks.sumOf { updateBookmarkFolder(it.link, it.id, path) }

    @Query("SELECT * FROM HomeShortcut ORDER BY position, link")
    fun getHomeShortcuts(): List<HomeShortcut>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insertHomeShortcut(shortcut: HomeShortcut): Long

    @Insert
    fun insertHomeShortcuts(shortcuts: List<HomeShortcut>)

    @Query("DELETE FROM HomeShortcut")
    fun clearHomeShortcuts()

    @Transaction
    fun seedBookmarks(bookmarks: List<PageInfo>) {
        insertNewBookmarks(bookmarks)
        appendHomeShortcuts(bookmarks.map { HomeShortcut.fromBookmark(it) })
    }

    @Transaction
    fun addHomeBookmarks(bookmarks: List<PageInfo>): Int =
        appendHomeShortcuts(bookmarks.map { HomeShortcut.fromBookmark(it) })

    private fun appendHomeShortcuts(shortcuts: List<HomeShortcut>): Int {
        val current = getHomeShortcuts()
        val links = current.mapTo(mutableSetOf(), HomeShortcut::link)
        var position = current.lastOrNull()?.position ?: -1
        var added = 0
        for (shortcut in shortcuts) {
            if (!links.add(shortcut.link)) continue
            val nextPosition = Math.addExact(position, 1)
            if (insertHomeShortcut(shortcut.copy(position = nextPosition, id = UUID.randomUUID().toString())) != -1L) {
                position = nextPosition
                added++
            }
        }
        return added
    }

    @Transaction
    fun saveHomeShortcuts(original: List<HomeShortcut>, edited: List<HomeShortcut>): Boolean {
        if (getHomeShortcuts() != original) return false
        clearHomeShortcuts()
        insertHomeShortcuts(edited.mapIndexed { index, shortcut -> shortcut.copy(position = index) })
        return true
    }

    @Transaction
    fun getBookmarkBackup() = BookmarkBackup(getPageInfos(), getHomeShortcuts())
}
