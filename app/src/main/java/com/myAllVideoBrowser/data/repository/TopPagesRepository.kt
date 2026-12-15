package com.myAllVideoBrowser.data.repository

import com.myAllVideoBrowser.data.local.model.BookmarkBackup
import com.myAllVideoBrowser.data.local.room.entity.HomeShortcut
import com.myAllVideoBrowser.data.local.room.entity.PageInfo
import com.myAllVideoBrowser.di.qualifier.LocalData
import com.myAllVideoBrowser.util.FaviconUtils
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import javax.inject.Inject
import javax.inject.Singleton

interface TopPagesRepository {
    suspend fun getTopPages(): List<PageInfo>

    fun getHomeShortcuts(): List<HomeShortcut>

    suspend fun getBookmarkBackup(): BookmarkBackup

    fun saveBookmark(page: PageInfo, alsoOnHome: Boolean): List<String>

    fun saveFavicon(page: PageInfo, favicon: String): Int

    fun appendImportedBookmarks(pageInfos: List<PageInfo>): Int

    fun restoreBookmarks(pages: List<PageInfo>, shortcuts: List<HomeShortcut>)

    fun editBookmark(original: PageInfo, replacement: PageInfo): Int

    fun reorderBookmarks(pages: List<PageInfo>)

    fun moveBookmarks(pages: List<PageInfo>, path: List<String>): Int

    fun deleteBookmarks(pages: List<PageInfo>)

    fun addHomeBookmarks(pages: List<PageInfo>): Int

    fun saveHomeShortcuts(original: List<HomeShortcut>, edited: List<HomeShortcut>): Boolean

    suspend fun updateLocalStorageFavicons(): Flow<PageInfo>
}

@Singleton
class TopPagesRepositoryImpl @Inject constructor(
    @param:LocalData private val localDataSource: TopPagesRepository
) : TopPagesRepository by localDataSource {

    // Returns flow of updated elements
    override suspend fun updateLocalStorageFavicons(): Flow<PageInfo> = flow {
        val pages = localDataSource.getTopPages()
        for (page in pages) {
            if (page.favicon == null) {
                val faviconUrl = FaviconUtils.getFaviconUrl(page.link)

                // The ViewModel merges this hint into the current row on its write queue.
                // Saving this old snapshot here could restore a deleted/edited bookmark.
                emit(page.copy(favicon = faviconUrl))
            }
        }

    }
}
