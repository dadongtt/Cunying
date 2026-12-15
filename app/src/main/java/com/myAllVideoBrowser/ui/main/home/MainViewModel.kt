package com.myAllVideoBrowser.ui.main.home

import androidx.databinding.ObservableBoolean
import androidx.databinding.ObservableField
import androidx.lifecycle.viewModelScope
import com.myAllVideoBrowser.data.local.room.entity.HomeShortcut
import com.myAllVideoBrowser.data.local.room.entity.PageInfo
import com.myAllVideoBrowser.data.local.room.entity.VideoInfo
import com.myAllVideoBrowser.data.repository.TopPagesRepository
import com.myAllVideoBrowser.ui.main.base.BaseViewModel
import com.myAllVideoBrowser.ui.main.home.browser.BrowserServicesProvider
import com.myAllVideoBrowser.util.AppLogger
import com.myAllVideoBrowser.util.FaviconUtils
import com.myAllVideoBrowser.util.SingleLiveEvent
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import javax.inject.Inject

class MainViewModel @Inject constructor(
    private val topPagesRepository: TopPagesRepository,
) : BaseViewModel() {

    var browserServicesProvider: BrowserServicesProvider? = null

    val openedUrl = ObservableField<String?>()

    val openedText = ObservableField<String?>()

    val isBrowserCurrent = ObservableBoolean(false)

    val currentItem = ObservableField<Int>()

    val isWebViewAvailable = ObservableBoolean(true)

    val offScreenPageLimit = ObservableField(4)

    // pair - format:url
    val selectedFormatTitle = ObservableField<Pair<String, String>?>()

    val currentOriginal = ObservableField<String>()

    val downloadVideoEvent = SingleLiveEvent<VideoInfo>()

    data class DownloadedFile(val taskId: String?, val filename: String)
    val openDownloadedVideoEvent = SingleLiveEvent<DownloadedFile>()

    val openNavDrawerEvent = SingleLiveEvent<Boolean>()
    val videoListTopEvent = SingleLiveEvent<Unit>()
    val progressListTopEvent = SingleLiveEvent<Unit>()
    fun requestVideoListTop() { videoListTopEvent.value = Unit }
    val downloadFilterEvent = SingleLiveEvent<com.myAllVideoBrowser.util.downloaders.DownloadKind>()

    val bookmarksList = ObservableField<List<PageInfo>>(emptyList())
    val homeBookmarksList = ObservableField<List<HomeShortcut>>(emptyList())

    private val executorSingle = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        .also { addCloseable(it) }

    private val executorMoverSingle = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        .also { addCloseable(it) }

    override fun start() {
        updateTopPages()
    }

    override fun stop() = Unit

    fun bookmark(page: PageInfo, path: List<String>, alsoOnHome: Boolean, onResult: (List<String>?) -> Unit) {
        writeBookmarks(
            operation = { topPagesRepository.saveBookmark(page.copy(folderPath = path), alsoOnHome) },
            onResult = onResult,
        )
    }

    fun loadBookmarks() {
        viewModelScope.launch(executorMoverSingle) {
            try {
                publishBookmarks()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                AppLogger.stackTrace(error)
            }
        }
    }

    private suspend fun publishBookmarks() {
        val pages = topPagesRepository.getTopPages()
        val home = topPagesRepository.getHomeShortcuts()
        withContext(Dispatchers.Main) {
            bookmarksList.set(pages)
            homeBookmarksList.set(home)
        }
    }

    private fun updateTopPages() {
        loadBookmarks()
        viewModelScope.launch(executorSingle) {
            try {
                var changed = false
                topPagesRepository.updateLocalStorageFavicons().collect { pageInfo ->
                    val favicon = pageInfo.favicon ?: return@collect
                    withContext(executorMoverSingle) {
                        if (topPagesRepository.saveFavicon(pageInfo, favicon) > 0) changed = true
                    }
                }
                if (changed) withContext(executorMoverSingle) { publishBookmarks() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                AppLogger.stackTrace(error)
            }
        }
    }

    fun reorderBookmarks(bookmarks: List<PageInfo>, onResult: (Boolean) -> Unit) {
        val orders = bookmarks.map(PageInfo::order).sorted()
        writeBookmarks(
            operation = { topPagesRepository.reorderBookmarks(bookmarks.mapIndexed { index, page ->
                page.copy(order = orders[index])
            }) },
            onResult = { onResult(it != null) },
        )
    }

    fun deleteBookmarks(bookmarks: List<PageInfo>, onResult: (Boolean) -> Unit) {
        writeBookmarks(
            operation = { topPagesRepository.deleteBookmarks(bookmarks) },
            onResult = { onResult(it != null) },
        )
    }

    fun moveBookmarks(bookmarks: List<PageInfo>, path: List<String>, onResult: (Int?) -> Unit) {
        writeBookmarks(operation = { topPagesRepository.moveBookmarks(bookmarks, path) }, onResult = onResult)
    }

    fun addHomeBookmarks(bookmarks: List<PageInfo>, onResult: (Int?) -> Unit) {
        writeBookmarks(operation = { topPagesRepository.addHomeBookmarks(bookmarks) }, onResult = onResult)
    }

    fun saveHomeShortcuts(
        original: List<HomeShortcut>,
        edited: List<HomeShortcut>,
        onResult: (Boolean) -> Unit,
    ) {
        writeBookmarks(
            operation = { topPagesRepository.saveHomeShortcuts(original, edited) },
            onResult = { onResult(it == true) },
        )
    }

    enum class BookmarkChangeResult { SAVED, DUPLICATE, ERROR }

    fun changeBookmark(original: PageInfo, replacement: PageInfo, onResult: (BookmarkChangeResult) -> Unit) {
        writeBookmarks(
            operation = {
                val edited = replacement.copy(favicon = FaviconUtils.getFaviconUrl(replacement.link))
                if (topPagesRepository.editBookmark(original, edited) == 1) {
                    BookmarkChangeResult.SAVED
                } else if (topPagesRepository.getTopPages().any { it.link == replacement.link && it.id != original.id }) {
                    BookmarkChangeResult.DUPLICATE
                } else {
                    BookmarkChangeResult.ERROR
                }
            },
            onResult = { onResult(it ?: BookmarkChangeResult.ERROR) },
        )
    }

    private fun <T : Any> writeBookmarks(operation: suspend () -> T, onResult: (T?) -> Unit) {
        viewModelScope.launch(executorMoverSingle) {
            val result = try {
                operation().also { publishBookmarks() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                AppLogger.stackTrace(failure)
                null
            }
            withContext(Dispatchers.Main) { onResult(result) }
        }
    }
}
