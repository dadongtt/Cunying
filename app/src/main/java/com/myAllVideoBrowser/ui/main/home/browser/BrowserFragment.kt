package com.myAllVideoBrowser.ui.main.home.browser

//import com.allVideoDownloaderXmaster.OpenForTesting

import android.os.Bundle
import android.os.PowerManager
import android.view.*
import android.webkit.ServiceWorkerClient
import android.webkit.ServiceWorkerController
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import androidx.activity.addCallback
import androidx.annotation.VisibleForTesting
import androidx.core.content.ContextCompat.getSystemService
import androidx.core.view.GravityCompat
import androidx.databinding.Observable
import androidx.databinding.ObservableField
import androidx.databinding.ObservableInt
import androidx.fragment.app.Fragment
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.viewpager2.adapter.FragmentStateAdapter
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.myAllVideoBrowser.R
import com.myAllVideoBrowser.databinding.FragmentBrowserBinding
import com.myAllVideoBrowser.ui.component.adapter.WebTabsAdapter
import com.myAllVideoBrowser.ui.component.adapter.WebTabsListener
import com.myAllVideoBrowser.ui.main.base.BaseFragment
import com.myAllVideoBrowser.ui.main.history.HistoryViewModel
import com.myAllVideoBrowser.ui.main.home.MainActivity
import com.myAllVideoBrowser.ui.main.home.MainViewModel
import com.myAllVideoBrowser.ui.main.home.browser.detectedVideos.GlobalVideoDetectionModel
import com.myAllVideoBrowser.ui.main.home.browser.homeTab.BrowserHomeFragment
import com.myAllVideoBrowser.ui.main.home.browser.webTab.WebTab
import com.myAllVideoBrowser.ui.main.home.browser.webTab.WebTabFragment
import com.myAllVideoBrowser.ui.main.progress.WrapContentLinearLayoutManager
import com.myAllVideoBrowser.ui.main.settings.SettingsViewModel
import com.myAllVideoBrowser.util.*
import com.myAllVideoBrowser.util.proxy_utils.CustomProxyController
import com.myAllVideoBrowser.util.proxy_utils.OkHttpProxyClient
import com.myAllVideoBrowser.util.proxy_utils.proxy_manager.ProxyManager
import io.reactivex.rxjava3.disposables.CompositeDisposable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject


interface BrowserServicesProvider : TabManagerProvider, PageTabProvider, HistoryProvider,
    WorkerEventProvider, CurrentTabIndexProvider {
    fun showHome() {}
    fun openHomeBookmark(input: String) {}
    fun canNavigateBack(): Boolean = false
    fun canNavigateForward(): Boolean = false
    fun navigateBack(source: String = "navigation_button") {}
    fun navigateForward(source: String = "navigation_button") {}
    suspend fun capturePageForExport() {}
    fun performMenuAction(action: Int) {}
    fun navigationChanged() {}
    fun startBackgroundRefresh(token: String, url: String) {}
    fun finishBackgroundRefresh(token: String) {}
    fun inspectBackgroundRefresh(token: String, url: String) {}
}

interface TabManagerProvider {
    fun getOpenTabEvent(): SingleLiveEvent<WebTab>

    fun getCloseTabEvent(): SingleLiveEvent<WebTab>

    fun getUpdateTabEvent(): SingleLiveEvent<WebTab>

    fun getTabsListChangeEvent(): ObservableField<List<WebTab>>
}

interface PageTabProvider {
    fun getPageTab(position: Int): WebTab
}

interface HistoryProvider {
    fun getHistoryVModel(): HistoryViewModel
}

interface WorkerEventProvider {
    fun getWorkerM3u8MpdEvent(): MutableLiveData<DownloadButtonState>
}

interface CurrentTabIndexProvider {
    fun getCurrentTabIndex(): ObservableInt
}


const val TAB_INDEX_KEY = "TAB_INDEX_KEY"
const val TAB_ID_KEY = "TAB_ID_KEY"
const val BACKGROUND_TAB_INDEX = -2

//@OpenForTesting
class BrowserFragment : BaseFragment(), BrowserServicesProvider {

    companion object {
        fun newInstance() = BrowserFragment()
        var DESKTOP_USER_AGENT =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

        // TODO different agents for different androids
        var MOBILE_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
    }

    private lateinit var tabsAdapter: TabsFragmentStateAdapter

    private lateinit var drawerAdapter: WebTabsAdapter
    private val tabPreviews = com.myAllVideoBrowser.ui.component.TabPreviewCache()
    private var waitingForPageFrame = false
    private val windowListObserver = object : Observable.OnPropertyChangedCallback() {
        override fun onPropertyChanged(sender: Observable?, propertyId: Int) {
            val pages = browserViewModel.tabs.get().orEmpty()
            tabPreviews.retain(pages.map { it.id }.toSet())
            if (view != null) dataBinding.windowsTitle.text = "窗口 ${pages.size}"
            view?.post {
                if (view != null && dataBinding.tabsOverview.visibility == View.VISIBLE) {
                    dataBinding.executePendingBindings()
                    drawerAdapter.setSelectedTab(browserViewModel.currentTab.get())
                }
            }
            mainActivity.updateBrowserNavigationButtons()
        }
    }

