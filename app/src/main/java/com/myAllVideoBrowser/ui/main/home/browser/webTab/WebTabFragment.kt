package com.myAllVideoBrowser.ui.main.home.browser.webTab

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.view.isVisible
import androidx.databinding.Observable
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.withResumed
import androidx.webkit.URLUtilCompat
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.myAllVideoBrowser.ui.main.progress.ProgressViewModel
import com.myAllVideoBrowser.R
import com.myAllVideoBrowser.data.local.room.entity.HistoryItem
import com.myAllVideoBrowser.data.local.room.entity.PageInfo
import com.myAllVideoBrowser.data.local.room.entity.VideFormatEntityList
import com.myAllVideoBrowser.data.local.room.entity.VideoFormatEntity
import com.myAllVideoBrowser.data.local.room.entity.VideoInfo
import com.myAllVideoBrowser.databinding.FragmentWebTabBinding
import com.myAllVideoBrowser.ui.component.adapter.SuggestionTabListener
import com.myAllVideoBrowser.ui.component.adapter.TabSuggestionAdapter
import com.myAllVideoBrowser.ui.component.adapter.DownloadTabListener
import com.myAllVideoBrowser.ui.component.adapter.bookmarkFolderPaths
import com.myAllVideoBrowser.ui.component.adapter.bookmarkPathLabel
import com.myAllVideoBrowser.ui.component.widget.DownloadFeedbackView
import com.myAllVideoBrowser.ui.component.widget.NestedWebView
import com.myAllVideoBrowser.ui.main.home.browser.BaseWebTabFragment
import com.myAllVideoBrowser.ui.main.home.browser.BrowserFragment
import com.myAllVideoBrowser.ui.main.home.browser.BrowserListener
import com.myAllVideoBrowser.ui.main.home.browser.CurrentTabIndexProvider
import com.myAllVideoBrowser.ui.main.home.browser.CustomWebChromeClient
import com.myAllVideoBrowser.ui.main.home.browser.CustomWebViewClient
import com.myAllVideoBrowser.ui.main.home.browser.DownloadButtonStateCanDownload
import com.myAllVideoBrowser.ui.main.home.browser.DownloadButtonStateCanNotDownload
import com.myAllVideoBrowser.ui.main.home.browser.DownloadButtonStateLoading
import com.myAllVideoBrowser.ui.main.home.browser.HistoryProvider
import com.myAllVideoBrowser.ui.main.home.browser.PageTabProvider
import com.myAllVideoBrowser.ui.main.home.browser.TAB_INDEX_KEY
import com.myAllVideoBrowser.ui.main.home.browser.TAB_ID_KEY
import com.myAllVideoBrowser.ui.main.home.browser.WindowTabs
import com.myAllVideoBrowser.ui.main.home.browser.TabManagerProvider
import com.myAllVideoBrowser.ui.main.home.browser.WebPostBridge
import com.myAllVideoBrowser.ui.main.home.browser.WorkerEventProvider
import com.myAllVideoBrowser.ui.main.home.browser.adblocker.AdBlockEngine
import com.myAllVideoBrowser.ui.main.home.browser.detectedVideos.VideoDetectionTabViewModel
import com.myAllVideoBrowser.ui.main.home.browser.detectedVideos.PageDownloadsSheet
import com.myAllVideoBrowser.ui.main.home.browser.disableWebRtcJs
import com.myAllVideoBrowser.ui.main.player.VideoPlayerActivity
import com.myAllVideoBrowser.ui.main.player.VideoPlayerFragment
import com.myAllVideoBrowser.util.AddressBarMode
import com.myAllVideoBrowser.util.AppLogger
import com.myAllVideoBrowser.util.AppUtil
import com.myAllVideoBrowser.util.DownloadOrigin
import com.myAllVideoBrowser.util.FileNameCleaner
import com.myAllVideoBrowser.util.FaviconUtils
import com.myAllVideoBrowser.util.MediaLibrary
import com.myAllVideoBrowser.util.PageVisitHistory
import com.myAllVideoBrowser.util.VisitedPagePositions
import com.myAllVideoBrowser.util.WebImageSaver
import com.myAllVideoBrowser.util.WebViewAudio
import com.myAllVideoBrowser.util.ImageUrls
import com.myAllVideoBrowser.util.proxy_utils.CustomProxyController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import org.json.JSONObject
import java.util.UUID
import javax.inject.Inject

class WebTabFragment : BaseWebTabFragment() {

    companion object {
        private const val IMAGE_SAVE_SEQUENCE_GAP_MS = 8_000L
        private val pageScripts = listOf(
            com.myAllVideoBrowser.util.VideoPreviewDisplay.JAVASCRIPT,
            com.myAllVideoBrowser.util.PrerollAdBlocker.JAVASCRIPT,
            com.myAllVideoBrowser.util.PageAdCleaner.JAVASCRIPT,
        ).joinToString("\n")
        fun newInstance() = WebTabFragment()
    }

    private lateinit var suggestionAdapter: TabSuggestionAdapter

    @Inject
    lateinit var viewModelFactory: ViewModelProvider.Factory

    @Inject
    lateinit var appUtil: AppUtil

    @Inject
    lateinit var proxyController: CustomProxyController

    @Inject
    lateinit var adBlockEngine: AdBlockEngine

    private lateinit var dataBinding: FragmentWebTabBinding

    private lateinit var tabManagerProvider: TabManagerProvider

    private lateinit var pageTabProvider: PageTabProvider

    private lateinit var historyProvider: HistoryProvider

    private lateinit var workerEventProvider: WorkerEventProvider

    private lateinit var currentTabIndexProvider: CurrentTabIndexProvider

    private lateinit var tabViewModel: WebTabViewModel

    private lateinit var videoDetectionTabViewModel: VideoDetectionTabViewModel

    private lateinit var webTab: WebTab

    private var pageDownloadsSheet: PageDownloadsSheet? = null
    private var fileDownloadDialog: AlertDialog? = null
    private var bookmarkPopup: PopupWindow? = null
    private var downloadFeedback: DownloadFeedbackView? = null
    private var downloadFeedbackFailed = false
    private var consecutiveImagesSaved = 0
    private var lastImageSavedAtMs = 0L
    private val hideDownloadFeedback = Runnable { clearDownloadFeedback() }
    private var webChrome: CustomWebChromeClient? = null
    private var pullRefreshing = false
    private var pullRefreshArmed = false
    private val loadingIndicatorCallback = object : Observable.OnPropertyChangedCallback() {
        override fun onPropertyChanged(sender: Observable?, propertyId: Int) = updateLoadingIndicators()
    }
    private val loadingIndicatorOffsetListener = AppBarLayout.OnOffsetChangedListener { _, _ ->
        if (pullRefreshing) updateLoadingIndicators()
    }

    private var pendingWebRestore: Bundle? = null
    private var createdWebView = false
    private val isBackgroundRefresh: Boolean get() = arguments?.getInt(TAB_INDEX_KEY) ==
        com.myAllVideoBrowser.ui.main.home.browser.BACKGROUND_TAB_INDEX

    private val safeBrowsingCallback = object : androidx.databinding.Observable.OnPropertyChangedCallback() {
        override fun onPropertyChanged(sender: androidx.databinding.Observable?, propertyId: Int) {
            applySafeBrowsingSetting()
        }
    }

