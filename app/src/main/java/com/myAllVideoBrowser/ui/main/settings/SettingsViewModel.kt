package com.myAllVideoBrowser.ui.main.settings

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.appcompat.app.AppCompatDelegate
import androidx.databinding.ObservableBoolean
import androidx.databinding.ObservableField
import androidx.databinding.ObservableInt
import androidx.lifecycle.viewModelScope
import com.google.gson.Gson
import com.myAllVideoBrowser.R
import com.myAllVideoBrowser.data.local.room.entity.HistoryItem
import com.myAllVideoBrowser.data.repository.HistoryRepository
import com.myAllVideoBrowser.data.repository.TopPagesRepository
import com.myAllVideoBrowser.ui.main.base.BaseViewModel
import com.myAllVideoBrowser.util.AppLogger
import com.myAllVideoBrowser.util.FileUtil
import com.myAllVideoBrowser.util.SharedPrefHelper
import com.myAllVideoBrowser.util.SingleLiveEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import kotlin.math.max

enum class StorageType {
    SD, HIDDEN, HIDDEN_SD
}

//@OpenForTesting
class SettingsViewModel @Inject constructor(
    private val sharedPrefHelper: SharedPrefHelper,
    private val historyRepository: HistoryRepository,
    private val topPagesRepository: TopPagesRepository,
) :
    BaseViewModel() {
    val isAskRedirection = ObservableBoolean(false)
    val isSafeBrowsingEnabled = ObservableBoolean(sharedPrefHelper.isSafeBrowsingEnabled())
    val isRestoreBrowserSession = ObservableBoolean(sharedPrefHelper.restoreBrowserSession())
    val isConfirmExitEnabled = ObservableBoolean(sharedPrefHelper.isConfirmExitEnabled())
    fun setConfirmExitEnabled(enabled: Boolean) {
        sharedPrefHelper.setConfirmExitEnabled(enabled)
        isConfirmExitEnabled.set(enabled)
    }
    fun setRestoreBrowserSession(enabled: Boolean) {
        sharedPrefHelper.setRestoreBrowserSession(enabled)
        isRestoreBrowserSession.set(enabled)
    }

    fun setSafeBrowsingEnabled(enabled: Boolean) {
        sharedPrefHelper.setSafeBrowsingEnabled(enabled)
        isSafeBrowsingEnabled.set(enabled)
    }
    val addressBarMode = ObservableField(sharedPrefHelper.getAddressBarMode())
    fun setAddressBarMode(mode: com.myAllVideoBrowser.util.AddressBarMode) {
        sharedPrefHelper.setAddressBarMode(mode)
        addressBarMode.set(mode)
    }
    val showPageTopButton = ObservableBoolean(sharedPrefHelper.showPageTopButton())
    fun setShowPageTopButton(enabled: Boolean) {
        sharedPrefHelper.setShowPageTopButton(enabled)
        showPageTopButton.set(enabled)
    }
    val saveImageOnLongPress = ObservableBoolean(sharedPrefHelper.saveImageOnLongPress())
    fun setSaveImageOnLongPress(enabled: Boolean) {
        sharedPrefHelper.setSaveImageOnLongPress(enabled)
        saveImageOnLongPress.set(enabled)
    }
    val pageScrollWidth = ObservableInt(sharedPrefHelper.getPageScrollWidth())
    fun setPageScrollWidth(width: Int) {
        sharedPrefHelper.setPageScrollWidth(width)
        pageScrollWidth.set(sharedPrefHelper.getPageScrollWidth())
    }

    val regularThreadsCount = ObservableInt(sharedPrefHelper.getRegularDownloaderThreadCount())
    val m3u8ThreadsCount = ObservableInt(sharedPrefHelper.getM3u8DownloaderThreadCount())
    val videoDetectionTreshold = ObservableInt(sharedPrefHelper.getVideoDetectionTreshold())
    val storageType = ObservableField(StorageType.SD)

    val clearCookiesEvent = SingleLiveEvent<Void?>()
    val exportHistoryEvent = SingleLiveEvent<Unit>()
    val openImportHistoryEvent = SingleLiveEvent<Void?>()
    val importHistoryEvent = SingleLiveEvent<Boolean?>()
    val exportBookmarksEvent = SingleLiveEvent<Unit>()
    enum class ExportKind(val label: String) { HISTORY("浏览历史"), BOOKMARKS("书签") }
    data class ExportResult(val kind: ExportKind, val fileName: String = "", val error: String? = null)
    val exportResultEvent = SingleLiveEvent<ExportResult>()
    val isExporting = ObservableBoolean(false)
    private var exportJob: Job? = null
    val openImportBookmarksEvent = SingleLiveEvent<Void?>()
    data class BookmarkImportResult(val count: Int? = null, val error: Int? = null)
    val importBookmarksEvent = SingleLiveEvent<BookmarkImportResult>()
    val openVideoFolderEvent = SingleLiveEvent<Void?>()
    val openAdBlockSettingsEvent = SingleLiveEvent<Unit?>()
    val isDesktopMode = ObservableBoolean(false)
    val isDarkMode = ObservableBoolean(sharedPrefHelper.isDarkMode())
    val isAutoDarkMode = ObservableBoolean(sharedPrefHelper.isAutoTheme())
    val isLockPortrait = ObservableBoolean(false)
    val isCheckIfEveryRequestOnM3u8 = ObservableBoolean(true)
    val isCheckOnAudio = ObservableBoolean(true)
    val isForceStreamDownloading = ObservableBoolean(false)
    val isForceStreamDetection = ObservableBoolean(false)
    val isAlwaysRemuxRegularDownloads = ObservableBoolean(false)
    val isRemuxOnlyLiveRegularDownloads = ObservableBoolean(false)
    val isInterruptIntreceptedResources = ObservableBoolean(false)
    val isUseLegacyM3u8Detection = ObservableBoolean(false)
    val isAdBlockOn = ObservableBoolean(sharedPrefHelper.getIsAdBlockOn())
    val isPageAdCleanupEnabled = ObservableBoolean(sharedPrefHelper.isPageAdCleanupEnabled())
    val isPrerollSkipEnabled = ObservableBoolean(sharedPrefHelper.isPrerollSkipEnabled())
    val isAutomaticDirectCompatibilityEnabled = ObservableBoolean(sharedPrefHelper.isAutomaticDirectCompatibilityEnabled())

    fun setAutomaticDirectCompatibilityEnabled(enabled: Boolean) {
        sharedPrefHelper.setAutomaticDirectCompatibilityEnabled(enabled)
        isAutomaticDirectCompatibilityEnabled.set(enabled)
    }

    fun setPageAdCleanupEnabled(enabled: Boolean) {
        sharedPrefHelper.setPageAdCleanupEnabled(enabled)
        isPageAdCleanupEnabled.set(enabled)
    }

    fun setPrerollSkipEnabled(enabled: Boolean) {
        sharedPrefHelper.setPrerollSkipEnabled(enabled)
        isPrerollSkipEnabled.set(enabled)
    }

    fun adBlockHost(url: String?): String = url?.let(android.net.Uri::parse)
        ?.takeIf { it.scheme == "http" || it.scheme == "https" }
        ?.host?.lowercase(java.util.Locale.ROOT).orEmpty()

    fun isAdBlockPausedForHost(host: String) = sharedPrefHelper.isAdBlockPausedForHost(host)

    fun setAdBlockPausedForHost(host: String, paused: Boolean) {
        sharedPrefHelper.setAdBlockPausedForHost(host, paused)
    }

    fun shouldBlockAds(host: String) = isAdBlockOn.get() && !isAdBlockPausedForHost(host)
    val isDownloadSubtitles = ObservableBoolean(false)
    val queueSize = ObservableInt(sharedPrefHelper.getMaxSimultaneousDownloads())
    private val isShowVideoActionButton = ObservableBoolean(true)
    val showQuickPageDownload = ObservableBoolean(sharedPrefHelper.showQuickPageDownload())

    fun setShowQuickPageDownload(enabled: Boolean) {
        sharedPrefHelper.setShowQuickPageDownload(enabled)
        showQuickPageDownload.set(enabled)
    }

    private val isCheckEveryRequestOnVideo = ObservableBoolean(true)
    private val isFindVideoByUrl = ObservableBoolean(true)

    override fun start() {
        refreshTheme()
        viewModelScope.launch(Dispatchers.IO) {
            val simDownloadsCount = sharedPrefHelper.getMaxSimultaneousDownloads()
            val useLegacy = sharedPrefHelper.getIsUseYoutubedlpM3u8Detection()
            val alwaysRemux = sharedPrefHelper.getIsProcessDownloadFfmpeg()
            val remuxOnlyLive = sharedPrefHelper.getIsProcessOnlyLiveDownloadFfmpeg()
            val forceStreamDownload = sharedPrefHelper.getIsForceStreamDownload()
            val forceStreamDetect = sharedPrefHelper.getIsForceStreamDetection()
            val interruptIntercepted = sharedPrefHelper.getIsInterruptInterceptedResources()
            val checkEveryM3u8 = sharedPrefHelper.getIsCheckEveryOnM3u8()
            val isDesktop = sharedPrefHelper.getIsDesktop()
            val showVideoAction = sharedPrefHelper.isShowActionButton()
            val checkEveryVideo = sharedPrefHelper.isCheckEveryRequestOnVideo()
            val findVideoByUrl = sharedPrefHelper.isFindVideoByUrl()
            val regularThreads = sharedPrefHelper.getRegularDownloaderThreadCount()
            val m3u8Threads = sharedPrefHelper.getM3u8DownloaderThreadCount()
            val checkOnAudio = sharedPrefHelper.getIsCheckOnAudio()
            val videoTreshold = sharedPrefHelper.getVideoDetectionTreshold()
            val lockPortrait = sharedPrefHelper.getIsLockPortrait()
            val askRedirection = sharedPrefHelper.getIsAskRedirection()
            val downloadSubtitles = sharedPrefHelper.getIsDownloadSubtitles()

            val isExternal = sharedPrefHelper.getIsExternalUse()
            val isAppDir = sharedPrefHelper.getIsAppDirUse()
            val sType = if (isExternal && !isAppDir) {
                StorageType.SD
            } else if (isAppDir && isExternal) {
                StorageType.HIDDEN_SD
            } else {
                StorageType.HIDDEN
            }

            withContext(Dispatchers.Main) {
                queueSize.set(simDownloadsCount)
                isUseLegacyM3u8Detection.set(useLegacy)
                isAlwaysRemuxRegularDownloads.set(alwaysRemux)
                isRemuxOnlyLiveRegularDownloads.set(remuxOnlyLive)
                isForceStreamDownloading.set(forceStreamDownload)
                isForceStreamDetection.set(forceStreamDetect)
                isInterruptIntreceptedResources.set(interruptIntercepted)
                isCheckIfEveryRequestOnM3u8.set(checkEveryM3u8)
                isDesktopMode.set(isDesktop)
                isShowVideoActionButton.set(showVideoAction)
                isCheckEveryRequestOnVideo.set(checkEveryVideo)
                isFindVideoByUrl.set(findVideoByUrl)
                regularThreadsCount.set(regularThreads)
                m3u8ThreadsCount.set(m3u8Threads)
                isCheckOnAudio.set(checkOnAudio)
                videoDetectionTreshold.set(videoTreshold)
                isLockPortrait.set(lockPortrait)
                isAskRedirection.set(askRedirection)
                storageType.set(sType)
                isDownloadSubtitles.set(downloadSubtitles)
            }
        }
    }

    override fun stop() {
    }

    fun setIsAskRedirection(isAsk: Boolean) {
        if (isAskRedirection.get() != isAsk) {
            isAskRedirection.set(isAsk)
            viewModelScope.launch(Dispatchers.IO) {
                sharedPrefHelper.setIsAskRedirection(isAsk)
            }
        }
    }

    fun setUseLegacyM3u8Detection(isTurnedOn: Boolean) {
        isUseLegacyM3u8Detection.set(isTurnedOn)
        viewModelScope.launch(Dispatchers.IO) {
            sharedPrefHelper.setIsUseLegacyM3u8Detection(isTurnedOn)
        }
    }

    fun setIsRemuxOnlyLiveRegularDownloads(isTurnedOn: Boolean) {
        isRemuxOnlyLiveRegularDownloads.set(isTurnedOn)
        viewModelScope.launch(Dispatchers.IO) {
            sharedPrefHelper.setIsProcessOnlyLiveDownloadFfmpeg(isTurnedOn)
        }
    }

    fun setIsRemuxOnlyRegularDownloads(isTurnedOn: Boolean) {
        isAlwaysRemuxRegularDownloads.set(isTurnedOn)
        viewModelScope.launch(Dispatchers.IO) {
            sharedPrefHelper.setIsProcessDownloadFfmpeg(isTurnedOn)
        }
    }


    fun setForceStreamDownloading(isTurnedOn: Boolean) {
        isForceStreamDownloading.set(isTurnedOn)
        viewModelScope.launch(Dispatchers.IO) {
            sharedPrefHelper.setIsForceStreamDownload(isTurnedOn)
        }
    }

    fun setForceStreamDetection(isTurnedOn: Boolean) {
        isForceStreamDetection.set(isTurnedOn)
        viewModelScope.launch(Dispatchers.IO) {
            sharedPrefHelper.setIsForceStreamDetection(isTurnedOn)
        }
    }

    fun setIsLockPortrait(isLock: Boolean) {
        isLockPortrait.set(isLock)
        viewModelScope.launch(Dispatchers.IO) {
            sharedPrefHelper.setIsLockPortrait(isLock)
        }
    }

    fun clearCookies() {
        clearCookiesEvent.call()
    }

    fun setIsInterruptInterceptedResources(isTurnedOn: Boolean) {
        isInterruptIntreceptedResources.set(isTurnedOn)
        viewModelScope.launch(Dispatchers.IO) {
            sharedPrefHelper.setIsInterruptInterceptedResources(isTurnedOn)
        }
    }


    fun openVideoFolder() {
        openVideoFolderEvent.call()
    }

    fun openAdBlockSettings() {
        openAdBlockSettingsEvent.call()
    }

    fun getIsFindVideoByUrl(): ObservableBoolean {
        return isFindVideoByUrl
    }

    fun setIsFindVideoByUrl(isFind: Boolean) {
        isFindVideoByUrl.set(isFind)
        viewModelScope.launch(Dispatchers.IO) {
            sharedPrefHelper.saveIsFindByUrl(isFind)
        }
    }

    fun setIsCheckIfEveryUrlOnM3u8(isCheck: Boolean) {
        isCheckIfEveryRequestOnM3u8.set(isCheck)
        viewModelScope.launch(Dispatchers.IO) {
            sharedPrefHelper.saveIsCheckEveryOnM3u8(isCheck)
        }
    }

    fun setIsCheckOnAudio(isCheck: Boolean) {
        isCheckOnAudio.set(isCheck)
        viewModelScope.launch(Dispatchers.IO) {
            sharedPrefHelper.saveIsCheckOnAudio(isCheck)
        }
    }

    fun setIsAutoTheme(isChecked: Boolean) {
        if (isAutoDarkMode.get() == isChecked) return
        // SharedPreferences.apply updates memory immediately and writes to disk asynchronously.
        // Persist before applying the mode, since applying it can recreate the activity.
        sharedPrefHelper.setIsAutoTheme(isChecked)
        refreshTheme()
    }

    fun setIsDarkMode(isDark: Boolean) {
        if (isAutoDarkMode.get()) return
        sharedPrefHelper.setIsDarkMode(isDark)
        refreshTheme()
    }

    fun getIsCheckEveryRequestOnMp4Video(): ObservableBoolean {
        return isCheckEveryRequestOnVideo
    }

    fun setIsCheckEveryRequestOnVideo(isCheck: Boolean) {
        isCheckEveryRequestOnVideo.set(isCheck)
        viewModelScope.launch(Dispatchers.IO) {
            sharedPrefHelper.saveIsCheck(isCheck)
        }
    }

    fun setIsDesktopMode(isDesktop: Boolean) {
        isDesktopMode.set(isDesktop)
        viewModelScope.launch(Dispatchers.IO) {
            sharedPrefHelper.saveIsDesktop(isDesktop)
        }
    }

    fun getVideoButtonState(): ObservableBoolean {
        return isShowVideoActionButton
    }

    fun setShowVideoActionButtonOn() {
        isShowVideoActionButton.set(true)
        viewModelScope.launch(Dispatchers.IO) {
            sharedPrefHelper.setIsShowActionButton(true)
        }
    }

    fun setShowVideoActionButtonOff() {
        isShowVideoActionButton.set(false)
        viewModelScope.launch(Dispatchers.IO) {
            sharedPrefHelper.setIsShowActionButton(false)
        }
    }

    fun setIsAdBlockOn(isOn: Boolean) {
        sharedPrefHelper.setIsAdBlockOn(isOn)
        isAdBlockOn.set(isOn)
    }

    fun setIsDownloadSubtitles(isDownload: Boolean) {
        isDownloadSubtitles.set(isDownload)
        viewModelScope.launch(Dispatchers.IO) {
            sharedPrefHelper.setIsDownloadSubtitles(isDownload)
        }
    }

    private fun refreshTheme() {
        isAutoDarkMode.set(sharedPrefHelper.isAutoTheme())
        isDarkMode.set(sharedPrefHelper.isDarkMode())
        AppCompatDelegate.setDefaultNightMode(sharedPrefHelper.getThemeNightMode())
    }

    private var simThreadsJob: Job? = null
    fun setSimulationsCount(count: Int) {
        val simDownloadsCount = count.coerceIn(1, 8)

        queueSize.set(simDownloadsCount)

        simThreadsJob?.cancel()
        simThreadsJob = viewModelScope.launch(Dispatchers.IO) {
            delay(10)
            sharedPrefHelper.setMaxSimultaneousDownloads(simDownloadsCount)
        }
    }

    private var m3u8ThreadsJob: Job? = null
    fun setM3u8ThreadsCount(progress: Int) {
        val finalCount = progress.coerceIn(1, 16)
        m3u8ThreadsCount.set(finalCount)

        m3u8ThreadsJob?.cancel()
        m3u8ThreadsJob = viewModelScope.launch(Dispatchers.IO) {
            delay(10)
            sharedPrefHelper.setM3u8DownloaderThreadCount(finalCount)
        }
    }

    private var regularThreadsJob: Job? = null
    fun setRegularThreadsCount(progress: Int) {
        val finalCount = max(1, progress)
        regularThreadsCount.set(finalCount)

        regularThreadsJob?.cancel()
        regularThreadsJob = viewModelScope.launch(Dispatchers.IO) {
            delay(10)
            sharedPrefHelper.setRegularDownloaderThreadCount(finalCount)
        }
    }

    fun setDownloadsFolderSdCard() {
        FileUtil.IS_APP_DATA_DIR_USE = false
        FileUtil.IS_EXTERNAL_STORAGE_USE = true

        storageType.set(StorageType.SD)
        viewModelScope.launch(Dispatchers.IO) {
            sharedPrefHelper.setIsExternalUse(true)
            sharedPrefHelper.setIsAppDirUse(false)
        }
    }

    fun setDownloadsFolderHidden() {
        FileUtil.IS_APP_DATA_DIR_USE = true
        FileUtil.IS_EXTERNAL_STORAGE_USE = false

        storageType.set(StorageType.HIDDEN)
        viewModelScope.launch(Dispatchers.IO) {
            sharedPrefHelper.setIsExternalUse(false)
            sharedPrefHelper.setIsAppDirUse(true)
        }
    }

    fun setDownloadsFolderHiddenSdCard() {
        FileUtil.IS_APP_DATA_DIR_USE = true
        FileUtil.IS_EXTERNAL_STORAGE_USE = true

        storageType.set(StorageType.HIDDEN_SD)
        viewModelScope.launch(Dispatchers.IO) {
            sharedPrefHelper.setIsExternalUse(true)
            sharedPrefHelper.setIsAppDirUse(true)
        }
    }

    private var videoDetectionJob: Job? = null
    fun setVideoDetectionTreshold(progress: Int) {
        val finalResult = max(0, progress)
        videoDetectionTreshold.set(finalResult)

        videoDetectionJob?.cancel()
        videoDetectionJob = viewModelScope.launch(Dispatchers.IO) {
            delay(10)
            sharedPrefHelper.setVideoDetectionTreshold(finalResult)
        }
    }

    fun exportHistory() {
        if (isExporting.get()) return
        isExporting.set(true)
        exportHistoryEvent.value = Unit
    }

    fun exportPickerFailed(kind: ExportKind, error: Exception) {
        isExporting.set(false)
        exportResultEvent.value = ExportResult(kind, error = error.message ?: "无法打开保存窗口")
    }

    /** Only a URI returned by CreateDocument is written; cancelling never reads or exports data. */
    fun writeExport(kind: ExportKind, uri: Uri?, resolver: ContentResolver): Job? {
        if (exportJob?.isActive == true) return null
        if (uri == null) { isExporting.set(false); return null }
        isExporting.set(true)
        return viewModelScope.launch(Dispatchers.IO) {
            try {
                val items = when (kind) {
                    ExportKind.HISTORY -> historyRepository.getAllHistory().blockingFirst()
                    ExportKind.BOOKMARKS -> topPagesRepository.getBookmarkBackup()
                }
                checkNotNull(resolver.openOutputStream(uri, "wt")) { "无法写入所选文件" }
                    .bufferedWriter(Charsets.UTF_8).use { Gson().toJson(items, it) }
                val name = runCatching {
                    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                        if (it.moveToFirst()) it.getString(0) else null
                    }
                }.getOrNull().orEmpty()
                exportResultEvent.postValue(ExportResult(kind, name))
            } catch (error: Exception) {
                // This document was just created by the save picker, not an existing media file.
                runCatching { DocumentsContract.deleteDocument(resolver, uri) }
                if (error is kotlinx.coroutines.CancellationException) throw error
                com.myAllVideoBrowser.util.AppLogger.stackTrace(error)
                exportResultEvent.postValue(ExportResult(kind, error = error.message ?: "写入失败"))
            } finally {
                isExporting.set(false)
            }
        }.also { exportJob = it }
    }

    fun openImportHistory() {
        openImportHistoryEvent.call()
    }

    fun importHistory(items: List<HistoryItem>) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                historyRepository.bulkSaveHistory(items)
                importHistoryEvent.postValue(true)
            } catch (e: Throwable) {
                com.myAllVideoBrowser.util.AppLogger.stackTrace(e)
                importHistoryEvent.postValue(false)
            }
        }
    }

    fun exportBookmarks() {
        if (isExporting.get()) return
        isExporting.set(true)
        exportBookmarksEvent.value = Unit
    }

    fun openImportBookmarks() {
        openImportBookmarksEvent.call()
    }

    fun importBookmarks(uri: Uri, resolver: ContentResolver) = viewModelScope.launch(Dispatchers.IO) {
        var stage = "read"
        try {
            val contents = checkNotNull(resolver.openInputStream(uri)).bufferedReader(Charsets.UTF_8).use {
                it.readText()
            }
            stage = "parse"
            val source = BookmarkImport.parse(contents)
            if (source.isHtml && source.pages.isEmpty()) {
                AppLogger.w("书签导入失败 stage=parse error=no_web_bookmarks")
                importBookmarksEvent.postValue(BookmarkImportResult(error = R.string.bookmarks_import_no_links))
                return@launch
            }
            stage = "save"
            val result = if (source.isHtml) {
                BookmarkImportResult(count = topPagesRepository.appendImportedBookmarks(source.pages))
            } else {
                topPagesRepository.restoreBookmarks(source.pages, source.homeShortcuts)
                BookmarkImportResult(count = source.pages.size)
            }
            importBookmarksEvent.postValue(result)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            AppLogger.w("书签导入失败 stage=$stage error=${error.javaClass.simpleName}")
            importBookmarksEvent.postValue(
                BookmarkImportResult(error = if (error is BookmarkImport.UnsupportedFormat) {
                    R.string.bookmarks_import_invalid_format
                } else {
                    R.string.bookmarks_imported_error
                })
            )
        }
    }
}