    private fun closeWindowsOverview() {
        val overview = dataBinding.tabsOverview
        if (overview.visibility != View.VISIBLE) return
        overview.visibility = View.GONE
        if (overview.isHardwareAccelerated) {
            waitingForPageFrame = true
            overview.viewTreeObserver.registerFrameCommitCallback {
                if (view != null && dataBinding.tabsOverview === overview) waitingForPageFrame = false
            }
        }
    }

    private fun WebTab.previewUrl(): String? = if (showsHome()) null else getUrl()

    private fun captureCurrentTabPreview() {
        val page = selectedPage() ?: return
        val url = page.previewUrl()
        val source = if (url == null) {
            childFragmentManager.fragments.filterIsInstance<BrowserHomeFragment>()
                .firstOrNull { it.representsTab(page.id) }?.view
        } else {
            page.getWebView()?.takeIf { it.url == url && it.progress == 100 }
        } ?: return
        val browserView = view ?: return
        // Request the latest rendered frame while the page is still uncovered.
        tabPreviews.capture(mainActivity.window, source) { bitmap ->
            if (view !== browserView || !isResumed || !source.isAttachedToWindow) return@capture
            val current = selectedPage() ?: return@capture
            if (current.id != page.id || current.previewUrl() != url) return@capture
            tabPreviews.put(page.id, url, bitmap)
            if (dataBinding.tabsOverview.visibility == View.VISIBLE) drawerAdapter.refreshPreview(page.id)
        }
    }

    private fun showWindowsOverview(capturePreview: Boolean) {
        if (capturePreview && !waitingForPageFrame && isResumed) captureCurrentTabPreview()
        dataBinding.windowsTitle.text = "窗口 ${browserViewModel.tabs.get().orEmpty().size}"
        dataBinding.executePendingBindings()
        val selectedPreview = drawerAdapter.prepareOverview(browserViewModel.tabs.get().orEmpty(), browserViewModel.currentTab.get())
        dataBinding.tabsOverview.visibility = View.VISIBLE
        dataBinding.tabsList.scrollToPosition(selectedPreview.coerceAtLeast(0))
    }

    @Inject
    lateinit var viewModelFactory: ViewModelProvider.Factory

    @Inject
    lateinit var mainActivity: MainActivity

    @Inject
    lateinit var appUtil: AppUtil

    @Inject
    lateinit var proxyController: CustomProxyController

    @Inject
    lateinit var sharedPrefHelper: SharedPrefHelper

    @Inject
    lateinit var okHttpProxyClient: OkHttpProxyClient

    @VisibleForTesting
    internal lateinit var dataBinding: FragmentBrowserBinding

    private lateinit var browserViewModel: BrowserViewModel

    private lateinit var mainViewModel: MainViewModel

    private lateinit var historyModel: HistoryViewModel

    private lateinit var settingsModel: SettingsViewModel

    private lateinit var videoDetectionModel: GlobalVideoDetectionModel

    private val compositeDisposable = CompositeDisposable()

    private val recentPages = java.util.ArrayDeque<String>()
    private var backgroundTab: WebTab? = null
    private var backgroundFragment: WebTabFragment? = null
    private var refreshReturnTab: String? = null
    private fun removeHiddenRefresh() {
        val orphan = if (backgroundFragment == null) backgroundTab?.getWebView() else null
        backgroundFragment?.let { fragment ->
            if (!childFragmentManager.isStateSaved) childFragmentManager.beginTransaction().remove(fragment).commitNow()
        }
        backgroundFragment = null
        orphan?.let { view ->
            view.stopLoading(); (view.parent as? ViewGroup)?.removeView(view); view.destroy()
        }
        backgroundTab = null
        dataBinding.inspectBackgroundRefresh.visibility = View.GONE
    }
    override fun startBackgroundRefresh(token: String, url: String) {
        if (!isAdded || childFragmentManager.isStateSaved) {
            mainActivity.progressViewModel.cancelRecovery(token); return
        }
        removeHiddenRefresh()
        backgroundTab = WebTab(url, "刷新下载地址", id = "refresh-$token", refreshToken = token)
        val fragment = WebTabFragment.newInstance().apply {
            arguments = Bundle().apply { putInt(TAB_INDEX_KEY, BACKGROUND_TAB_INDEX) }
        }
        backgroundFragment = fragment
        childFragmentManager.beginTransaction().add(R.id.background_refresh_container, fragment, "background-refresh")
            .setMaxLifecycle(fragment, androidx.lifecycle.Lifecycle.State.STARTED).commitNow()
        dataBinding.inspectBackgroundRefresh.visibility = View.VISIBLE
        dataBinding.inspectBackgroundRefresh.setOnClickListener {
            mainActivity.progressViewModel.inspectRefresh(mainActivity.progressViewModel.activeRefreshDownloadId() ?: return@setOnClickListener)
        }
    }
    override fun inspectBackgroundRefresh(token: String, url: String) {
        val existing = browserViewModel.tabs.get().orEmpty().indexOfFirst { it.refreshToken == token }
        if (existing >= 0) { browserViewModel.currentTab.set(existing); return }
        refreshReturnTab = selectedPage()?.id
        removeHiddenRefresh()
        browserViewModel.openPageEvent.value = WebTab(url, "刷新下载地址", refreshToken = token)
        closeWindowsOverview()
    }
    override fun finishBackgroundRefresh(token: String) {
        if (backgroundTab?.refreshToken == token) removeHiddenRefresh()
        val pages = browserViewModel.tabs.get().orEmpty()
        val selected = selectedPage()
        val filtered = pages.filterNot { it.refreshToken == token }
        if (filtered.size != pages.size) {
            val remaining = WindowTabs.withFallback(filtered)
            val target = if (selected?.refreshToken == token) refreshReturnTab else selected?.id
            browserViewModel.tabs.set(remaining)
            browserViewModel.currentTab.set(remaining.indexOfFirst { it.id == target }.coerceAtLeast(0))
        }
        refreshReturnTab = null
        mainActivity.updateBrowserNavigationButtons()
    }
    private fun selectedPage(): WebTab? = browserViewModel.tabs.get()?.getOrNull(browserViewModel.currentTab.get())