    private fun applySafeBrowsingSetting() {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.SAFE_BROWSING_ENABLE)) {
            webTab.getWebView()?.settings?.let {
                androidx.webkit.WebSettingsCompat.setSafeBrowsingEnabled(it,
                    mainActivity.settingsViewModel.isSafeBrowsingEnabled.get())
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        val requestedIndex = requireArguments().getInt(TAB_INDEX_KEY)
        val requestedId = requireArguments().getString(TAB_ID_KEY)
        val pages = mainActivity.mainViewModel.browserServicesProvider?.getTabsListChangeEvent()?.get().orEmpty()
        val resolved = if (isBackgroundRefresh) null else WindowTabs.find(pages, requestedId, requestedIndex)
        if (requestedId == null && resolved != null) requireArguments().putString(TAB_ID_KEY, resolved.id)
        val thisTabIndex = if (isBackgroundRefresh) requestedIndex else pages.indexOf(resolved)

        tabManagerProvider = mainActivity.mainViewModel.browserServicesProvider!!
        pageTabProvider = mainActivity.mainViewModel.browserServicesProvider!!
        historyProvider = mainActivity.mainViewModel.browserServicesProvider!!
        workerEventProvider = mainActivity.mainViewModel.browserServicesProvider!!
        currentTabIndexProvider = mainActivity.mainViewModel.browserServicesProvider!!

        tabViewModel = ViewModelProvider(this, viewModelFactory)[WebTabViewModel::class]
        videoDetectionTabViewModel =
            ViewModelProvider(this, viewModelFactory)[VideoDetectionTabViewModel::class]
        videoDetectionTabViewModel.settingsModel = mainActivity.settingsViewModel
        videoDetectionTabViewModel.webTabModel = tabViewModel

        tabViewModel.openPageEvent = tabManagerProvider.getOpenTabEvent()
        tabViewModel.closePageEvent = tabManagerProvider.getCloseTabEvent()
        tabViewModel.thisTabIndex.set(thisTabIndex)

        webTab = if (isBackgroundRefresh) pageTabProvider.getPageTab(thisTabIndex) else resolved
            ?: WebTab("about:blank", "已关闭窗口", id = requestedId ?: "closed-window")
        tabViewModel.visitedPagePositions = webTab.visitedPositions
        tabViewModel.pageHistory = webTab.pageHistory
        videoDetectionTabViewModel.initialUrl = webTab.getUrl()

        AppLogger.d("onCreate Webview::::::::: ${webTab.getUrl()} $savedInstanceState")
        suggestionAdapter =
            TabSuggestionAdapter(requireContext(), mutableListOf(), suggestionListener)

        recreateWebView(savedInstanceState)

        dataBinding = FragmentWebTabBinding.inflate(inflater, container, false).apply {
            buildWebTabMenu(this.browserMenuButton, false)

            viewModel = tabViewModel
            browserMenuListener = tabListener
            settingsViewModel = mainActivity.settingsViewModel
            videoTabVModel = videoDetectionTabViewModel

            if (!isBackgroundRefresh) {
                fab.setOnClickListener {
                    if (tabViewModel.pageDownloadButton.get()?.action == QuickDownloadButton.Status.EMPTY) {
                        webTab.getWebView()?.let { pageClient(it)?.retryPageMedia(it) }
                    }
                    navigateToDownloads()
                }
                quickPageDownloadButton.setOnClickListener { quickDownloadCurrentPage() }
                quickPageDownloadButton.setOnLongClickListener {
                    if (videoDetectionTabViewModel.detectedVideosList.get().isNullOrEmpty()) {
                        false
                    } else {
                        navigateToDownloads()
                        true
                    }
                }
            }

            etSearch.setAdapter(suggestionAdapter)
            com.myAllVideoBrowser.ui.component.BrowserSearchMenu.install(etSearch, mainActivity.sharedPrefHelper)
            etSearch.addTextChangedListener(onInputTabChangeListener)
            this.etSearch.imeOptions = EditorInfo.IME_ACTION_DONE
            this.etSearch.setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_DONE) {
                    val enteredAddress = this.etSearch.text.toString()
                    this.etSearch.clearFocus()
                    viewModel?.viewModelScope?.launch {
                        tabViewModel.loadPage(enteredAddress)
                    }
                    false
                } else false
            }

            ivCloseRefresh.clipToOutline = true
            ivCloseRefresh.setOnLongClickListener {
                val current = webTab.getWebView() ?: return@setOnLongClickListener false
                val url = current.url?.takeIf(PageVisitHistory::valid) ?: return@setOnLongClickListener false
                if (isBackgroundRefresh || tabViewModel.isShowProgress.get()) return@setOnLongClickListener false
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.recover_page_display)
                    .setMessage(R.string.recover_page_display_message)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.ok) { _, _ -> recoverPageDisplay(current, url) }
                    .show()
                true
            }

            configureWebView(this)
        }
        applyAddressBarMode()

        tabViewModel.userAgent.set(
            webTab.getWebView()?.settings?.userAgentString
                ?: BrowserFragment.MOBILE_USER_AGENT
        )

        val message = webTab.getMessage()
        val navigation = webTab.pendingNavigation
        val historyOffset = webTab.pendingHomeHistoryOffset
        if (navigation != null || historyOffset != null) {
            pendingWebRestore?.let { saved ->
                val native = webTab.getWebView()?.restoreState(saved)
                if (native != null) tabViewModel.pageHistory.bindNativeHistory(native.size, native.currentIndex) {
                    native.getItemAtIndex(it)?.url
                }
            }
            pendingWebRestore = null
            webTab.savedWebState = null
            webTab.pendingNavigation = null
            webTab.pendingHomeHistoryOffset = null
            if (navigation != null) tabViewModel.loadPage(navigation, fromHomeBookmark = true)
            else webTab.getWebView()?.let { tabViewModel.navigateHistory(it, requireNotNull(historyOffset), "home", fromHome = true) }
        } else if (message != null) {
            message.sendToTarget()
            webTab.flushMessage()
        } else if (pendingWebRestore != null) {
            val saved = requireNotNull(pendingWebRestore)
            pendingWebRestore = null
            webTab.savedWebState = null
            if (!restoreSavedWebHistory(webTab.getWebView(), saved)) loadInitialPage()
        } else if (webTab.getWebView()?.url.isNullOrBlank() || webTab.getWebView()?.url == "about:blank") {
            loadInitialPage()
        } else {
            val current = webTab.getWebView()
            val url = current?.url ?: webTab.getUrl()
            tabViewModel.currentTitle.set(current?.title)
            if (current != null && tabViewModel.isShowProgress.get()) {
                tabViewModel.setTabTextInput(url, true)
                tabViewModel.updateWebProgress(current.progress)
            } else {
                tabViewModel.finishPage(url)
            }
        }

        return dataBinding.root
    }

    private fun restoreSavedWebHistory(webView: WebView?, saved: Bundle): Boolean {
        val native = webView?.restoreState(saved) ?: return false
        val history = tabViewModel.pageHistory
        history.bindNativeHistory(native.size, native.currentIndex) { native.getItemAtIndex(it)?.url }
        native.currentItem?.let { history.observe(native.currentIndex, it.url, it.title, it.originalUrl) }
        return true
    }

    private fun recoverPageDisplay(current: WebView, url: String) {
        val history = tabViewModel.pageHistory
        if (!isResumed || webTab.getWebView() !== current || current.url != url ||
            history.isMoving || webChrome?.isVideoFullScreen == true || tabViewModel.isShowProgress.get()
        ) return

        val state = Bundle()
        val native = current.saveState(state)
        val replacement = runCatching { NestedWebView(requireContext()) }.getOrElse {
            AppLogger.e("Failed to create WebView for display recovery: ${it.javaClass.simpleName}")
            Toast.makeText(requireContext(), R.string.recover_page_display_failed, Toast.LENGTH_SHORT).show()
            return
        }
        val position = VisitedPagePositions.Position(current.scrollX, current.scrollY)
        history.restored()
        tabViewModel.rememberPagePosition(current)
        tabViewModel.onPageStop(current)
        destroyWebView(current)

        history.detachNative()
        webTab.savedWebState = null
        webTab.restoredPosition = position
        webTab.setWebView(replacement)
        createdWebView = true
        configureWebView(dataBinding, restoredUrl = url)
        activeWebViewClient?.traceNavigationAction("user_recover_display")
        videoDetectionTabViewModel.onReloadPage(url, replacement.settings.userAgentString)
        tabViewModel.connectionRetry.reset()
        tabViewModel.startLoading()
        if (native?.currentItem?.url != url || !restoreSavedWebHistory(replacement, state)) {
            replacement.loadUrl(url)
        }
    }

    private fun loadInitialPage() {
        // Restoring this document is not a new branch of the user's browsing history.
        val url = tabViewModel.pageHistory.current?.url ?: webTab.getUrl()
        if (PageVisitHistory.valid(url)) webTab.getWebView()?.loadUrl(url)
    }

    fun navigatePageHistory(offset: Int, source: String): Boolean {
        val view = webTab.getWebView() ?: return false
        if (!tabViewModel.navigateHistory(view, offset, source)) return false
        pageClient(view)?.traceHistory(view, tabViewModel.pageHistory.current?.url.orEmpty())
        videoDetectionTabViewModel.cancelAllCheckJobs()
        return true
    }

    fun representsTab(id: String) = ::webTab.isInitialized && webTab.id == id

    override fun shareWebLink() {
        val link = webTab.getWebView()?.url
        if (link != null) {
            shareLink(link)
        }
    }

    override fun bookmarkCurrentUrl() {
        val webView = webTab.getWebView() ?: return
        val url = webView.url ?: return
        val anchor = dataBinding.containerBrowser
        if (!isResumed || !anchor.isAttachedToWindow || anchor.width == 0) return
        val title = webView.title?.takeIf(String::isNotBlank) ?: Uri.parse(url).host ?: url
        val page = PageInfo(link = url, name = title, favicon = FaviconUtils.getFaviconUrl(url))
        bookmarkPopup?.dismiss()

        val content = layoutInflater.inflate(R.layout.popup_bookmark_actions, anchor, false)
        val density = resources.displayMetrics.density
        val margin = (12 * density).toInt()
        val width = (anchor.width - 2 * margin).coerceIn(1, (480 * density).toInt())
        content.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val popup = PopupWindow(content, width, ViewGroup.LayoutParams.WRAP_CONTENT, true).apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            isOutsideTouchable = true
            elevation = 6 * density
        }
        fun button(id: Int, action: () -> Unit) {
            content.findViewById<View>(id).setOnClickListener {
                popup.dismiss()
                action()
            }
        }
        button(R.id.bookmark_root) { savePageBookmark(page, emptyList()) }
        button(R.id.bookmark_folder) { chooseBookmarkFolder(page) }
        button(R.id.bookmark_home_and_root) { savePageBookmark(page, emptyList(), alsoOnHome = true) }
        button(R.id.bookmark_home) {
            mainActivity.mainViewModel.addHomeBookmarks(listOf(page)) { added ->
                showBookmarkResult(anchor, when (added) {
                    null -> R.string.bookmark_save_failed
                    0 -> R.string.bookmarks_already_on_home
                    else -> R.string.bookmark_saved_home
                })
            }
        }
        val close = Runnable { popup.dismiss() }
        popup.setOnDismissListener {
            content.removeCallbacks(close)
            bookmarkPopup = null
        }
        bookmarkPopup = popup
        popup.showAsDropDown(anchor, (anchor.width - width) / 2, -content.measuredHeight - margin, Gravity.LEFT)
        val timeout = anchor.context.getSystemService(AccessibilityManager::class.java)
            ?.getRecommendedTimeoutMillis(3500, AccessibilityManager.FLAG_CONTENT_TEXT or AccessibilityManager.FLAG_CONTENT_CONTROLS)
            ?: 3500
        content.postDelayed(close, timeout.toLong())
    }

    private fun chooseBookmarkFolder(page: PageInfo) {
        val folders = bookmarkFolderPaths(mainActivity.mainViewModel.bookmarksList.get().orEmpty())
        var chosen = 0
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.bookmark_save_to)
            .setSingleChoiceItems(folders.map(::bookmarkFolderLabel).toTypedArray(), chosen) { _, index -> chosen = index }
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.save_proxy) { _, _ -> savePageBookmark(page, folders[chosen]) }
            .show()
    }

    private fun bookmarkFolderLabel(path: List<String>): String =
        path.bookmarkPathLabel().ifEmpty { getString(R.string.bookmark_root_folder) }

    private fun savePageBookmark(page: PageInfo, path: List<String>, alsoOnHome: Boolean = false) {
        val anchor = dataBinding.containerBrowser
        val model = mainActivity.mainViewModel
        model.bookmark(page, path, alsoOnHome) { savedPath ->
            if (!anchor.isAttachedToWindow || !isResumed) return@bookmark
            when {
                savedPath == null -> showBookmarkResult(anchor, R.string.bookmark_save_failed)
                savedPath != path -> showBookmarkResult(
                    anchor,
                    if (alsoOnHome) R.string.bookmark_home_and_existing_folder else R.string.bookmark_already_in_folder,
                    bookmarkFolderLabel(savedPath),
                )
                alsoOnHome -> showBookmarkResult(anchor, R.string.bookmark_saved_home_and_root)
                else -> showBookmarkResult(anchor, R.string.bookmark_saved)
            }
        }
    }

    private fun showBookmarkResult(anchor: View, message: Int, vararg args: Any) {
        if (anchor.isAttachedToWindow && isResumed) {
            Snackbar.make(anchor, getString(message, *args), Snackbar.LENGTH_SHORT).show()
        }
    }

    override fun setIsDesktop(isDesktop: Boolean) {
        super.setIsDesktop(isDesktop)
        setUserAgentIsDesktop(isDesktop)
        webTab.getWebView()?.reload()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)

        webTab.getWebView()?.saveState(outState)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        mainActivity.settingsViewModel.isSafeBrowsingEnabled.addOnPropertyChangedCallback(safeBrowsingCallback)
        mainActivity.settingsViewModel.addressBarMode.addOnPropertyChangedCallback(addressBarModeCallback)
        tabViewModel.captureAddressBarExpanded = ::captureAddressBarExpanded
        tabViewModel.restoreAddressBarExpanded = ::restoreAddressBarExpanded
        mainActivity.settingsViewModel.pageScrollWidth.addOnPropertyChangedCallback(pageScrollWidthCallback)
        mainActivity.settingsViewModel.showPageTopButton.addOnPropertyChangedCallback(pageTopCallback)
        if (!isBackgroundRefresh) {
            bindBrowserMuteIndicator(dataBinding.etSearch, dataBinding.browserMuteIndicator)
            tabViewModel.isShowProgress.addOnPropertyChangedCallback(loadingIndicatorCallback)
            dataBinding.appBar.addOnOffsetChangedListener(loadingIndicatorOffsetListener)
            updateLoadingIndicators()
        }
        handleIndexChangeEvent()
        handleLoadPageEvent()
        handleChangeTabFocusEvent()
        if (!isBackgroundRefresh) handleWorkerEvent()
        handleVideoPushed()
        tabViewModel.start()
        videoDetectionTabViewModel.start()
        if (!isBackgroundRefresh) observeDownloadButtons()
    }

    override fun onPause() {
        bookmarkPopup?.dismiss()
        clearDownloadFeedback()
        consecutiveImagesSaved = 0
        lastImageSavedAtMs = 0L
        resetPullRefresh(dataBinding)
        AppLogger.d("onPause Webview::::::::: ${webTab.getUrl()}")
        webTab.getWebView()?.let(tabViewModel::rememberPagePosition)
        webTab.getWebView()?.let { pageClient(it)?.tracePage(it, "pause") }
        tabViewModel.pageHistory.requestCurrentPosition()
        mainActivity.clearBrowserNavigationListener(tabListener)
        super.onPause()
        onWebViewPause()
    }

    override fun onResume() {
        AppLogger.d("onResume Webview::::::::: ${webTab.getUrl()}")
        super.onResume()
        updatePageTopButton()
        mainActivity.setBrowserNavigationListener(tabListener)
        com.myAllVideoBrowser.ui.component.BrowserSearchMenu.refresh(dataBinding.etSearch, mainActivity.sharedPrefHelper)
        onWebViewResume()
        webTab.getWebView()?.let { view ->
            pageClient(view)?.let { client ->
                client.tracePage(view, "resume")
                client.restoreReadingPosition(view)
            }
        }
        mainActivity.mainViewModel.browserServicesProvider?.navigationChanged()
    }

    override fun onDestroy() {
        AppLogger.d("onDestroy Webview::::::::: ${webTab.getUrl()}")
        super.onDestroy()
        val retained = tabManagerProvider.getTabsListChangeEvent().get().orEmpty().any { it.id == webTab.id }
        if (!retained) webTab.getWebView()?.let { destroyWebView(it) }
        else if (!isBackgroundRefresh) mainActivity.mainViewModel.browserServicesProvider?.navigationChanged()
        tabViewModel.stop()
        if (!retained) webTab.setWebView(null)
        videoDetectionTabViewModel.stop()
        tabManagerProvider.getTabsListChangeEvent()
            .removeOnPropertyChangedCallback(tabsListChangeListener)
    }

    private fun handleVideoPushed() {
        videoDetectionTabViewModel.videoPushedEvent.observe(viewLifecycleOwner) {
            onVideoPushed()
        }
    }

    private fun onVideoPushed() {
        val refreshToken = webTab.refreshToken
        if (refreshToken != null && mainActivity.progressViewModel.isRefreshToken(refreshToken)) {
            val page = webTab.getWebView()?.url.orEmpty()
            val detected = videoDetectionTabViewModel.detectedVideosList.get().orEmpty().toList()
            val origins = detected.associate { it.id to videoDetectionTabViewModel.originOf(it) }
            val candidates = detected.map { info -> info.copy(originalUrl = page,
                title = videoDetectionTabViewModel.formatsTitles.get()?.get(info.id) ?: info.title) }
            mainActivity.progressViewModel.offerRefreshedPage(refreshToken, page, candidates, origins,
                origins.values.firstOrNull()?.count?.let { it > 0 && detected.size >= it } == true)
            return
        }
        if (isBackgroundRefresh || webTab.refreshToken != null) return
    }

    private fun onVideoPreviewPropagate(
        videoInfo: VideoInfo, format: String, isForce: Boolean
    ) {
        AppLogger.d(
            "onPreviewVideo: ${videoInfo.formats}  $format"
        )
        // start your activity by passing the intent
        startActivity(
            Intent(
                requireContext(), VideoPlayerActivity::class.java
            ).apply {
                // you can add values(if any) to pass to the next class or avoid using `.apply`
                val currFormat = videoInfo.formats.allFormats().filter {
                    it.format?.contains(
                        format
                    ) ?: false
                }

                putExtra(VideoPlayerFragment.VIDEO_NAME, videoInfo.title)
                if (currFormat.isNotEmpty()) {
                    val headers = currFormat.first().httpHeaders?.let {
                        JSONObject(
                            currFormat.first().httpHeaders ?: emptyMap<String, String>()
                        ).toString()
                    } ?: "{}"

                    putExtra(
                        VideoPlayerFragment.VIDEO_URL, currFormat.first().url
                    )
                    val headersFinal = if (isForce) "{}" else headers
                    putExtra(
                        VideoPlayerFragment.VIDEO_HEADERS, headersFinal
                    )
                }
            })
    }

    private fun onVideoDownloadPropagate(
        videoInfo: VideoInfo, videoTitle: String, format: String
    ) {
        val formats = videoInfo.formats.allFormats().filter { it.format == format }
        enqueueWebDownloads(listOf(downloadInfo(videoInfo, videoTitle, formats)))
    }

    private fun downloadInfo(videoInfo: VideoInfo, videoTitle: String, formats: List<VideoFormatEntity>): VideoInfo =
        videoInfo.copy(
            id = UUID.randomUUID().toString(),
            originalUrl = webTab.getWebView()?.url ?: videoInfo.originalUrl,
            title = FileNameCleaner.cleanFileName(videoTitle),
            formats = VideFormatEntityList(formats)
        )

    private fun enqueueWebDownloads(
        videos: List<VideoInfo>,
        skipDuplicates: Boolean = false,
        origins: Map<String, DownloadOrigin> =
            videos.associate { it.id to videoDetectionTabViewModel.originOf(it) },
    ) {
        val ctx = context ?: return
        val currentView = view ?: return
        val progress = mainActivity.progressViewModel
        fun showResult(result: ProgressViewModel.BatchResult) {
            if (view !== currentView || !isAdded) return
            if (result.errors.isNotEmpty()) {
                MaterialAlertDialogBuilder(ctx).setTitle("部分任务未能开始")
                    .setMessage(result.errors.take(5).joinToString("\n"))
                    .setPositiveButton(android.R.string.ok, null).show()
            } else {
                val message = if (skipDuplicates && result.added == 0 && result.duplicates.isNotEmpty()) {
                    getString(R.string.page_quick_download_duplicates)
                } else {
                    getString(R.string.page_download_added, result.added)
                }
                showDownloadFeedback(message)
            }
        }
        progress.downloadVideos(ctx, videos, origins) { result ->
            if (view !== currentView || !isAdded) return@downloadVideos
            if (skipDuplicates || result.duplicates.isEmpty()) {
                showResult(result)
                return@downloadVideos
            }
            val message = buildString {
                append(getString(R.string.page_download_duplicate_message, result.added, result.duplicates.size))
                append("\n\n")
                append(result.duplicates.take(5).joinToString("\n") { it.title })
                if (result.duplicates.size > 5) append("\n…")
                if (result.errors.isNotEmpty()) append("\n\n" + result.errors.take(5).joinToString("\n"))
            }
            MaterialAlertDialogBuilder(ctx).setTitle(R.string.page_download_duplicate_title)
                .setMessage(message)
                .setNegativeButton(R.string.page_download_continue) { _, _ ->
                    progress.downloadVideos(ctx, result.duplicates, origins, keepCopies = true, onResult = ::showResult)
                }
                .setPositiveButton(R.string.page_download_skip, null)
                .show()
        }
    }

    override fun onDestroyView() {
        clearDownloadFeedback()
        tabViewModel.resetDownloadButtons()
        mainActivity.settingsViewModel.showPageTopButton.removeOnPropertyChangedCallback(pageTopCallback)
        mainActivity.settingsViewModel.pageScrollWidth.removeOnPropertyChangedCallback(pageScrollWidthCallback)
        mainActivity.settingsViewModel.addressBarMode.removeOnPropertyChangedCallback(addressBarModeCallback)
        tabViewModel.captureAddressBarExpanded = null
        tabViewModel.restoreAddressBarExpanded = null
        dataBinding.pageScrollHandle.onPageScrollChanged = null
        tabViewModel.isShowProgress.removeOnPropertyChangedCallback(loadingIndicatorCallback)
        dataBinding.appBar.removeOnOffsetChangedListener(loadingIndicatorOffsetListener)
        resetPullRefresh(dataBinding)
        webTab.getWebView()?.let { pageClient(it)?.tracePage(it, "detach") }
        activeWebViewClient?.dispose()
        activeWebViewClient = null
        webChrome?.onHideCustomView()
        webChrome = null
        mainActivity.settingsViewModel.isSafeBrowsingEnabled.removeOnPropertyChangedCallback(safeBrowsingCallback)
        mainActivity.clearBrowserNavigationListener(tabListener)
        pageDownloadsSheet?.dismiss()
        pageDownloadsSheet = null
        fileDownloadDialog?.dismiss()
        webTab.getWebView()?.setDownloadListener(null)
        (webTab.getWebView() as? NestedWebView)?.onHistorySwipe = null
        (webTab.getWebView() as? NestedWebView)?.canNavigateHistory = null
        (webTab.getWebView() as? NestedWebView)?.canScrollToolbarBy = null
        (webTab.getWebView() as? NestedWebView)?.onPullRefresh = null
        (webTab.getWebView() as? NestedWebView)?.onPullProgress = null
        (webTab.getWebView() as? NestedWebView)?.canPullRefresh = null
        (webTab.getWebView() as? NestedWebView)?.onUserInteraction = null
        dataBinding.pageScrollHandle.bind(null)
        webTab.getWebView()?.let { (it.parent as? ViewGroup)?.removeView(it) }
        super.onDestroyView()
    }

    private fun recreateWebView(savedInstanceState: Bundle?) {
        try {
            createdWebView = false
            if (webTab.getWebView() == null) {
                webTab.pageHistory.detachNative()
                webTab.setWebView(NestedWebView(requireContext()))
                createdWebView = true
                pendingWebRestore = webTab.savedWebState ?: savedInstanceState
            }
        } catch (e: Exception) {
            AppLogger.e("Failed to recreate WebView: ${e.message}")
            context?.let {
                Toast.makeText(
                    it,
                    "WebView provider not available. Please ensure Android System WebView is installed and enabled.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun resetPullRefresh(binding: FragmentWebTabBinding) {
        pullRefreshing = false
        pullRefreshArmed = false
        binding.pullRefreshPanel.visibility = View.GONE
        binding.pullRefreshSpinner.visibility = View.GONE
        binding.pullRefreshProgress.visibility = View.VISIBLE
    }

    private fun updateLoadingIndicators() {
        val loading = tabViewModel.isShowProgress.get()
        val hidden = mainActivity.settingsViewModel.addressBarMode.get() == AddressBarMode.HIDDEN
        val usePullSpinner = pullRefreshing && loading && (hidden || captureAddressBarExpanded() == false)
        if (pullRefreshing) {
            if (loading) {
                dataBinding.pullRefreshPanel.isVisible = usePullSpinner
                dataBinding.pullRefreshSpinner.isVisible = usePullSpinner
            } else resetPullRefresh(dataBinding)
        }
        dataBinding.progressBar.visibility = when {
            hidden -> View.GONE
            loading && !usePullSpinner -> View.VISIBLE
            else -> View.INVISIBLE
        }
    }

    private fun showPullProgress(progress: Float) {
        if (pullRefreshing) return
        if (progress <= 0f) {
            resetPullRefresh(dataBinding)
            return
        }

        val panel = dataBinding.pullRefreshPanel
        val indicator = dataBinding.pullRefreshProgress
        val armed = progress >= 1f
        if (panel.visibility != View.VISIBLE || armed != pullRefreshArmed) {
            pullRefreshArmed = armed
            dataBinding.pullRefreshHint.setText(if (armed) R.string.pull_refresh_release else R.string.pull_refresh_continue)
            val color = if (armed) androidx.appcompat.R.attr.colorPrimary else com.google.android.material.R.attr.colorOnPrimaryContainer
            indicator.setIndicatorColor(MaterialColors.getColor(indicator, color))
        }
        indicator.progress = (progress * 100).toInt()
        panel.translationY = (36f * progress - 12f) * panel.resources.displayMetrics.density
        panel.visibility = View.VISIBLE
    }

    private val pageTopCallback = object : Observable.OnPropertyChangedCallback() {
        override fun onPropertyChanged(sender: Observable?, propertyId: Int) { updatePageTopButton() }
    }
    private val addressBarModeCallback = object : Observable.OnPropertyChangedCallback() {
        override fun onPropertyChanged(sender: Observable?, propertyId: Int) = applyAddressBarMode()
    }

    private fun applyAddressBarMode() {
        val mode = mainActivity.settingsViewModel.addressBarMode.get() ?: AddressBarMode.AUTO
        updateToolbarScroll(webTab.getWebView() as? NestedWebView, mode)
        val params = dataBinding.toolbar.layoutParams as AppBarLayout.LayoutParams
        params.scrollFlags = if (mode == AddressBarMode.AUTO) {
            AppBarLayout.LayoutParams.SCROLL_FLAG_SCROLL or AppBarLayout.LayoutParams.SCROLL_FLAG_ENTER_ALWAYS
        } else 0
        dataBinding.toolbar.layoutParams = params
        dataBinding.toolbar.isVisible = mode != AddressBarMode.HIDDEN
        dataBinding.appBar.setExpanded(true, false)
        updateLoadingIndicators()
    }

    private fun addressBarOffset(): Int {
        val params = dataBinding.appBar.layoutParams as CoordinatorLayout.LayoutParams
        return (params.behavior as? AppBarLayout.Behavior)?.topAndBottomOffset ?: 0
    }

    private fun updateToolbarScroll(nested: NestedWebView?, mode: AddressBarMode) {
        nested?.canScrollToolbarBy = if (!isBackgroundRefresh && mode == AddressBarMode.AUTO) { delta ->
            val range = dataBinding.appBar.totalScrollRange
            val offset = addressBarOffset()
            range > 0 && if (delta > 0) offset > -range else offset < 0
        } else null
    }

    private fun captureAddressBarExpanded(): Boolean? {
        if (isBackgroundRefresh || mainActivity.settingsViewModel.addressBarMode.get() != AddressBarMode.AUTO) return null
        val range = dataBinding.appBar.totalScrollRange
        return range == 0 || addressBarOffset() > -range
    }

    private fun restoreAddressBarExpanded(expanded: Boolean): Boolean {
        if (isBackgroundRefresh || mainActivity.settingsViewModel.addressBarMode.get() != AddressBarMode.AUTO) return false
        val targetOffset = if (expanded) 0 else -dataBinding.appBar.totalScrollRange
        if (addressBarOffset() == targetOffset) return false
        dataBinding.appBar.setExpanded(expanded, false)
        return true
    }

    private val pageScrollWidthCallback = object : Observable.OnPropertyChangedCallback() {
        override fun onPropertyChanged(sender: Observable?, propertyId: Int) {
            dataBinding.pageScrollHandle.thumbWidthDp = mainActivity.settingsViewModel.pageScrollWidth.get()
        }
    }

    private fun updatePageTopButton() {
        if (view == null) return
        val page = webTab.getWebView()
        dataBinding.pageTopButton.visibility = if (!isBackgroundRefresh &&
            mainActivity.settingsViewModel.showPageTopButton.get() && page != null &&
            page.scrollY > page.height / 2) View.VISIBLE else View.GONE
    }

    private fun configureWebView(fragmentWebTabBinding: FragmentWebTabBinding, restoredUrl: String = webTab.getUrl()) {
        val currentWebView = this.webTab.getWebView() ?: return
        WebViewAudio.setMuted(currentWebView, mainActivity.sharedPrefHelper.browserMuted.value)
        val nested = currentWebView as? NestedWebView
        updateToolbarScroll(nested, mainActivity.settingsViewModel.addressBarMode.get() ?: AddressBarMode.AUTO)
        currentWebView.isVerticalScrollBarEnabled = false
        fragmentWebTabBinding.pageScrollHandle.bind(nested)
        fragmentWebTabBinding.pageScrollHandle.thumbWidthDp = mainActivity.settingsViewModel.pageScrollWidth.get()
        fragmentWebTabBinding.pageScrollHandle.onPageScrollChanged = ::updatePageTopButton
        fragmentWebTabBinding.pageTopButton.setOnClickListener {
            nested?.onUserInteraction?.invoke()
            currentWebView.scrollTo(0, 0)
            fragmentWebTabBinding.appBar.setExpanded(true, false)
            updatePageTopButton()
        }
        if (!isBackgroundRefresh && nested != null) {
            resetPullRefresh(fragmentWebTabBinding)
            nested.canPullRefresh = {
                isResumed && !pullRefreshing && !tabViewModel.isShowProgress.get() && !nested.url.isNullOrBlank()
            }
            nested.onPullRefresh = {
                pullRefreshing = true
                val panel = fragmentWebTabBinding.pullRefreshPanel
                panel.translationY = 24f * panel.resources.displayMetrics.density
                fragmentWebTabBinding.pullRefreshProgress.visibility = View.GONE
                fragmentWebTabBinding.pullRefreshHint.setText(R.string.pull_refresh_loading)
                tabListener.onBrowserReloadClicked()
            }
            nested.onPullProgress = ::showPullProgress
        }
        (currentWebView as? NestedWebView)?.canNavigateHistory = { offset ->
            !isBackgroundRefresh && currentTabIndexProvider.getCurrentTabIndex().get() == tabViewModel.thisTabIndex.get() &&
                mainActivity.mainViewModel.browserServicesProvider?.let {
                    if (offset < 0) it.canNavigateBack() else it.canNavigateForward()
                } == true
        }
        (currentWebView as? NestedWebView)?.onHistorySwipe = { offset ->
            if (viewLifecycleOwner.lifecycle.currentState == Lifecycle.State.RESUMED &&
                mainActivity.mainViewModel.currentItem.get() == 0) {
                val browser = mainActivity.mainViewModel.browserServicesProvider
                if (offset == -1) browser?.navigateBack("web_swipe")
                else if (offset == 1) browser?.navigateForward("web_swipe")
            }
        }

        val legacyPageScripts = if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            if (currentWebView.getTag(R.id.webview_history_scripts_installed) != true) {
                WebViewCompat.addDocumentStartJavaScript(currentWebView, pageScripts, setOf("*"))
                WebViewCompat.addDocumentStartJavaScript(
                    currentWebView,
                    disableWebRtcJs,
                    setOf("*")
                )
                currentWebView.setTag(R.id.webview_history_scripts_installed, true)
            }
            null
        } else pageScripts

        val usesWebViewCookies = !isBackgroundRefresh && WebViewFeature.isFeatureSupported(WebViewFeature.COOKIE_INTERCEPT)
        if (usesWebViewCookies) {
            WebSettingsCompat.setCookiesIncludedInShouldInterceptRequest(currentWebView.settings, true)
        }

        val webViewClient = CustomWebViewClient(
            tabViewModel,
            mainActivity.settingsViewModel,
            videoDetectionTabViewModel,
            historyProvider.getHistoryVModel(),
            okHttpProxyClient,
            tabManagerProvider.getUpdateTabEvent(),
            pageTabProvider,
            proxyController,
            adBlockEngine,
            usesWebViewCookies = usesWebViewCookies,
            onRendererGone = { dead ->
                if (webTab.getWebView() === dead) webTab.setWebView(null)
                if (isAdded && view != null) {
                    webChrome?.onHideCustomView()
                    videoDetectionTabViewModel.cancelAllCheckJobs()
                    recreateWebView(null)
                    configureWebView(fragmentWebTabBinding)
                    webTab.getWebView()?.loadDataWithBaseURL(null,
                        "<html><meta name='viewport' content='width=device-width'><body><h3>网页视频进程已停止</h3><p><a href='${android.text.TextUtils.htmlEncode(tabViewModel.getTabTextInput().get().orEmpty())}'>重新打开网页</a></p></body></html>",
                        "text/html", "UTF-8", null)
                    tabViewModel.finishLoading()
                    Toast.makeText(requireContext(), "网页视频进程已重建，请点重新打开网页", Toast.LENGTH_LONG).show()
                }
            },
            initialPosition = if (createdWebView) webTab.restoredPosition?.let { restoredUrl to it } else null,
            backgroundRefresh = isBackgroundRefresh,
            onNavigationChanged = { mainActivity.mainViewModel.browserServicesProvider?.navigationChanged() },
            diagnosticTabId = webTab.id,
            legacyPageScripts = legacyPageScripts,
        )
        activeWebViewClient?.dispose()
        activeWebViewClient = webViewClient
        nested?.onUserInteraction = webViewClient::cancelPositionRestore
        webTab.restoredPosition = null

        val chromeClient = CustomWebChromeClient(
            tabViewModel,
            mainActivity.settingsViewModel,
            tabManagerProvider.getUpdateTabEvent(),
            pageTabProvider,
            fragmentWebTabBinding,
            appUtil,
            mainActivity,
            onPageTitle = { view, url, title -> webViewClient.readHistoryTitle(view, url, title) },
            onConsole = webViewClient::traceConsole,
            onPageProgress = { fragmentWebTabBinding.pageScrollHandle.invalidate() }
        )
        webChrome = chromeClient

        currentWebView.webChromeClient = if (isBackgroundRefresh) object : android.webkit.WebChromeClient() {
            override fun onProgressChanged(view: WebView, progress: Int) {
                tabViewModel.updateWebProgress(progress)
            }
            override fun onJsAlert(view: WebView, url: String, message: String, result: android.webkit.JsResult): Boolean {
                result.cancel(); return true
            }
            override fun onJsConfirm(view: WebView, url: String, message: String, result: android.webkit.JsResult): Boolean {
                result.cancel(); return true
            }
            override fun onJsPrompt(view: WebView, url: String, message: String, defaultValue: String,
                result: android.webkit.JsPromptResult): Boolean { result.cancel(); return true }
            override fun onPermissionRequest(request: android.webkit.PermissionRequest) { request.deny() }
        } else chromeClient
        currentWebView.webViewClient = webViewClient
        if (!isBackgroundRefresh) {
            currentWebView.setDownloadListener { url, userAgent, disposition, mimeType, _ ->
                val owner = viewLifecycleOwnerLiveData.value ?: return@setDownloadListener
                owner.lifecycleScope.launch {
                    owner.lifecycle.withResumed {
                        if (currentWebView === webTab.getWebView()) {
                            confirmFileDownload(url, userAgent, disposition, mimeType)
                        }
                    }
                }
            }
        }

        val webSettings = currentWebView.settings
        // Avoid reusing live documents on the history path where tiles went missing.
        runCatching {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.BACK_FORWARD_CACHE)) {
                WebSettingsCompat.setBackForwardCacheEnabled(webSettings, false)
            }
        }.onFailure { AppLogger.w("Back-forward cache configuration failed: ${it.javaClass.simpleName}") }
        applySafeBrowsingSetting()

        // Keep hardware acceleration, letting WebView manage rendering without a forced offscreen layer.
        currentWebView.setLayerType(View.LAYER_TYPE_NONE, null)
        currentWebView.isScrollbarFadingEnabled = true

        webSettings.apply {
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            setSupportZoom(true)
            setSupportMultipleWindows(!isBackgroundRefresh)
            setGeolocationEnabled(false)
            allowContentAccess = true
            allowFileAccess = true
            offscreenPreRaster = false
            displayZoomControls = false
            builtInZoomControls = true
            loadWithOverviewMode = true
            layoutAlgorithm = WebSettings.LayoutAlgorithm.NORMAL
            useWideViewPort = true
            domStorageEnabled = true
            javaScriptEnabled = true
            cacheMode = WebSettings.LOAD_DEFAULT
            javaScriptCanOpenWindowsAutomatically = !isBackgroundRefresh
            mediaPlaybackRequiresUserGesture = true
            if (mainActivity.settingsViewModel.isDesktopMode.get()) {
                userAgentString = BrowserFragment.DESKTOP_USER_AGENT
            }
        }
        currentWebView.setOnLongClickListener {
            val hit = currentWebView.hitTestResult
            if (hit.type == WebView.HitTestResult.IMAGE_TYPE || hit.type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE) {
                val handler = Handler(Looper.getMainLooper()) { message ->
                    val src = message.data.getString("src")?.takeIf { it.isNotBlank() } ?: hit.extra
                    if (!src.isNullOrBlank() && isAdded && webTab.getWebView() === currentWebView) {
                        onWebImageLongPress(src)
                    }
                    true
                }
                currentWebView.requestFocusNodeHref(handler.obtainMessage())
                true
            } else false
        }
        currentWebView.setOnCreateContextMenuListener { menu, v, _ ->
            val webView = v as WebView
            val hitTestResult = webView.hitTestResult

            if (hitTestResult.type == WebView.HitTestResult.SRC_ANCHOR_TYPE) {
                val url = hitTestResult.extra
                if (url != null) {
                    menu.setHeaderTitle(url)
                    menu.add(0, 1, 0, "Open in new tab").setOnMenuItemClickListener {
                        tabViewModel.openPageEvent.value = WebTab(url, url)
                        true
                    }
                }
            }
        }

        currentWebView.addJavascriptInterface(
            shouldInterceptPostRequests,
            WebPostBridge.BRIDGE_NAME
        )

        (currentWebView.parent as? ViewGroup)?.removeView(currentWebView)
        fragmentWebTabBinding.webviewContainer.addView(
            currentWebView,
            LinearLayout.LayoutParams(-1, -1)
        )
        if (!isBackgroundRefresh) webViewClient.tracePage(currentWebView, "attach")
    }

    private val onInputTabChangeListener = object : TextWatcher {
        override fun afterTextChanged(s: Editable) {
            if (!tabViewModel.isTabInputFocused.get()) return
            val input = s.toString()

            tabViewModel.showTabSuggestions()
            tabViewModel.tabPublishSubject.onNext(input)
        }

        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {
        }

        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
        }
    }

    private val suggestionListener = object : SuggestionTabListener {
        override fun onItemClicked(suggestion: HistoryItem) {
            tabViewModel.loadPage(suggestion.url)
        }
    }

    private fun handleChangeTabFocusEvent() {
        tabViewModel.changeTabFocusEvent.observe(viewLifecycleOwner) { isFocus ->
            isFocus.let {
                if (it) {
                    dataBinding.appBar.setExpanded(true, false)
                    tabViewModel.isTabInputFocused.set(true)
                    dataBinding.executePendingBindings()
                    dataBinding.etSearch.requestFocus()
                    dataBinding.etSearch.selectAll()
                    appUtil.showSoftKeyboard(dataBinding.etSearch)
                } else {
                    tabViewModel.isTabInputFocused.set(false)
                    appUtil.hideSoftKeyboard(
                        dataBinding.etSearch
                    )
                }
            }
        }
    }

    private fun handleLoadPageEvent() {
        tabViewModel.loadPageEvent.observe(viewLifecycleOwner) { load ->
            if (load.url.startsWith("http")) {
                val current = webTab.getWebView() ?: return@observe
                tabViewModel.rememberPagePosition(current)
                tabViewModel.pageHistory.newNavigation(load.url.takeIf { load.fromHomeBookmark })
                tabViewModel.visitedPagePositions.cancel()
                tabViewModel.connectionRetry.reset()
                current.stopLoading()
                tabViewModel.finishLoading()
                current.loadUrl(load.url)
            }
        }
    }

    private fun handleWorkerEvent() {
        workerEventProvider.getWorkerM3u8MpdEvent().observe(viewLifecycleOwner) { state ->
            if (state is DownloadButtonStateCanDownload && state.info?.id?.isNotEmpty() == true) {
                lifecycleScope.launch(Dispatchers.IO) {
                    videoDetectionTabViewModel.pushNewVideoInfoToAll(state.info)
                }
                val loadings = videoDetectionTabViewModel.m3u8LoadingList.get()
                loadings?.remove("m3u8")
                videoDetectionTabViewModel.m3u8LoadingList.set(loadings?.toMutableSet())
            }
            if (state is DownloadButtonStateLoading) {
                val loadings = videoDetectionTabViewModel.m3u8LoadingList.get()
                loadings?.add("m3u8")
                videoDetectionTabViewModel.m3u8LoadingList.set(loadings?.toMutableSet())
                videoDetectionTabViewModel.setButtonState(DownloadButtonStateLoading())
            }
            if (state is DownloadButtonStateCanNotDownload) {
                val loadings = videoDetectionTabViewModel.m3u8LoadingList.get()
                loadings?.remove("m3u8")
                videoDetectionTabViewModel.m3u8LoadingList.set(loadings?.toMutableSet())
                videoDetectionTabViewModel.setButtonState(DownloadButtonStateCanNotDownload())
            }
        }
    }

    private fun handleIndexChangeEvent() {
        tabManagerProvider.getTabsListChangeEvent()
            .addOnPropertyChangedCallback(tabsListChangeListener)
    }

    private val tabsListChangeListener = object : Observable.OnPropertyChangedCallback() {
        override fun onPropertyChanged(sender: Observable?, propertyId: Int) {
            val tabs = tabManagerProvider.getTabsListChangeEvent().get()
            val webTab = tabs?.find { it.id == webTab.id }
            val index = tabs?.indexOf(webTab)
            if (index != null && index in tabs.indices) {
                tabViewModel.thisTabIndex.set(index)
            }
        }
    }

    private fun onWebViewPause() {
        webTab.getWebView()?.evaluateJavascript("(function(){document.querySelectorAll('video,audio').forEach(function(v){try{v.pause()}catch(e){}})})()", null)
        webTab.getWebView()?.onPause()
    }

    private fun onWebViewResume() {
        webTab.getWebView()?.onResume()
    }

    private val tabListener = object : BrowserListener {
        override fun onCopyUrlClicked() { copyCurrentUrl() }
        override fun onBrowserMenuClicked() {
            showPopupMenu()
        }

        override fun onBrowserReloadClicked() {
            val view = webTab.getWebView() ?: return
            pageClient(view)?.traceNavigationAction("user_reload")
            val url = view.url ?: return
            val userAgent = view.settings.userAgentString ?: tabViewModel.userAgent.get()
                ?: BrowserFragment.MOBILE_USER_AGENT
            videoDetectionTabViewModel.onReloadPage(url, userAgent)
            tabViewModel.onPageReload(view)
        }


        override fun onTabCloseClicked() {
            tabViewModel.closeTab(webTab)
            videoDetectionTabViewModel.cancelAllCheckJobs()
        }

        override fun onBrowserStopClicked() {
            webTab.getWebView()?.let { pageClient(it)?.traceNavigationAction("user_stop") }
            activeWebViewClient?.cancelResourceProbes()
            videoDetectionTabViewModel.cancelAllCheckJobs()
            tabViewModel.onPageStop(webTab.getWebView())
        }

        override fun onShowLogsClicked() {
            navigateToDetectionLogs()
        }
    }

    private fun pageClient(view: WebView): CustomWebViewClient? = view.webViewClient as? CustomWebViewClient

    internal fun exitFullscreenForBack(): Boolean {
        val chrome = webChrome?.takeIf { it.isVideoFullScreen } ?: return false
        chrome.onHideCustomView()
        return true
    }

    private fun setUserAgentIsDesktop(isDesktop: Boolean) {
        val settings = webTab.getWebView()?.settings
        if (isDesktop) {
            settings?.userAgentString = BrowserFragment.DESKTOP_USER_AGENT
        } else {
            settings?.userAgentString = null
        }
    }

    private fun destroyWebView(webView: WebView) {
        activeWebViewClient?.dispose()
        val webViewContainer: ViewGroup? = webView.parent as? ViewGroup
        webViewContainer?.removeView(webView)
        webView.destroy()
        webTab.setWebView(null)
    }

    private fun quickDownloadCurrentPage() {
        val view = webTab.getWebView() ?: return
        val url = view.url ?: return
        val videos = videoDetectionTabViewModel.quickDownloadVideosForPage(url)
        if (videos.isEmpty()) {
            val button = tabViewModel.quickDownloadButton.get() ?: return
            when (button.action) {
                QuickDownloadButton.Status.EMPTY -> {
                    val started = pageClient(view)?.retryPageMedia(view) == true
                    showDownloadFeedback(getString(if (started) R.string.page_detecting_video else R.string.page_quick_download_empty))
                }
                QuickDownloadButton.Status.DETECTING -> showDownloadFeedback(getString(button.status.description))
                else -> showDownloadFeedback(getString(R.string.page_quick_download_empty))
            }
            return
        }
        val progress = mainActivity.progressViewModel
        viewLifecycleOwner.lifecycleScope.launch {
            val states = withContext(Dispatchers.IO) { videos.map { it to progress.downloadState(it) } }
            if (!isResumed || view !== webTab.getWebView() || url != view.url) return@launch
            val action = QuickDownloadButton.resolve(false, false, states.map { it.second }).action
            val matching = states.mapNotNull { (video, state) -> video.takeIf { state == action.downloadState } }
            when (action) {
                QuickDownloadButton.Status.READY, QuickDownloadButton.Status.FAILED -> downloadPageVideos(matching, quick = true)
                QuickDownloadButton.Status.PAUSED -> {
                    matching.forEach(progress::resumeVideo)
                    showDownloadFeedback(getString(R.string.page_quick_download_resuming))
                }
                else -> showDownloadFeedback(getString(action.description))
            }
        }
    }

    private fun observeDownloadButtons() {
        val quickEnabled = mainActivity.settingsViewModel.showQuickPageDownload
        val listEnabled = mainActivity.settingsViewModel.getVideoButtonState()
        val progress = mainActivity.progressViewModel
        val model = videoDetectionTabViewModel
        val pageChanges = callbackFlow {
            val inputs = listOf<Observable>(
                quickEnabled, listEnabled, tabViewModel.getTabTextInput(), tabViewModel.isShowProgress,
                model.detectedVideosList, model.hasCheckLoadingsM3u8(), model.hasCheckLoadingsRegular(),
            )
            val callback = object : Observable.OnPropertyChangedCallback() {
                override fun onPropertyChanged(sender: Observable?, propertyId: Int) {
                    trySend(Unit)
                }
            }
            inputs.forEach { it.addOnPropertyChangedCallback(callback) }
            trySend(Unit)
            awaitClose { inputs.forEach { it.removeOnPropertyChangedCallback(callback) } }
        }.conflate()

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                combine(pageChanges, progress.downloadSourceStates, MediaLibrary.changes) { _, _, _ -> Unit }
                    .collectLatest {
                        val showQuick = quickEnabled.get()
                        val showList = listEnabled.get()
                        if (!showQuick && !showList) return@collectLatest
                        val view = webTab.getWebView() ?: return@collectLatest
                        val url = view.url ?: return@collectLatest
                        val videos = if (showList) model.pageVideosForPage(url) else model.quickDownloadVideosForPage(url)
                        val states = if (videos.isEmpty()) emptyList() else withContext(Dispatchers.IO) {
                            videos.map { it to progress.downloadState(it) }
                        }
                        if (view === webTab.getWebView() && url == view.url) {
                            val detecting = model.hasCheckLoadingsM3u8().get() || model.hasCheckLoadingsRegular().get()
                            val loading = tabViewModel.isShowProgress.get()
                            if (showList) tabViewModel.pageDownloadButton.set(
                                QuickDownloadButton.resolve(loading, detecting, states.map { it.second })
                            )
                            if (showQuick) tabViewModel.quickDownloadButton.set(
                                QuickDownloadButton.resolve(loading, detecting, states.mapNotNull { (video, state) ->
                                    state.takeIf { model.isQuickDownloadVideo(video) }
                                })
                            )
                        }
                    }
            }
        }
    }

    private fun downloadPageVideos(videos: List<VideoInfo>, quick: Boolean = false) {
        val names = videoDetectionTabViewModel.formatsTitles.get().orEmpty()
        val selections = videoDetectionTabViewModel.selectedFormats.get().orEmpty()
        val downloads = videos.mapNotNull { info ->
            val formats = info.formats.allFormats()
            val selected = selections[info.id] ?: formats.lastOrNull()?.format.orEmpty()
            val chosenFormats = if (quick && formats.isNotEmpty()) {
                val videoFormats = formats.filterNot { it.vcodec == "none" && it.acodec != "none" }
                val format = videoFormats.lastOrNull { it.format == selected }
                    ?: videoFormats.lastOrNull() ?: return@mapNotNull null
                listOf(format)
            } else formats.filter { it.format == selected }
            downloadInfo(info, names[info.id] ?: info.title, chosenFormats)
        }
        if (quick && downloads.isEmpty()) {
            showDownloadFeedback(getString(R.string.page_quick_download_empty))
            return
        }
        enqueueWebDownloads(downloads, skipDuplicates = quick)
    }

    private fun confirmFileDownload(
        url: String?, userAgent: String?, disposition: String?, mimeType: String?,
    ) {
        val downloadUrl = url?.toHttpUrlOrNull() ?: return
        if (url == tabViewModel.getTabTextInput().get()) tabViewModel.finishLoading()
        if (fileDownloadDialog?.isShowing == true) return
        val fileName = URLUtilCompat.guessFileName(downloadUrl.toString(), disposition, mimeType)
        val extension = fileName.substringAfterLast('.', "").takeIf {
            it.length in 1..16 && it.all(Char::isLetterOrDigit)
        }
        val title = FileNameCleaner.cleanFileName(if (extension == null) fileName else fileName.substringBeforeLast('.'))
        val request = Request.Builder().url(downloadUrl)
        if (!userAgent.isNullOrBlank()) request.header("User-Agent", userAgent)
        val info = VideoInfo(
            downloadUrls = listOf(request.build()),
            title = title,
            ext = extension ?: "bin",
            originalUrl = downloadUrl.toString(),
            isRegularDownload = true,
        )
        fileDownloadDialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.web_file_download_title)
            .setMessage(info.name)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.page_download_one) { _, _ ->
                enqueueWebDownloads(listOf(info), origins = emptyMap())
            }
            .setOnDismissListener { fileDownloadDialog = null }
            .show()
    }

    private fun navigateToDownloads() {
        if (pageDownloadsSheet?.isShowing == true || !isAdded) return
        pageDownloadsSheet = PageDownloadsSheet(
            requireContext(), videoDetectionTabViewModel,
            mainActivity.progressViewModel::downloadState, downloadListener,
            mainActivity.progressViewModel::resumeVideo,
        ) { downloadPageVideos(it) }.also { sheet ->
            sheet.setOnDismissListener {
                if (pageDownloadsSheet === sheet) {
                    pageDownloadsSheet = null
                    if (downloadFeedback?.parent !== dataBinding.containerBrowser) clearDownloadFeedback()
                }
            }
            sheet.show()
        }
    }

    private fun onWebImageLongPress(rawUrl: String) {
        val url = ImageUrls.resolve(rawUrl, webTab.getWebView()?.url.orEmpty())
        if (mainActivity.settingsViewModel.saveImageOnLongPress.get()) {
            saveWebImage(url)
            return
        }
        MaterialAlertDialogBuilder(requireContext())
            .setItems(arrayOf(getString(R.string.image_save_action))) { _, _ -> saveWebImage(url) }
            .show()
    }

    private fun saveWebImage(url: String) {
        val feedbackView = view ?: return
        if (url.startsWith("blob:")) {
            saveBlobImage(url, feedbackView)
            return
        }
        val app = requireContext().applicationContext
        val title = tabViewModel.currentTitle.get().orEmpty()
        val headers = buildMap {
            webTab.getWebView()?.settings?.userAgentString?.let { put("User-Agent", it) }
            webTab.getWebView()?.url?.let { put("Referer", it) }
            CookieManager.getInstance().getCookie(url)?.let { put("Cookie", it) }
        }
        mainActivity.lifecycleScope.launch(Dispatchers.IO) {
            val result = runCatching { WebImageSaver.save(app, okHttpProxyClient.getProxyOkHttpClient(), url, title, headers) }
            withContext(Dispatchers.Main) { showImageSaveResult(feedbackView, result.exceptionOrNull()) }
        }
    }

    private fun clearDownloadFeedback() {
        downloadFeedback?.let { feedback ->
            feedback.removeCallbacks(hideDownloadFeedback)
            (feedback.parent as? ViewGroup)?.removeView(feedback)
        }
        downloadFeedback = null
        downloadFeedbackFailed = false
    }

    private fun showDownloadFeedback(message: String, failed: Boolean = false) {
        if (!isResumed || view == null) return
        val host = pageDownloadsSheet?.takeIf { it.isShowing }
            ?.findViewById<FrameLayout>(com.google.android.material.R.id.design_bottom_sheet)
            ?.takeIf { it.isAttachedToWindow } ?: dataBinding.containerBrowser
        val active = downloadFeedback?.takeIf { it.parent === host }
        if (active != null && downloadFeedbackFailed && !failed) return
        val feedback = active ?: run {
            clearDownloadFeedback()
            createDownloadFeedback(host).also { downloadFeedback = it }
        }
        feedback.showMessage(message, animate = !failed)
        downloadFeedbackFailed = failed
        feedback.removeCallbacks(hideDownloadFeedback)
        val duration = if (failed) 3500 else 1800
        val accessibility = host.context.getSystemService(AccessibilityManager::class.java)
        val timeout = accessibility?.getRecommendedTimeoutMillis(duration, AccessibilityManager.FLAG_CONTENT_TEXT)
            ?: duration
        feedback.postDelayed(hideDownloadFeedback, timeout.toLong())
    }

    private fun createDownloadFeedback(host: ViewGroup): DownloadFeedbackView {
        val feedback = DownloadFeedbackView(host.context)
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        val bottomCenter = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        val layout = if (host is CoordinatorLayout) {
            CoordinatorLayout.LayoutParams(wrap, wrap).apply { gravity = bottomCenter }
        } else {
            FrameLayout.LayoutParams(wrap, wrap, bottomCenter)
        }
        val sideMargin = (12 * host.resources.displayMetrics.density + .5f).toInt()
        layout.setMargins(sideMargin, 0, sideMargin, 0)
        host.addView(feedback, layout)
        return feedback
    }

    private fun showImageSaveResult(feedbackView: View, error: Throwable?) {
        if (view !== feedbackView || !isResumed) return
        if (error != null) {
            showDownloadFeedback(getString(R.string.image_save_failed, error.message.orEmpty()), failed = true)
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (now - lastImageSavedAtMs >= IMAGE_SAVE_SEQUENCE_GAP_MS) consecutiveImagesSaved = 0
        lastImageSavedAtMs = now
        consecutiveImagesSaved++
        showDownloadFeedback(resources.getQuantityString(
            R.plurals.image_save_success, consecutiveImagesSaved, consecutiveImagesSaved,
        ))
    }

    private fun saveBlobImage(url: String, feedbackView: View) {
        val view = webTab.getWebView() ?: return
        val token = "__svdImage" + UUID.randomUUID().toString().replace("-", "")
        view.evaluateJavascript("""
            (function(){ window['$token']=''; fetch(${JSONObject.quote(url)})
              .then(r=>r.blob()).then(b=>{if(b.size>33554432)throw new Error('Image too large');
                var f=new FileReader(); f.onload=()=>window['$token']=f.result;
                f.onerror=()=>window['$token']='error'; f.readAsDataURL(b);})
              .catch(()=>window['$token']='error'); })();
        """.trimIndent(), null)
        var attempts = 0
        val handler = Handler(Looper.getMainLooper())
        val poll = object : Runnable {
            override fun run() {
                if (!isAdded || this@WebTabFragment.view !== feedbackView || attempts++ > 100) {
                    view.evaluateJavascript("delete window['$token']", null)
                    if (this@WebTabFragment.view === feedbackView && isAdded)
                        showDownloadFeedback(getString(R.string.image_save_read_failed), failed = true)
                    return
                }
                view.evaluateJavascript("window['$token'] || ''") { json ->
                    if (this@WebTabFragment.view !== feedbackView || !isAdded) return@evaluateJavascript
                    val data = runCatching { org.json.JSONTokener(json).nextValue() as? String }.getOrNull().orEmpty()
                    when {
                        data.startsWith("data:image/") -> {
                            view.evaluateJavascript("delete window['$token']", null)
                            val app = requireContext().applicationContext
                            val title = tabViewModel.currentTitle.get().orEmpty()
                            mainActivity.lifecycleScope.launch(Dispatchers.IO) {
                                val result = runCatching { WebImageSaver.save(app, okHttpProxyClient.getProxyOkHttpClient(), data, title, emptyMap()) }
                                withContext(Dispatchers.Main) { showImageSaveResult(feedbackView, result.exceptionOrNull()) }
                            }
                        }
                        data == "error" -> {
                            view.evaluateJavascript("delete window['$token']", null)
                            showDownloadFeedback(getString(R.string.image_save_read_failed), failed = true)
                        }
                        else -> handler.postDelayed(this, 100)
                    }
                }
            }
        }
        handler.post(poll)
    }

    private val downloadListener = object : DownloadTabListener {
        override fun onPreviewVideo(
            videoInfo: VideoInfo, format: String, isForce: Boolean
        ) {
            onVideoPreviewPropagate(videoInfo, format, isForce)
        }

        override fun onDownloadVideo(
            videoInfo: VideoInfo, format: String, videoTitle: String
        ) {
            onVideoDownloadPropagate(videoInfo, videoTitle, format)
        }
    }

    @Volatile private var activeWebViewClient: CustomWebViewClient? = null

    private val shouldInterceptPostRequests = WebPostBridge(
        skipPreroll = { host -> mainActivity.settingsViewModel.run {
            isPrerollSkipEnabled.get() && shouldBlockAds(host)
        } },
        cleanPageAds = { host -> mainActivity.settingsViewModel.run {
            isPageAdCleanupEnabled.get() && shouldBlockAds(host)
        } }
    ) { url, _ ->
        if (CustomWebViewClient.isBotChallengeOrCaptcha(url)) {
            return@WebPostBridge false
        }

        val settings = mainActivity.settingsViewModel
        val sourceUrl = activeWebViewClient?.currentAdSourceUrl().orEmpty()
        val isAd = settings.shouldBlockAds(settings.adBlockHost(sourceUrl)) &&
                adBlockEngine.isAd(
                    url,
                    sourceUrl,
                    "xmlhttprequest"
                )
        if (isAd) {
            activeWebViewClient?.traceBlockedRequest(url, sourceUrl, "post")
            AppLogger.d("AdBlock (POST): Blocked $url")
        }
        isAd
    }
}
