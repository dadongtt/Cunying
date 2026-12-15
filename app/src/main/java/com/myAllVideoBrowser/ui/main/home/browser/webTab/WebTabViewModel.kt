package com.myAllVideoBrowser.ui.main.home.browser.webTab

import android.webkit.WebView
import androidx.databinding.Observable
import androidx.databinding.ObservableBoolean
import androidx.databinding.ObservableField
import androidx.databinding.ObservableInt
import androidx.lifecycle.viewModelScope
import com.myAllVideoBrowser.data.local.room.entity.HistoryItem
import com.myAllVideoBrowser.data.repository.HistoryRepository
import com.myAllVideoBrowser.ui.main.base.BaseViewModel
import com.myAllVideoBrowser.ui.main.home.browser.CustomWebViewClient
import com.myAllVideoBrowser.util.AppLogger
import com.myAllVideoBrowser.util.PageVisitHistory
import com.myAllVideoBrowser.util.SingleLiveEvent
import com.myAllVideoBrowser.util.scheduler.BaseSchedulers
import io.reactivex.rxjava3.core.BackpressureStrategy
import io.reactivex.rxjava3.core.Flowable
import io.reactivex.rxjava3.subjects.PublishSubject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject

class WebTabViewModel @Inject constructor(
    private val historyRepository: HistoryRepository,
    private val baseSchedulers: BaseSchedulers,
) : BaseViewModel() {
    val isTabInputFocused = ObservableBoolean(false)
    val changeTabFocusEvent = SingleLiveEvent<Boolean>()
    val thisTabIndex = ObservableInt(-1)
    lateinit var tabPublishSubject: PublishSubject<String>
    var listTabSuggestions: ObservableField<MutableList<HistoryItem>> = ObservableField(
        mutableListOf()
    )
    val isShowProgress = ObservableBoolean(false)
    val quickDownloadButton = ObservableField(QuickDownloadButton())
    val pageDownloadButton = ObservableField(QuickDownloadButton())

    fun resetDownloadButtons() {
        val loading = QuickDownloadButton()
        quickDownloadButton.set(loading)
        pageDownloadButton.set(loading)
    }
    val progress = ObservableInt(0)

    val currentTitle = ObservableField("")
    val addressDisplay = ObservableField("")
    private val titleCallback = object : Observable.OnPropertyChangedCallback() {
        override fun onPropertyChanged(sender: Observable?, propertyId: Int) { updateAddressDisplay() }
    }
    private fun updateAddressDisplay() {
        if (!isTabInputFocused.get()) addressDisplay.set(currentTitle.get()?.takeIf { it.isNotBlank() } ?: tabUrl.get().orEmpty())
    }
    var userAgent = ObservableField("")

    // This events from BrowserFragment
    lateinit var openPageEvent: SingleLiveEvent<WebTab>
    lateinit var closePageEvent: SingleLiveEvent<WebTab>

    data class PageLoad(val url: String, val fromHomeBookmark: Boolean)
    val loadPageEvent = SingleLiveEvent<PageLoad>()

    private val tabUrl = ObservableField("")
    private var tabSuggestionJob: Job? = null
    var visitedPagePositions = com.myAllVideoBrowser.util.VisitedPagePositions()
    var pageHistory = PageVisitHistory()
    val connectionRetry = com.myAllVideoBrowser.util.MainFrameRetry()
    private var requestedNativeHistory: PageVisitHistory.Target? = null
    var captureAddressBarExpanded: (() -> Boolean?)? = null
    var restoreAddressBarExpanded: ((Boolean) -> Boolean)? = null

    fun rememberPagePosition(webView: WebView, nativeIndex: Int? = null) {
        if (pageHistory.isMoving) return
        val index = nativeIndex ?: webView.copyBackForwardList().currentIndex
        val expanded = captureAddressBarExpanded?.invoke()
        visitedPagePositions.remember(index, webView.url, webView.scrollX, webView.scrollY, expanded)
        pageHistory.remember(index, webView.url, webView.scrollX, webView.scrollY, expanded)
    }

    internal fun navigateHistory(webView: WebView, offset: Int, source: String, fromHome: Boolean = false): Boolean {
        val history = webView.copyBackForwardList()
        val selected = history.currentIndex
        val wasMoving = pageHistory.isMoving
        rememberPagePosition(webView, selected)
        val adjacentIndex = selected + offset
        val hasAdjacent = adjacentIndex in 0 until history.size && webView.canGoBackOrForward(offset)
        val adjacentUrl = if (hasAdjacent) history.getItemAtIndex(adjacentIndex)?.url else null
        val nativeNeighbor = if (fromHome || adjacentUrl == null) null else
            pageHistory.requestNativeNeighbor(offset, selected, history.currentItem?.url, adjacentUrl)
        if (nativeNeighbor == null && offset < 0 && !pageHistory.canBack && !pageHistory.startsAtHome &&
            !wasMoving && hasAdjacent && pageHistory.recoverNativeBack(
                (0 until history.size).map { history.getItemAtIndex(it)?.url.orEmpty() },
                selected, visitedPagePositions::saved, history.currentItem?.originalUrl)) {
            AppLogger.browser("event=history_recovered native=$selected/${history.size} logical=${pageHistory.snapshotIndex()}/${pageHistory.size}")
        }
        val target = nativeNeighbor ?: pageHistory.request(offset, fromHome)
            ?: adjacentUrl?.takeIf { pageHistory.size == 0 }?.let {
                visitedPagePositions.request(adjacentIndex, it)
                PageVisitHistory.Target(it, adjacentIndex)
            } ?: return false
        val client = webView.webViewClient as? CustomWebViewClient
        client?.traceNavigationAction(if (offset < 0) "history_back" else "history_forward", source)
        changeTabFocus(false)
        requestedNativeHistory = null
        if (wasMoving) webView.stopLoading()
        val native = target.nativeIndex
        val delta = native - selected
        val nativeMatch = nativeNeighbor != null || native in 0 until history.size &&
            history.getItemAtIndex(native)?.url == target.url && (delta == 0 || webView.canGoBackOrForward(delta))
        AppLogger.browser("event=history_navigation logical=$offset native=$native nativeMatch=$nativeMatch target=${target.url}")
        when {
            nativeMatch && delta == 0 -> {
                pageHistory.observe(selected, target.url, webView.title, history.currentItem?.originalUrl)
                if (client != null) client.restoreReadingPosition(webView)
                else pageHistory.positionForRestore(target.url)?.let {
                    webView.scrollTo(it.x, it.y)
                    pageHistory.restored()
                }
                if (webView.progress == 100) finishLoading()
            }
            nativeMatch -> {
                requestedNativeHistory = target
                startLoading()
                webView.goBackOrForward(delta)
            }
            else -> {
                pageHistory.loadingSavedVisit()
                startLoading()
                webView.loadUrl(target.url)
            }
        }
        return true
    }

    override fun start() {
        tabPublishSubject = PublishSubject.create()
        currentTitle.addOnPropertyChangedCallback(titleCallback)
        updateAddressDisplay()
    }

    override fun stop() {
        currentTitle.removeOnPropertyChangedCallback(titleCallback)
    }

    fun finishPage(url: String) {
        requestedNativeHistory = null
        setTabTextInput(url, true)
        finishLoading()
    }

    fun onHistoryPageVisible(view: WebView, url: String) {
        val target = requestedNativeHistory ?: return
        if (target.url != url || view.url != url || view.progress != 100 ||
            view.copyBackForwardList().currentIndex != target.nativeIndex) return
        requestedNativeHistory = null
        progress.set(100)
        finishLoading()
    }

    fun onStartPage(url: String) {
        if (requestedNativeHistory?.url != url) requestedNativeHistory = null
        resetDownloadButtons()
        // WebView.title can still belong to the previous page at this point.
        currentTitle.set(null)
        setTabTextInput(url)
        startLoading()
        tabUrl.set(url)
        updateAddressDisplay()
    }

    fun onUpdateVisitedHistory(url: String) {
        if (url.startsWith("http")) {
            setTabTextInput(url)
            tabUrl.set(url)
            updateAddressDisplay()
        }
    }

    fun showTabSuggestions() {
        if (tabSuggestionJob != null && tabSuggestionJob?.isActive == true) {
            tabSuggestionJob?.cancel()
        }
        tabSuggestionJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                withContext(this.coroutineContext) {
                    val list = fetchListTabSuggestions().blockingFirst().reversed()
                    if (list.size > 50) {
                        listTabSuggestions.set(list.subList(0, 50).toMutableList())
                    } else {
                        listTabSuggestions.set(list.toMutableList())
                    }
                }
            } catch (e: Throwable) {
                com.myAllVideoBrowser.util.AppLogger.stackTrace(e)
            }
        }
    }

    private fun fetchListTabSuggestions(): Flowable<List<HistoryItem>> {
        return Flowable.combineLatest(
            tabPublishSubject.debounce(300, TimeUnit.MILLISECONDS)
                .toFlowable(BackpressureStrategy.LATEST), historyRepository.getAllHistory().take(1)
        ) { input, suggestions ->
            tabUrl.set(input)

            val listSuggestions = suggestions.filter { historyItem ->
                historyItem.url.contains(
                    input
                )
            }
            listSuggestions.toList()
        }.take(1).observeOn(baseSchedulers.single)
            .subscribeOn(baseSchedulers.computation) // MAIN_TH
    }

    fun changeTabFocus(isFocus: Boolean) {
        if (isFocus == isTabInputFocused.get()) return
        this.isTabInputFocused.set(isFocus)
        if (isFocus) addressDisplay.set(tabUrl.get().orEmpty()) else updateAddressDisplay()
        changeTabFocusEvent.value = isFocus
    }


    fun openPage(input: String) {
        if (input.isNotEmpty()) {
            changeTabFocus(false)
            openPageEvent.value = WebTabFactory.createWebTabFromInput(input)
        }
    }

    fun loadPage(input: String, fromHomeBookmark: Boolean = false) {
        if (input.isNotEmpty()) {
            changeTabFocus(false)
            val url = WebTabFactory.createWebTabFromInput(input).getUrl()
            setTabTextInput(url)

            loadPageEvent.value = PageLoad(url, fromHomeBookmark)
        }
    }

    fun setTabTextInput(input: String?, isForce: Boolean = false) {
        if (input.isNullOrEmpty()) {
            return
        }

        if (!isTabInputFocused.get() || isForce) {
            tabUrl.set(input)
            updateAddressDisplay()
        }
    }

    fun getTabTextInput(): ObservableField<String> {
        return tabUrl
    }

    fun closeTab(webTab: WebTab) {
        closePageEvent.value = webTab
    }

    fun onPageReload(urlLoader: WebView?) {
        requestedNativeHistory = null
        resetDownloadButtons()
        urlLoader?.let(::rememberPagePosition)
        pageHistory.reloadCurrentPosition()
        urlLoader?.let { view -> view.url?.let { url ->
            visitedPagePositions.request(view.copyBackForwardList().currentIndex, url)
        } }
        connectionRetry.reset()
        changeTabFocus(false)
        urlLoader?.let { view ->
            startLoading()
            view.reload()
        }
    }

    fun onPageStop(urlLoader: WebView?) {
        requestedNativeHistory = null
        pageHistory.cancelReload()
        changeTabFocus(false)
        finishLoading()
        urlLoader?.stopLoading()
    }

    internal fun startLoading() {
        progress.set(0)
        isShowProgress.set(true)
    }

    internal fun finishLoading() {
        isShowProgress.set(false)
    }

    internal fun updateWebProgress(newProgress: Int) {
        if (!isShowProgress.get()) return
        progress.set(newProgress)
        if (newProgress == 100) finishLoading()
    }
}