    override fun performMenuAction(action: Int) {
        val selected = selectedPage() ?: return
        childFragmentManager.fragments.filterIsInstance<BaseWebTabFragment>().firstOrNull {
            if (selected.showsHome()) it is BrowserHomeFragment && it.representsTab(selected.id)
            else it is WebTabFragment && it.representsTab(selected.id)
        }?.performSettingsAction(action)
    }

    override fun showHome() {
        closeWindowsOverview()
        val page = selectedPage()
        if (page?.showsHome() == true) { mainActivity.updateBrowserNavigationButtons(); return }
        if (page != null) {
            page.getWebView()?.let { view ->
                page.restoredPosition = VisitedPagePositions.Position(view.scrollX, view.scrollY)
                page.pageHistory.remember(view.copyBackForwardList().currentIndex, view.url, view.scrollX, view.scrollY)
            }
            page.showHome(allowBack = true)
            browserViewModel.homeHistory.clear()
            browserViewModel.tabs.set(browserViewModel.tabs.get().orEmpty().toList())
        }
        mainActivity.updateBrowserNavigationButtons()
    }

    override fun openHomeBookmark(input: String) {
        val target = selectedPage() ?: return
        val requested = com.myAllVideoBrowser.ui.main.home.browser.webTab.WebTabFactory.createWebTabFromInput(input)
        if (target.isHome() || target.isStartPage()) {
            browserViewModel.visitLinks.closed(target.id)
        }
        val destination = WindowTabs.openBookmark(target, requested)
        browserViewModel.tabs.set(browserViewModel.tabs.get().orEmpty().map { if (it.id == target.id) destination else it })
        browserViewModel.homeHistory.clear()
        closeWindowsOverview()
        mainActivity.updateBrowserNavigationButtons()
    }

    private fun resumeHomePage(page: WebTab, historyOffset: Int? = null) {
        page.pendingHomeHistoryOffset = historyOffset
        page.resumePage()
        browserViewModel.tabs.set(browserViewModel.tabs.get().orEmpty().toList())
        mainActivity.updateBrowserNavigationButtons()
    }
    private fun ensureHomeTab(): WebTab {
        val pages = browserViewModel.tabs.get().orEmpty()
        return pages.firstOrNull { it.isHome() } ?: WebTab.HOME_TAB.also {
            browserViewModel.tabs.set(pages + it)
        }
    }
    private fun historyKey(page: WebTab): Pair<Int, String> {
        if (page.isHome()) return 0 to ""
        return if (page.pageHistory.size > 0) page.pageHistory.snapshotIndex() to page.pageHistory.current?.url.orEmpty()
        else (page.getWebView()?.copyBackForwardList()?.currentIndex ?: 0) to (page.getWebView()?.url ?: page.getUrl())
    }
    private fun tabIds() = browserViewModel.tabs.get().orEmpty().map { it.id }.toSet()
    private fun crossedForward(page: WebTab): String? {
        val key = historyKey(page)
        return browserViewModel.visitLinks.forward(page.id, key.first, key.second, tabIds())
    }
    private fun selectTab(id: String) {
        val pages = browserViewModel.tabs.get().orEmpty()
        val index = pages.indexOfFirst { it.id == id }
        if (index >= 0) browserViewModel.currentTab.set(index)
    }
    private fun canForwardIn(page: WebTab): Boolean = if (page.pageHistory.size > 0) page.pageHistory.canForward
        else page.getWebView()?.canGoForward() == true

