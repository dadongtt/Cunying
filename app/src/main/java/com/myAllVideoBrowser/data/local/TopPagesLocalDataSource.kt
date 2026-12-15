package com.myAllVideoBrowser.data.local

import android.net.Uri
import com.myAllVideoBrowser.data.local.model.BookmarkBackup
import com.myAllVideoBrowser.data.local.room.dao.PageDao
import com.myAllVideoBrowser.data.local.room.entity.HomeShortcut
import com.myAllVideoBrowser.data.local.room.entity.PageInfo
import com.myAllVideoBrowser.data.repository.TopPagesRepository
import com.myAllVideoBrowser.util.SharedPrefHelper
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class TopPagesLocalDataSource @Inject constructor(
    private val pageDao: PageDao,
    private val sharedPrefHelper: SharedPrefHelper
) : TopPagesRepository {

    override suspend fun getTopPages(): List<PageInfo> {
        if (!sharedPrefHelper.getIsFirstStart()) return pageDao.getPageInfos()
        return synchronized(this) {
            val pages = pageDao.getPageInfos()
            if (!sharedPrefHelper.getIsFirstStart()) return@synchronized pages
            val initialized = if (pages.isEmpty()) {
                pageDao.seedBookmarks(getDefaultBookmarks())
                pageDao.getPageInfos()
            } else {
                pages
            }
            sharedPrefHelper.setIsFirstStart(false)
            initialized
        }
    }

    override fun getHomeShortcuts() = pageDao.getHomeShortcuts()

    override suspend fun getBookmarkBackup(): BookmarkBackup {
        if (sharedPrefHelper.getIsFirstStart()) getTopPages()
        return pageDao.getBookmarkBackup()
    }

    override fun saveBookmark(page: PageInfo, alsoOnHome: Boolean) = pageDao.saveBookmark(page, alsoOnHome)

    override fun saveFavicon(page: PageInfo, favicon: String): Int =
        pageDao.saveFavicon(page.link, page.id, favicon)

    override fun appendImportedBookmarks(pageInfos: List<PageInfo>): Int = pageDao.appendImportedBookmarks(pageInfos)

    override fun restoreBookmarks(pages: List<PageInfo>, shortcuts: List<HomeShortcut>) =
        pageDao.restoreBookmarks(pages, shortcuts)

    override fun editBookmark(original: PageInfo, replacement: PageInfo): Int =
        pageDao.editBookmark(original.link, original.id, replacement.link, replacement.name, replacement.favicon)

    override fun reorderBookmarks(pages: List<PageInfo>) = pageDao.reorderBookmarks(pages)

    override fun moveBookmarks(pages: List<PageInfo>, path: List<String>): Int = pageDao.moveBookmarks(pages, path)

    override fun deleteBookmarks(pages: List<PageInfo>) = pageDao.deleteBookmarks(pages)

    override fun addHomeBookmarks(pages: List<PageInfo>): Int = pageDao.addHomeBookmarks(pages)

    override fun saveHomeShortcuts(original: List<HomeShortcut>, edited: List<HomeShortcut>): Boolean =
        pageDao.saveHomeShortcuts(original, edited)

    override suspend fun updateLocalStorageFavicons(): Flow<PageInfo> {
        throw NotImplementedError("NO NEED, HANDLED BY REPO")
    }

    private fun getDefaultBookmarks(): List<PageInfo> {
        val defaultList = arrayListOf<PageInfo>()

        defaultList.add(PageInfo(link = "https://adblock-tester.com"))
        defaultList.add(PageInfo(link = "https://dnscrypt.info/public-servers"))
        defaultList.add(PageInfo(link = "https://ipleak.net"))

        defaultList.add(PageInfo(link = "https://www.imdb.com"))
        defaultList.add(PageInfo(link = "https://www.dailymotion.com"))
        defaultList.add(PageInfo(link = "https://www.instagram.com"))
        defaultList.add(PageInfo(link = "https://www.twitter.com"))
        defaultList.add(PageInfo(link = "https://www.pinterest.com/videos"))
        defaultList.add(PageInfo(link = "https://www.twitch.tv"))

        return defaultList.mapIndexed { index, page ->
            page.name = Uri.parse(page.link).host.toString()
            page.copy(order = index)
        }
    }
}