    private fun performSelectedHistory(page: WebTab, offset: Int, source: String): Boolean {
        fun fragment() = childFragmentManager.fragments.filterIsInstance<WebTabFragment>()
            .firstOrNull { it.representsTab(page.id) }
        val current = fragment()
        if (current != null && page.getWebView() != null) return current.navigatePageHistory(offset, source)
        val visits = page.pageHistory
        val available = if (offset < 0) visits.canBack ||
            visits.size == 0 && page.getWebView()?.canGoBack() == true else canForwardIn(page)
        if (available) dataBinding.root.post {
            if (selectedPage()?.id == page.id) fragment()?.navigatePageHistory(offset, source)
        }
        return available
    }

    override fun canNavigateBack(): Boolean {
        val page = selectedPage() ?: return false
        if (page.homeVisible) return page.homeBackEnabled || page.pageHistory.hasPageBeforeHome
        if (page.isHome()) return browserViewModel.homeHistory.anchor?.tabId in tabIds()
        if (page.isStartPage()) return browserViewModel.visitLinks.parent(page.id, tabIds())
            .let { it != page.id && it in tabIds() }
        // A root document still has its source tab (or the bookmark home).
        return true
    }
    override fun canNavigateForward(): Boolean {
        val page = selectedPage() ?: return false
        if (page.homeVisible) return true
        if (crossedForward(page) != null) return true
        if (page.isHome()) return false
        val key = historyKey(page)
        return canForwardIn(page) ||
            browserViewModel.homeHistory.canReturnHome(page.id, key.first, key.second, false)
    }
    private fun traceBack(page: WebTab?, source: String, route: String) {
        if (!com.myAllVideoBrowser.util.DiagnosticSettings.detailed) return
        val native = page?.getWebView()?.copyBackForwardList()
        val visits = page?.pageHistory
        AppLogger.browser("event=back_route source=$source route=$route tab=${page?.id} logical=${visits?.snapshotIndex()}/${visits?.size} moving=${visits?.isMoving} native=${native?.currentIndex}/${native?.size}")
    }
    override fun navigateBack(source: String) {
        val page = selectedPage() ?: return
        if (page.homeVisible) {
            if (page.homeBackEnabled) resumeHomePage(page)
            else if (page.pageHistory.hasPageBeforeHome) resumeHomePage(page, -1)
        } else if (page.isHome()) {
            traceBack(page, source, "home_anchor")
            browserViewModel.homeHistory.anchor?.tabId?.let(::selectTab)
        } else if (performSelectedHistory(page, -1, source)) {
            traceBack(page, source, "page_history")
        } else {
            page.getWebView()?.let { view ->
                page.pageHistory.remember(view.copyBackForwardList().currentIndex, view.url, view.scrollX, view.scrollY)
            }
            val parent = if (page.pageHistory.startsAtHome) null else browserViewModel.visitLinks.parent(page.id, tabIds())
            val parentPage = browserViewModel.tabs.get().orEmpty().firstOrNull { it.id == parent }
            if (parentPage == null) {
                traceBack(page, source, "same_window_home")
                page.showHome(allowBack = false)
                browserViewModel.homeHistory.clear()
                browserViewModel.tabs.set(browserViewModel.tabs.get().orEmpty().toList())
                mainActivity.updateBrowserNavigationButtons()
                return
            }
            traceBack(page, source, if (parentPage.isHome()) "root_home" else "parent_tab")
            val key = historyKey(parentPage)
            browserViewModel.visitLinks.returned(page.id, parentPage.id, key.first, key.second)
            if (parentPage.isHome()) browserViewModel.homeHistory.clear()
            selectTab(parentPage.id)
        }
        mainActivity.updateBrowserNavigationButtons()
    }
    override fun navigateForward(source: String) {
        val page = selectedPage() ?: return
        if (page.homeVisible) {
            resumeHomePage(page, 1.takeIf { page.homeBackEnabled && page.pageHistory.hasHomeBeforeForwardPage })
            return
        }
        val cross = crossedForward(page)
        if (cross != null) selectTab(cross)
        else if (page.pageHistory.hasHomeBeforeForwardPage) { showHome(); return }
        else if (!page.isHome() && !performSelectedHistory(page, 1, source)) {
            val key = historyKey(page)
            if (browserViewModel.homeHistory.canReturnHome(page.id, key.first, key.second, false))
                selectTab(ensureHomeTab().id)
        }
        mainActivity.updateBrowserNavigationButtons()
    }
    override suspend fun capturePageForExport() {
        if (mainViewModel.currentItem.get() != 0) return
        val view = selectedPage()?.takeUnless { it.showsHome() }?.getWebView() ?: return
        (view.webViewClient as? CustomWebViewClient)?.capturePageForExport(view)
    }
    override fun navigationChanged() {
        if (!::browserViewModel.isInitialized) return
        selectedPage()?.takeUnless { it.showsHome() }?.let { page ->
            if (page.refreshToken == null) browserViewModel.lastStableTabId = page.id
            val view = page.getWebView()
            if (view != null) {
                recentPages.remove(page.id); recentPages.addLast(page.id)
                val key = historyKey(page)
                browserViewModel.visitLinks.validate(page.id, key.first, key.second)
                val anchor = browserViewModel.homeHistory.anchor
                browserViewModel.homeHistory.validate(page.id, key.first,
                    anchor?.let { page.pageHistory.snapshot().getOrNull(it.index)?.url ?: view.copyBackForwardList().getItemAtIndex(it.index)?.url })
            }
        }
        val pages = browserViewModel.tabs.get().orEmpty()
        val detached = pages.filter { it.getWebView()?.parent == null && it.getWebView() != null }
        if (detached.size > 3) detached.sortedBy { recentPages.indexOf(it.id) }.take(detached.size - 3).forEach { page ->
            page.getWebView()?.let { view ->
                page.savedWebState = Bundle().also { view.saveState(it) }
                page.restoredPosition = VisitedPagePositions.Position(view.scrollX, view.scrollY)
                view.stopLoading(); view.destroy(); page.setWebView(null)
            }
        }
        mainActivity.updateBrowserNavigationButtons()
    }

    private val buttonStateCallback = object :
        Observable.OnPropertyChangedCallback() {
        override fun onPropertyChanged(sender: Observable?, propertyId: Int) {
            lifecycleScope.launch(Dispatchers.Main) {
                browserViewModel.workerM3u8MpdEvent.value =
                    videoDetectionModel.downloadButtonState.get()
            }
        }
    }

    @Volatile private var serviceWorkerProbes: PageResourceProbes? = null
    private val serviceWorkerClient = object : ServiceWorkerClient() {
        override fun shouldInterceptRequest(request: WebResourceRequest): WebResourceResponse? {
            val probes = serviceWorkerProbes ?: return null
            val url = request.url.toString()
            val accept = request.requestHeaders.orEmpty().entries
                .firstOrNull { it.key.equals("Accept", true) }?.value.orEmpty()
            if (!ResourceProbePolicy.shouldProbe(url, request.method, request.isForMainFrame, accept) ||
                CustomWebViewClient.isBotChallengeOrCaptcha(url)) return null

            val isM3u8Check = settingsModel.isCheckIfEveryRequestOnM3u8.get()
            val isMp4Check = settingsModel.getIsCheckEveryRequestOnMp4Video().get()
            val isCheckOnAudio = settingsModel.isCheckOnAudio.get()

            if (isM3u8Check || isMp4Check) {
                probes.submit(url, probes.generation) {
                    val requestWithCookies = runCatching {
                        CookieUtils.webResourceRequestToOkHttpRequest(request)
                    }.getOrNull() ?: return@submit
                    val contentType = VideoUtils.probeContentType(url, requestWithCookies.headers, okHttpProxyClient)
                    withContext(Dispatchers.Main) {
                        if (contentType == ContentType.MPD || contentType == ContentType.M3U8 ||
                            url.contains(".m3u8") || url.contains(".mpd") || url.contains(".txt")) {
                            if (isM3u8Check) videoDetectionModel.verifyLinkStatus(requestWithCookies, "", true)
                        } else if (contentType == ContentType.VIDEO && isMp4Check ||
                            contentType == ContentType.AUDIO && isCheckOnAudio) {
                            videoDetectionModel.checkRegularVideoOrAudio(requestWithCookies, isCheckOnAudio, isMp4Check)
                        }
                    }
                }
            }

            return null
        }
    }

    inner class TabsFragmentStateAdapter(private var webTabsRoutes: List<WebTab>) :
        FragmentStateAdapter(this) {
        fun setRoutes(newRoutes: List<WebTab>) {
            webTabsRoutes = newRoutes

            notifyDataSetChanged()
        }

        override fun getItemCount(): Int = webTabsRoutes.size

        override fun getItemId(position: Int): Long {
            return (webTabsRoutes[position].id + if (webTabsRoutes[position].showsHome()) ":start" else "").hashCode().toLong()
        }

        override fun containsItem(itemId: Long): Boolean {
            val webTab = webTabsRoutes.find { (it.id + if (it.showsHome()) ":start" else "").hashCode().toLong() == itemId }
            return webTab != null
        }

        override fun createFragment(position: Int): Fragment {
            if (webTabsRoutes[position].showsHome()) {
                return BrowserHomeFragment.newInstance(webTabsRoutes[position].id)
            }

            return createTabFragment(position)
        }
    }

    override fun getOpenTabEvent(): SingleLiveEvent<WebTab> {
        return browserViewModel.openPageEvent
    }

    override fun getCloseTabEvent(): SingleLiveEvent<WebTab> {
        return browserViewModel.closePageEvent
    }

    override fun getUpdateTabEvent(): SingleLiveEvent<WebTab> {
        return browserViewModel.updateWebTabEvent
    }

    override fun getTabsListChangeEvent(): ObservableField<List<WebTab>> {
        return browserViewModel.tabs
    }

    private fun setWebAudioMuted(muted: Boolean) {
        browserViewModel.tabs.get().orEmpty().forEach { tab ->
            tab.getWebView()?.let { WebViewAudio.setMuted(it, muted) }
        }
        backgroundTab?.getWebView()?.let { WebViewAudio.setMuted(it, muted) }
    }

    override fun getPageTab(position: Int): WebTab {
        if (position == BACKGROUND_TAB_INDEX) return backgroundTab ?: WebTab("about:blank", "地址刷新已停止", id = "refresh-stopped")
        val list = browserViewModel.tabs.get() ?: listOf(WebTab.HOME_TAB)
        if (position in list.indices) {
            return list[position]
        }
        return WebTab("error", "error")
    }

    private fun createTabFragment(index: Int): Fragment {
        val fragment = WebTabFragment.newInstance().apply {
            val args = Bundle().apply {
                putInt(TAB_INDEX_KEY, index)
                putString(TAB_ID_KEY, getPageTab(index).id)
            }
            arguments = args
        }

        return fragment
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        mainViewModel = mainActivity.mainViewModel
        browserViewModel = ViewModelProvider(this, viewModelFactory)[BrowserViewModel::class.java]
        historyModel = mainActivity.historyViewModel
        videoDetectionModel =
            ViewModelProvider(this, viewModelFactory)[GlobalVideoDetectionModel::class.java]

        videoDetectionModel.settingsModel = mainActivity.settingsViewModel
        browserViewModel.settingsModel = mainActivity.settingsViewModel
        settingsModel = mainActivity.settingsViewModel

        if (ProxyManager.isProxySupported()) {
            try {
                val swController = ServiceWorkerController.getInstance()
                swController.setServiceWorkerClient(serviceWorkerClient)
                swController.serviceWorkerWebSettings.allowContentAccess = true
            } catch (t: Throwable) {
                AppLogger.e("ServiceWorker initialization failed: ${t.message}")
            }
        } else {
            AppLogger.d("Skipping ServiceWorker init: WebView version too old.")
        }

        mainActivity.mainViewModel.browserServicesProvider = this

        tabsAdapter = TabsFragmentStateAdapter(emptyList())

        drawerAdapter = WebTabsAdapter(
            emptyList(), tabsListener, { tab -> tabPreviews.get(tab.id, tab.previewUrl()) }, browserViewModel.previewOrder,
        )

        val webTabsManagerLayout = androidx.recyclerview.widget.GridLayoutManager(context, 2)

        dataBinding = FragmentBrowserBinding.inflate(inflater, container, false).apply {
            this.viewPager.adapter = tabsAdapter
            this.viewPager.isUserInputEnabled = false
            this.tabsList.layoutManager = webTabsManagerLayout
            this.tabsList.adapter = drawerAdapter

            this.viewModel = browserViewModel
        }

        androidx.recyclerview.widget.ItemTouchHelper(object : androidx.recyclerview.widget.ItemTouchHelper.SimpleCallback(
            0, androidx.recyclerview.widget.ItemTouchHelper.LEFT or androidx.recyclerview.widget.ItemTouchHelper.RIGHT
        ) {
            override fun onMove(recyclerView: androidx.recyclerview.widget.RecyclerView,
                holder: androidx.recyclerview.widget.RecyclerView.ViewHolder,
                target: androidx.recyclerview.widget.RecyclerView.ViewHolder) = false
            override fun getSwipeThreshold(holder: androidx.recyclerview.widget.RecyclerView.ViewHolder) = .45f
            override fun onSwiped(holder: androidx.recyclerview.widget.RecyclerView.ViewHolder, direction: Int) {
                val page = drawerAdapter.pageAt(holder.bindingAdapterPosition)
                if (page != null && dataBinding.tabsOverview.visibility == View.VISIBLE)
                    browserViewModel.closePageEvent.value = page
                else drawerAdapter.notifyDataSetChanged()
            }
        }).attachToRecyclerView(dataBinding.tabsList)

        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner) {
            onBackPressed()
        }

        videoDetectionModel.downloadButtonState.addOnPropertyChangedCallback(buttonStateCallback)


        return dataBinding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        serviceWorkerProbes = PageResourceProbes(viewLifecycleOwner.lifecycleScope, maxPending = 8)
        viewLifecycleOwner.lifecycleScope.launch {
            mainActivity.sharedPrefHelper.browserMuted.collect(::setWebAudioMuted)
        }
        browserViewModel.start()
        dataBinding.closeAllTabs.setOnClickListener { closeAllTabs() }
        dataBinding.closeOtherTabs.setOnClickListener { closeOtherTabs() }
        dataBinding.backFromWindows.setOnClickListener { closeWindowsOverview() }
        dataBinding.addWindow.setOnClickListener {
            closeWindowsOverview()
            browserViewModel.openPageEvent.value = WebTab(BrowserSession.START_URL, "主页")
        }
        browserViewModel.tabs.addOnPropertyChangedCallback(windowListObserver)
        handlePressWebTabEvent()
        handleOpenTabEvent()
        handleCloseWebTabEventEvent()
        handleOpenNavDrawerEvent()
        handleUpdateWebTabEventEvent()
        checkIsPowerSaveMode()
    }

    override fun onDestroyView() {
        serviceWorkerProbes?.close()
        serviceWorkerProbes = null
        browserViewModel.tabs.removeOnPropertyChangedCallback(windowListObserver)
        tabPreviews.clear()
        waitingForPageFrame = false
        backgroundTab?.refreshToken?.let(mainActivity.progressViewModel::cancelRecovery)
        removeHiddenRefresh()
        browserViewModel.tabs.get().orEmpty().forEach { page ->
            page.getWebView()?.let { view ->
                page.savedWebState = Bundle().also { view.saveState(it) }
                page.restoredPosition = VisitedPagePositions.Position(view.scrollX, view.scrollY)
                (view.parent as? ViewGroup)?.removeView(view)
                view.destroy(); page.setWebView(null)
            }
        }
        videoDetectionModel.downloadButtonState.removeOnPropertyChangedCallback(buttonStateCallback)
        super.onDestroyView()
        browserViewModel.stop()
        videoDetectionModel.stop()
        compositeDisposable.clear()
    }

    override fun onPause() {
        if (::browserViewModel.isInitialized) browserViewModel.saveSession()
        super.onPause()
    }

    override fun getHistoryVModel(): HistoryViewModel {
        return this.historyModel
    }

    override fun getWorkerM3u8MpdEvent(): MutableLiveData<DownloadButtonState> {
        return browserViewModel.workerM3u8MpdEvent
    }

    override fun getCurrentTabIndex(): ObservableInt {
        return browserViewModel.currentTab
    }

    private val tabsListener = object : WebTabsListener {
        override fun onCloseTabClicked(webTab: WebTab) {

            browserViewModel.closePageEvent.value = webTab
        }

        override fun onSelectTabClicked(webTab: WebTab) {
            browserViewModel.selectWebTabEvent.value = webTab
        }
    }

    private fun handlePressWebTabEvent() {
        browserViewModel.selectWebTabEvent.observe(viewLifecycleOwner) { webTab ->
            val index = browserViewModel.tabs.get().orEmpty().indexOfFirst { it.id == webTab.id }
            if (index < 0) return@observe
            closeWindowsOverview()
            if (webTab.refreshToken == null) browserViewModel.homeHistory.clear()
            browserViewModel.currentTab.set(index)
        }
    }

    // TODO: Show dialog with variants: "Open in New Tab", "Load in Current Tab", "Block", "Don't show again"
    private fun handleOpenTabEvent() {
        browserViewModel.openPageEvent.observe(viewLifecycleOwner) { webTab ->
            if (webTab.refreshToken == null) browserViewModel.homeHistory.clear()
            val start = selectedPage()?.takeIf { it.isStartPage() && !webTab.isStartPage() && webTab.refreshToken == null }
            if (start != null) {
                // Replace this empty start window instead of opening an extra window for its first URL.
                webTab.id = start.id
                val pages = browserViewModel.tabs.get().orEmpty().map { if (it.id == start.id) webTab else it }
                browserViewModel.tabs.set(pages)
                mainActivity.updateBrowserNavigationButtons()
                return@observe
            }
            selectedPage()?.let { source ->
                source.getWebView()?.let { view ->
                    source.pageHistory.remember(view.copyBackForwardList().currentIndex, view.url, view.scrollX, view.scrollY)
                }
                if (webTab.refreshToken == null) browserViewModel.visitLinks.opened(webTab.id, source.id)
            }
            val newList = browserViewModel.tabs.get()?.plus(webTab) ?: emptyList()
            browserViewModel.tabs.set(newList)
            val index = newList.indexOf(webTab)
            browserViewModel.currentTab.set(index.coerceAtLeast(0))
        }
    }

    private fun closeOtherTabs() {
        val pages = browserViewModel.tabs.get().orEmpty()
        val selectedId = selectedPage()?.id
        val result = WindowTabs.closeOthers(pages, selectedId)
        if (result.removed.isNotEmpty()) closeTabs(result)
        closeWindowsOverview()
    }

    private fun closeAllTabs() {
        closeTabs(WindowTabs.closeAll(browserViewModel.tabs.get().orEmpty()), clearHomeHistory = true)
        closeWindowsOverview()
    }

    private fun closeTabs(result: WindowTabs.Result, clearHomeHistory: Boolean = false) {
        val remaining = result.pages
        val toClose = result.removed

        val attachedTabs = childFragmentManager.fragments.filterIsInstance<WebTabFragment>()
        val anchor = browserViewModel.homeHistory.anchor
        if (clearHomeHistory || toClose.any { it.isHome() } || anchor != null && remaining.none { it.id == anchor.tabId }) {
            browserViewModel.homeHistory.clear()
        }
        toClose.forEach { browserViewModel.visitLinks.closed(it.id) }
        browserViewModel.tabs.set(remaining)
        browserViewModel.currentTab.set(result.selected)
        for (tab in toClose) {
            tab.refreshToken?.let(mainActivity.progressViewModel::cancelRecovery)
            // Tabs whose fragments were evicted still own a detached WebView.
            if (attachedTabs.none { it.representsTab(tab.id) }) {
                tab.getWebView()?.destroy()
                tab.setWebView(null)
            }
        }
        mainActivity.updateBrowserNavigationButtons()
    }

    private fun handleCloseWebTabEventEvent() {
        browserViewModel.closePageEvent.observe(viewLifecycleOwner) { webTab ->
            webTab.refreshToken?.let(mainActivity.progressViewModel::cancelRecovery)
            if (webTab.id == backgroundTab?.id) { removeHiddenRefresh(); return@observe }
            val selectedId = selectedPage()?.id
            val pages = browserViewModel.tabs.get().orEmpty()
            val result = WindowTabs.close(pages, selectedId, webTab.id)
            if (result.removed.isEmpty()) return@observe
            browserViewModel.visitLinks.closed(webTab.id)
            if (webTab.isHome() || browserViewModel.homeHistory.anchor?.tabId == webTab.id) browserViewModel.homeHistory.clear()
            browserViewModel.tabs.set(result.pages)
            browserViewModel.currentTab.set(result.selected)
            if (result.removed.size == pages.size) closeWindowsOverview()
            val attached = childFragmentManager.fragments.filterIsInstance<WebTabFragment>().any { it.representsTab(webTab.id) }
            if (!attached) { webTab.getWebView()?.destroy(); webTab.setWebView(null) }
            mainActivity.updateBrowserNavigationButtons()
        }
    }

    private fun handleUpdateWebTabEventEvent() {
        browserViewModel.updateWebTabEvent.observe(viewLifecycleOwner) { webTab ->
            if (webTab.id == backgroundTab?.id) { backgroundTab = webTab; return@observe }
            if (webTab.refreshToken != null && browserViewModel.tabs.get().orEmpty().none { it.id == webTab.id }) return@observe
            val tabs = browserViewModel.tabs.get()?.toMutableList()
            val tabToUpdate = tabs?.find { it.id == webTab.id }
            val updateIndex = tabs?.indexOf(tabToUpdate)

            if (updateIndex != null && updateIndex in tabs.indices) {
                tabToUpdate?.let { previous ->
                    webTab.pageHistory = previous.pageHistory
                    webTab.homeVisible = previous.homeVisible
                    webTab.homeBackEnabled = previous.homeBackEnabled
                    webTab.pendingNavigation = previous.pendingNavigation
                    if (webTab.savedWebState == null) webTab.savedWebState = previous.savedWebState
                    if (webTab.restoredPosition == null) webTab.restoredPosition = previous.restoredPosition
                }
                tabs[updateIndex] = webTab
            }

            browserViewModel.tabs.set(tabs ?: emptyList())
        }
    }

    private fun handleOpenNavDrawerEvent() {
        mainViewModel.openNavDrawerEvent.observe(viewLifecycleOwner) { capturePreview ->
            if (dataBinding.tabsOverview.visibility == View.VISIBLE) closeWindowsOverview()
            else showWindowsOverview(capturePreview == true)
        }
    }

    private fun checkIsPowerSaveMode() {
        val context = this.requireContext()
        val pwManager = getSystemService(context, PowerManager::class.java)
        if (pwManager?.isPowerSaveMode == true) {
            MaterialAlertDialogBuilder(context).setTitle(R.string.warning)
                .setMessage(R.string.powerSave).setPositiveButton(
                    R.string.ok
                ) { dialog, _ ->
                    dialog.dismiss()
                }.show()
        }
    }

    private fun onBackPressed() {
        if (dataBinding.tabsOverview.visibility == View.VISIBLE) {
            traceBack(selectedPage(), "system", "close_drawer")
            closeWindowsOverview()
            return
        }
        if ((mainViewModel.currentItem.get() ?: 0) > 0) {
            traceBack(selectedPage(), "system", "return_browser")
            mainViewModel.currentItem.set(0)
            return
        }

        val page = selectedPage()
        if (page == null || page.showsHome()) {
            val home = page?.let { selected ->
                childFragmentManager.fragments.filterIsInstance<BrowserHomeFragment>()
                    .firstOrNull { it.representsTab(selected.id) }
            }
            if (home?.cancelShortcutEditing() == true) return
            if (canNavigateBack()) navigateBack("system") else {
                traceBack(page, "system", "exit")
                mainActivity.requestBrowserExit()
            }
            return
        }
        val fragment = childFragmentManager.fragments.filterIsInstance<WebTabFragment>()
            .firstOrNull { it.representsTab(page.id) }
        if (fragment?.exitFullscreenForBack() == true) {
            traceBack(page, "system", "exit_fullscreen")
            return
        }

        if (canNavigateBack()) {
            navigateBack("system")
        } else {
            traceBack(page, "system", "root_home")
            browserViewModel.homeHistory.clear()
            val home = ensureHomeTab()
            selectTab(home.id)
            browserViewModel.lastStableTabId = home.id
            mainActivity.updateBrowserNavigationButtons()
        }
    }

}
