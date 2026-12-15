package com.myAllVideoBrowser.ui.main.home.browser

import android.graphics.Bitmap
import android.os.Build
import android.webkit.HttpAuthHandler
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebResourceError
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.view.doOnPreDraw
import androidx.lifecycle.viewModelScope
import com.myAllVideoBrowser.data.local.room.entity.HistoryItem
import com.myAllVideoBrowser.ui.main.history.HistoryViewModel
import com.myAllVideoBrowser.ui.main.settings.SettingsViewModel
import com.myAllVideoBrowser.util.FaviconUtils
import com.myAllVideoBrowser.util.proxy_utils.CustomProxyController
import com.myAllVideoBrowser.util.proxy_utils.OkHttpProxyClient
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.myAllVideoBrowser.R
import com.myAllVideoBrowser.ui.main.home.browser.detectedVideos.IVideoDetector
import com.myAllVideoBrowser.ui.main.home.browser.webTab.WebTab
import com.myAllVideoBrowser.ui.main.home.browser.webTab.WebTabViewModel
import com.myAllVideoBrowser.util.CookieUtils
import com.myAllVideoBrowser.util.SingleLiveEvent
import com.myAllVideoBrowser.util.VideoUtils
import kotlinx.coroutines.launch

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import com.myAllVideoBrowser.util.ResourceProbePolicy
import com.myAllVideoBrowser.util.MediaLibrary
import com.myAllVideoBrowser.util.PageMediaCatalog
import com.myAllVideoBrowser.util.PageVisitHistory
import com.myAllVideoBrowser.util.PublicationDates
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import androidx.core.net.toUri
import com.myAllVideoBrowser.ui.main.home.browser.adblocker.AdBlockEngine
import com.myAllVideoBrowser.util.AppLogger

val disableWebRtcJs = """
    (function() {
        function blockWebRTC(win) {
            try {
                // Stub RTCPeerConnection as a constructor that throws NotSupportedError
                const DummyRTCPeerConnection = function() {
                    throw new win.DOMException("RTCPeerConnection not supported", "NotSupportedError");
                };
                DummyRTCPeerConnection.prototype = {};
                
                win.RTCPeerConnection = DummyRTCPeerConnection;
                win.webkitRTCPeerConnection = DummyRTCPeerConnection;
                win.mozRTCPeerConnection = DummyRTCPeerConnection;
                
                win.RTCSessionDescription = function() {};
                win.webkitRTCSessionDescription = function() {};
                win.mozRTCSessionDescription = function() {};
                
                win.RTCIceCandidate = function() {};
                win.webkitRTCIceCandidate = function() {};
                win.mozRTCIceCandidate = function() {};
            } catch (e) {}
        }

        // 1. Block on main window
        blockWebRTC(window);
    })();
""".trimIndent()

val injectJsInterceptor = """
        (function() {
            const oldSend = XMLHttpRequest.prototype.send;
            XMLHttpRequest.prototype.send = function(body) {
                if (window.AndroidBridge && window.AndroidBridge.shouldInterceptPost(this._url, body || "")) {
                    this.abort(); // Kill the XHR
                    return;
                }
                oldSend.apply(this, arguments);
            };

            const oldFetch = window.fetch;
            window.fetch = async function(input, init) {
                const url = typeof input === 'string' ? input : input.url;
                const method = init?.method?.toUpperCase() || 'GET';
                if (method === 'POST' && window.AndroidBridge) {
                    if (window.AndroidBridge.shouldInterceptPost(url, init.body || "")) {
                        return new Response('', { status: 200 }); // Return empty
                    }
                }
                return oldFetch.apply(this, arguments);
            };
        })();
    """.trimIndent()

enum class ContentType {
    M3U8,
    MPD,
    VIDEO,
    AUDIO,
    OTHER
}

class CustomWebViewClient(
    private val tabViewModel: WebTabViewModel,
    private val settingsModel: SettingsViewModel,
    private val videoDetectionModel: IVideoDetector,
    private val historyModel: HistoryViewModel,
    private val okHttpProxyClient: OkHttpProxyClient,
    private val updateTabEvent: SingleLiveEvent<WebTab>,
    private val pageTabProvider: PageTabProvider,
    private val proxyController: CustomProxyController,
    private val adBlockEngine: AdBlockEngine,
    private val onRendererGone: (WebView) -> Unit = {},
    initialPosition: Pair<String, com.myAllVideoBrowser.util.VisitedPagePositions.Position>? = null,
    private val backgroundRefresh: Boolean = false,
    private val onNavigationChanged: () -> Unit = {},
    diagnosticTabId: String = "",
    private val legacyPageScripts: String? = null,
    private val usesWebViewCookies: Boolean = false,
) : WebViewClient() {
    private val renderDiagnostics = com.myAllVideoBrowser.util.PageRenderDiagnostics(diagnosticTabId)
    fun traceNavigationAction(reason: String, source: String? = null) = renderDiagnostics.action(reason, source)
    suspend fun capturePageForExport(view: WebView) = renderDiagnostics.captureForExport(view)
    fun tracePage(view: WebView, event: String) {
        runCatching {
        val detail = if (com.myAllVideoBrowser.util.DiagnosticSettings.detailed) {
            val host = settingsModel.adBlockHost(view.url)
            "ads=${settingsModel.shouldBlockAds(host)} cleanup=${settingsModel.isPageAdCleanupEnabled.get()} preroll=${settingsModel.isPrerollSkipEnabled.get()}"
        } else ""
        renderDiagnostics.capture(view, event, dom = event !in setOf("pause", "detach"), visual = event == "resume",
            detail = detail)
        }.onFailure { AppLogger.browser("event=diagnostic_unavailable trigger=$event reason=${it.javaClass.simpleName}") }
    }
    fun traceHistory(view: WebView, expected: String) = renderDiagnostics.history(view, expected)
    fun traceBlockedRequest(url: String, source: String, type: String, main: Boolean = false) = renderDiagnostics.blocked(url, source, type, main)
    fun traceConsole(level: String, message: String, source: String, line: Int) = renderDiagnostics.console(level, message, source, line)
    private var lastVisitedUrl: String? = null
    @Volatile private var adSourceUrl = ""
    fun currentAdSourceUrl(): String = adSourceUrl
    private var historyVisit: HistoryItem? = null
    private var recordedTitle: String? = null
    private var historyTitleFallbackRequested = false
    private var approvedUrl: String? = null
    private val probeGeneration = java.util.concurrent.atomic.AtomicInteger()
    private val resourceProbes = com.myAllVideoBrowser.util.PageResourceProbes(tabViewModel.viewModelScope)
    private var legacyPageScriptsInstalled = false

    fun cancelResourceProbes() {
        resourceProbes.newPage()
    }

    fun dispose() {
        probeGeneration.incrementAndGet()
        resourceProbes.close()
        videoDetectionModel.cancelRegularChecks()
    }
    private var mainFrameFailed = false
    private var initialPosition = initialPosition
    private var restoringPosition = false
    private var positionRestoreToken = 0L
    private var lastPageDate = ""
    private var pageDateSave: Job? = null
    fun restoreReadingPosition(view: WebView) { restoreVisiblePosition(view) }

    fun cancelPositionRestore() {
        if (!restoringPosition) return
        positionRestoreToken++
        restoringPosition = false
        initialPosition = null
        tabViewModel.visitedPagePositions.cancel()
        tabViewModel.pageHistory.restored()
    }

    private fun restoreVisiblePosition(view: WebView) {
        if (restoringPosition) return
        val url = view.url ?: return
        val index = view.copyBackForwardList().currentIndex
        val position = tabViewModel.pageHistory.positionForRestore(url)
            ?: tabViewModel.visitedPagePositions.peek(index, url)
            ?: initialPosition?.takeIf { it.first == url }?.second ?: return
        val generation = probeGeneration.get()
        val token = ++positionRestoreToken
        restoringPosition = true
        val addressBarChanged = position.addressBarExpanded?.let { expanded ->
            tabViewModel.restoreAddressBarExpanded?.invoke(expanded)
        } == true
        fun restore(attempt: Int) {
            if (token != positionRestoreToken) return
            if (generation != probeGeneration.get() || view.url != url ||
                view.copyBackForwardList().currentIndex != index) {
                restoringPosition = false
                return
            }
            val maxY = (view.contentHeight * view.scale - view.height).coerceAtLeast(0f)
            if (maxY + 2 >= position.y || attempt >= 20) {
                if (view.scrollX != position.x || view.scrollY != position.y) {
                    view.scrollTo(position.x, position.y)
                }
                renderDiagnostics.capture(view, "position_restored", dom = false,
                    detail = "wanted=${position.x},${position.y} attempts=$attempt")
                tabViewModel.visitedPagePositions.completed(index, url)
                tabViewModel.pageHistory.restored()
                initialPosition = null
                restoringPosition = false
            } else view.postDelayed({ restore(attempt + 1) }, 250)
        }
        if (addressBarChanged && view.isAttachedToWindow) view.doOnPreDraw { restore(0) }
        else view.post { restore(0) }
    }
    private var lastCatalogResult: String? = null
    private var lastCatalogReadAt = 0L
    private var catalogInFlight = false
    private var catalogReadAfterFinish = false
    private var catalogRetryRequested = false
    private var catalogReady = false
    private var lastCatalogUrl = ""

    fun retryPageMedia(view: WebView): Boolean {
        val url = view.url?.takeIf(PageVisitHistory::valid) ?: return false
        if (mainFrameFailed) return false
        catalogRetryRequested = true
        if (!catalogInFlight || lastCatalogUrl != url) readPageMedia(view, finished = true)
        return true
    }

    // DOM readiness does not depend on slow advertisements or a never-ending subresource.
    private fun readPageMedia(view: WebView, finished: Boolean = false, onRead: (Boolean) -> Unit = {}) {
        val now = android.os.SystemClock.uptimeMillis()
        val url = view.url ?: return
        if (catalogInFlight && lastCatalogUrl == url) {
            if (finished) catalogReadAfterFinish = true
            onRead(false)
            return
        }
        if (!finished && lastCatalogUrl == url && now - lastCatalogReadAt < 500) {
            onRead(catalogReady)
            return
        }
        lastCatalogReadAt = now
        if (lastCatalogUrl != url) lastPageDate = ""
        lastCatalogUrl = url
        val generation = probeGeneration.get()
        val readDate = finished || lastPageDate.isEmpty()
        runCatching {
            catalogInFlight = true
            val script = """
                (function() {
                    if (location.href !== ${JSONObject.quote(url)}) return null;
                    const ready = document.readyState !== 'loading';
                    if (!ready && !$finished) return null;
                    let catalog = null, dates = null;
                    if (ready) try { catalog = ${PageMediaCatalog.JAVASCRIPT}; } catch (_) {}
                    if ($readDate) try { dates = ${PublicationDates.JAVASCRIPT}; } catch (_) {}
                    return [catalog, dates];
                })()
            """.trimIndent()
            view.evaluateJavascript(script) { result ->
                if (generation != probeGeneration.get()) return@evaluateJavascript
                if (lastCatalogUrl != url) { onRead(false); return@evaluateJavascript }
                catalogInFlight = false
                val readAfterFinish = catalogReadAfterFinish
                catalogReadAfterFinish = false
                val retry = catalogRetryRequested
                catalogRetryRequested = false
                if (view.url != url || mainFrameFailed) { onRead(false); return@evaluateJavascript }
                val snapshot = result?.takeIf { it != "null" }?.let {
                    runCatching { JSONArray(it) }.getOrNull()
                }
                val catalog = snapshot?.opt(0) as? String
                catalogReady = catalog != null
                if (retry || (catalog != null && catalog != lastCatalogResult)) {
                    if (catalog != null) lastCatalogResult = catalog
                    videoDetectionModel.onPageMediaCatalog(url, catalog ?: "{}", retry)
                }
                val dates = snapshot?.opt(1) as? String
                dates?.let { PublicationDates.updatedDate(lastPageDate, it) }?.let { date ->
                    lastPageDate = date
                    val previousSave = pageDateSave
                    pageDateSave = tabViewModel.viewModelScope.launch(Dispatchers.IO) {
                        previousSave?.join()
                        MediaLibrary.savePageDate(url, date)
                    }
                }
                onRead(catalogReady)
                if (readAfterFinish) readPageMedia(view, finished = true)
            }
        }.onFailure {
            if (generation == probeGeneration.get() && lastCatalogUrl == url) {
                catalogInFlight = false
                if (catalogRetryRequested) {
                    catalogRetryRequested = false
                    if (view.url == url && !mainFrameFailed) videoDetectionModel.onPageMediaCatalog(url, "{}", retry = true)
                }
            }
            AppLogger.w("Page media probe postponed: ${it.javaClass.simpleName}")
            onRead(false)
        }
    }

    private fun awaitPageMedia(view: WebView, generation: Int, attempts: Int = 0) {
        view.postDelayed({
            if (generation != probeGeneration.get() || mainFrameFailed || catalogReady) return@postDelayed
            readPageMedia(view) { ready ->
                if (!ready && attempts < 30) awaitPageMedia(view, generation, attempts + 1)
            }
        }, if (attempts == 0) 200 else 1000)
    }

    private fun installLegacyPageScripts(view: WebView, url: String) {
        val scripts = legacyPageScripts ?: return
        if (legacyPageScriptsInstalled || mainFrameFailed || view.url != url) return
        view.evaluateJavascript(scripts, null)
        legacyPageScriptsInstalled = true
    }

    override fun onPageCommitVisible(view: WebView, url: String) {
        super.onPageCommitVisible(view, url)
        installLegacyPageScripts(view, url)
        if (!backgroundRefresh && !mainFrameFailed) {
            if (tabViewModel.pageHistory.isMoving) recordCommittedVisit(view, url)
            tabViewModel.onHistoryPageVisible(view, url)
        }
        if (!backgroundRefresh) renderDiagnostics.capture(view, "page_commit", expected = url, visual = true)
        if (!mainFrameFailed && view.url == url) {
            restoreVisiblePosition(view)
            readPageMedia(view)
        }
    }

    companion object {
        fun emptyResponse(): WebResourceResponse {
            return WebResourceResponse(
                "text/plain",
                "utf-8",
                ByteArrayInputStream("".toByteArray())
            )
        }

        fun isBotChallengeOrCaptcha(url: String): Boolean {
            val lowerUrl = url.lowercase()
            return lowerUrl.contains(".within.website/x/cmd/anubis") ||
                    lowerUrl.contains("/challenges.cloudflare.com/") ||
                    lowerUrl.contains("/cdn-cgi/challenge-platform/") ||
                    // Google reCAPTCHA & Google bot challenges / CAPTCHAs
                    lowerUrl.contains("/recaptcha") ||
                    lowerUrl.contains("recaptcha.net") ||
                    lowerUrl.contains("gstatic.com/recaptcha") ||
                    lowerUrl.contains("google.com/recaptcha") ||
                    lowerUrl.contains("google.com/sorry") ||
                    lowerUrl.contains("google.com/captcha") ||
                    lowerUrl.contains("google.com/botguard") ||
                    lowerUrl.contains("accounts.google.com/signin/v2/challenge") ||
                    lowerUrl.contains("accounts.google.com/v3/signin/challenge") ||
                    // Other common CAPTCHAs and bot challenges
                    lowerUrl.contains("hcaptcha.com") ||
                    lowerUrl.contains("/hcaptcha") ||
                    lowerUrl.contains("arkoselabs.com") ||
                    lowerUrl.contains("funcaptcha.com") ||
                    // Facebook checkpoint & identity verification
                    lowerUrl.contains("facebook.com/checkpoint") ||
                    lowerUrl.contains("facebook.com/login/checkpoint") ||
                    lowerUrl.contains("facebook.com/identity") ||
                    lowerUrl.contains("facebook.com/confirm_code") ||
                    lowerUrl.contains("facebook.com/two_step_verification")
        }
    }

    private fun recordCommittedVisit(view: WebView, url: String, isReload: Boolean = false): String? {
        if (backgroundRefresh || view.url != url) return null
        val list = view.copyBackForwardList()
        val item = list.currentItem ?: return null
        if (list.currentIndex < 0 || item.url != url) return null
        tabViewModel.pageHistory.observe(list.currentIndex, url, view.title, item.originalUrl, isReload)
        return item.title
    }

    override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
        val userAgent = view?.settings?.userAgentString ?: tabViewModel.userAgent.get()
        if (url != null && lastVisitedUrl != url) {
            lastVisitedUrl = url
            adSourceUrl = url
            videoDetectionModel.onStartPage(url, userAgent ?: BrowserFragment.MOBILE_USER_AGENT)
            tabViewModel.onUpdateVisitedHistory(url)
            recordedTitle = null
            historyTitleFallbackRequested = false
            historyVisit = url.takeIf {
                !backgroundRefresh && (it.startsWith("https://") || it.startsWith("http://"))
            }?.let {
                HistoryItem(url = it, faviconUrl = FaviconUtils.getFaviconUrl(it)).also(historyModel::saveHistory)
            }
        }
        if (view != null && url != null) {
            readHistoryTitle(view, url, recordCommittedVisit(view, url, isReload))
            if (!backgroundRefresh) {
                tabViewModel.onHistoryPageVisible(view, url)
                renderDiagnostics.capture(view, "visited_history", expected = url)
            }
        }
        super.doUpdateVisitedHistory(view, url, isReload)
        if (!backgroundRefresh) onNavigationChanged()
    }

    override fun onReceivedHttpAuthRequest(
        view: WebView?, handler: HttpAuthHandler?, host: String?, realm: String?
    ) {
        if (backgroundRefresh) { handler?.cancel(); return }
        if (proxyController.getCurrentRunningProxy().host == host) {
            val creds = proxyController.getProxyCredentials()

            if (creds.first.isNotEmpty() || creds.second.isNotEmpty()) {
                handler?.proceed(creds.first, creds.second)
            }
        }
        super.onReceivedHttpAuthRequest(view, handler, host, realm)
    }

    override fun shouldInterceptRequest(
        view: WebView?, request: WebResourceRequest?
    ): WebResourceResponse? {
        if (request?.url == null) {
            return super.shouldInterceptRequest(view, request)
        }

        val url = request.url.toString()
        val generation = resourceProbes.generation

        if (isBotChallengeOrCaptcha(url)) {
            return super.shouldInterceptRequest(view, request)
        }

        val headers = request.requestHeaders ?: emptyMap()
        val acceptHeader = headers.entries.find { it.key.equals("Accept", ignoreCase = true) }?.value ?: ""
        val requestedWith = headers.entries.find { it.key.equals("X-Requested-With", ignoreCase = true) }?.value
        val lowerUrl = url.lowercase()

        val resourceType = when {
            request.isForMainFrame -> "main_frame"
            lowerUrl.contains(".js") || acceptHeader.contains("javascript") -> "script"
            lowerUrl.contains(".css") || acceptHeader.contains("css") -> "stylesheet"
            lowerUrl.contains(".png") || lowerUrl.contains(".jpg") || lowerUrl.contains(".jpeg") ||
                lowerUrl.contains(".gif") || lowerUrl.contains(".webp") || lowerUrl.contains(".svg") ||
                acceptHeader.contains("image") -> "image"
            lowerUrl.contains(".mp4") || lowerUrl.contains(".m3u8") || lowerUrl.contains(".mpd") ||
                lowerUrl.contains(".webm") || lowerUrl.contains(".mp3") || lowerUrl.contains(".m4a") -> "media"
            requestedWith != null -> "xmlhttprequest"
            acceptHeader.contains("html") -> "subdocument"
            else -> "other"
        }

        val sourceUrl = if (request.isForMainFrame || adSourceUrl.isEmpty()) url else adSourceUrl
        if (settingsModel.shouldBlockAds(settingsModel.adBlockHost(sourceUrl))) {
            val isAd = adBlockEngine.isAd(
                url,
                sourceUrl,
                resourceType
            )

            if (isAd) {
                renderDiagnostics.blocked(url, sourceUrl, resourceType, request.isForMainFrame)
                AppLogger.d("AdBlock (GET/Resource): Blocked $url")
                return emptyResponse()
            }
        }


        val isCheckM3u8 = settingsModel.isCheckIfEveryRequestOnM3u8.get()
        val isCheckOnMp4 = settingsModel.getIsCheckEveryRequestOnMp4Video().get()
        val isCheckOnAudio = settingsModel.isCheckOnAudio.get()

        if ((isCheckOnMp4 || isCheckM3u8 || isCheckOnAudio) &&
            ResourceProbePolicy.shouldProbe(url, request.method, request.isForMainFrame, acceptHeader)) {
            resourceProbes.submit(url, generation) {
                val requestWithCookies = runCatching {
                    CookieUtils.webResourceRequestToOkHttpRequest(request, usesWebViewCookies = usesWebViewCookies)
                }.getOrNull() ?: return@submit
                val contentType = VideoUtils.probeContentType(url, requestWithCookies.headers, okHttpProxyClient)
                withContext(Dispatchers.Main) {
                    if (generation != resourceProbes.generation) return@withContext
                    processDetectedResource(requestWithCookies, contentType, isCheckM3u8, isCheckOnMp4, isCheckOnAudio)
                }
            }
            if (settingsModel.isInterruptIntreceptedResources.get() &&
                ResourceProbePolicy.knownType(url) != ContentType.OTHER) return emptyResponse()
        }

        return super.shouldInterceptRequest(
            view, request
        )
    }

    private fun processDetectedResource(request: okhttp3.Request, type: ContentType,
        checkManifest: Boolean, checkVideo: Boolean, checkAudio: Boolean) {
        if (type == ContentType.M3U8 || type == ContentType.MPD) {
            if (checkManifest) videoDetectionModel.verifyLinkStatus(request, tabViewModel.currentTitle.get(),
                type == ContentType.M3U8, type == ContentType.MPD)
        } else if ((checkVideo || checkAudio) && type != ContentType.OTHER) {
            videoDetectionModel.checkRegularVideoOrAudio(request, checkAudio, checkVideo)
        }
    }

    override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
        super.onPageStarted(view, url, favicon)
        adSourceUrl = url
        probeGeneration.incrementAndGet()
        cancelResourceProbes()
        legacyPageScriptsInstalled = false
        lastCatalogResult = null
        lastCatalogReadAt = 0L
        positionRestoreToken++
        restoringPosition = false
        catalogInFlight = false
        catalogReadAfterFinish = false
        catalogRetryRequested = false
        catalogReady = false
        lastCatalogUrl = ""
        lastPageDate = ""
        mainFrameFailed = false
        if (!backgroundRefresh) renderDiagnostics.begin(view, url)
        tabViewModel.connectionRetry.start(url)
        videoDetectionModel.rememberCurrentPage()

        view.evaluateJavascript(injectJsInterceptor, null)

        val pageTab = pageTabProvider.getPageTab(tabViewModel.thisTabIndex.get())
        val headers = pageTab.getHeaders() ?: emptyMap()
        val favi = pageTab.getFavicon() ?: view.favicon ?: favicon

        updateTabEvent.value = WebTab(
            url,
            view.title,
            favi,
            headers,
            view,
            id = pageTab.id, refreshToken = pageTab.refreshToken, visitedPositions = pageTab.visitedPositions, pageHistory = pageTab.pageHistory
        )
        tabViewModel.onStartPage(url)
        videoDetectionModel.onStartPage(url, view.settings.userAgentString ?: BrowserFragment.MOBILE_USER_AGENT,
            newDocument = true)
        awaitPageMedia(view, probeGeneration.get())
    }

    override fun shouldOverrideUrlLoading(view: WebView, url: WebResourceRequest): Boolean {
        val destination = url.url
        if (!url.isForMainFrame) {
            val scheme = destination.scheme
            return !scheme.equals("http", ignoreCase = true) && !scheme.equals("https", ignoreCase = true)
        }
        val newUrl = destination.toString()
        if (newUrl.startsWith("http")) {
            if (approvedUrl == newUrl) {
                approvedUrl = null
                return false
            }

            val currentUrl = view.url
            tabViewModel.rememberPagePosition(view)
            val newVisit = url.hasGesture() && !url.isRedirect
            val currentHost = currentUrl?.toUri()?.host
            val newHost = destination.host

            if (!backgroundRefresh && settingsModel.isAskRedirection.get() && currentHost != null && newHost != null && currentHost != newHost) {
                showRedirectionDialog(view, newUrl, newHost, newVisit)
                return true
            }

            if (newVisit) {
                renderDiagnostics.action("link_navigation", view = view.takeUnless { backgroundRefresh }, targetHost = newHost)
                tabViewModel.pageHistory.newNavigation()
            }
            if (!tabViewModel.isTabInputFocused.get()) {
                tabViewModel.setTabTextInput(newUrl)
            }
            return false
        } else {
            return true
        }
    }

    private fun showRedirectionDialog(view: WebView, newUrl: String, newHost: String, newVisit: Boolean) {
        val context = view.context
        MaterialAlertDialogBuilder(context)
            .setTitle(context.getString(R.string.redirection_dialog_title))
            .setMessage("${context.getString(R.string.redirection_dialog_message)} $newHost")
            .setPositiveButton(context.getString(R.string.yes)) { _, _ ->
                if (newVisit) tabViewModel.pageHistory.newNavigation()
                approvedUrl = newUrl
                view.loadUrl(newUrl)
            }
            .setNegativeButton(context.getString(R.string.no), null)
            .setNeutralButton(context.getString(R.string.dontshow)) { _, _ ->
                settingsModel.setIsAskRedirection(false)
                if (newVisit) tabViewModel.pageHistory.newNavigation()
                approvedUrl = newUrl
                view.loadUrl(newUrl)
            }
            .show()
    }

    override fun onPageFinished(view: WebView, url: String) {
        super.onPageFinished(view, url)
        if (!backgroundRefresh) renderDiagnostics.capture(view, "page_finish", expected = url, visual = true)
        if (mainFrameFailed || view.url != url) return
        installLegacyPageScripts(view, url)
        recordCommittedVisit(view, url)
        if (!backgroundRefresh && tabViewModel.pageHistory.isMoving) return
        tabViewModel.connectionRetry.success(url)
        tabViewModel.currentTitle.set(view.title)
        tabViewModel.finishPage(url)
        readHistoryTitle(view, url, view.title, allowPageFallback = true)
        restoreVisiblePosition(view)
        readPageMedia(view, finished = true)
        if (!backgroundRefresh) onNavigationChanged()
    }

    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
        super.onReceivedError(view, request, error)
        renderDiagnostics.resourceError(request.url.toString(), request.isForMainFrame, "code=${error.errorCode} ${error.description}")
        if (!request.isForMainFrame) return
        val url = request.url.toString()
        mainFrameFailed = true
        tabViewModel.pageHistory.navigationFailed()
        tabViewModel.finishLoading()
        AppLogger.d("Main frame failed: ${error.errorCode} ${error.description} $url")
        if (tabViewModel.connectionRetry.allow(url, request.method, true, error.description.toString())) {
            val generation = probeGeneration.get()
            view.postDelayed({
                if (generation == probeGeneration.get() && view.url == url && view.isAttachedToWindow) {
                    AppLogger.d("Retrying reset main frame once: $url")
                    renderDiagnostics.action("connection_retry")
                    view.reload()
                }
            }, 450)
        } else if (!backgroundRefresh && tabViewModel.connectionRetry.didRetry(url)) {
            val generation = probeGeneration.get()
            com.myAllVideoBrowser.util.Http3DirectCompatibility.recover(
                view, url, request.method, error.description.toString(), tabViewModel.viewModelScope,
                appProxyConfigured = proxyController.getCurrentRunningProxy() != com.myAllVideoBrowser.data.local.model.Proxy.noProxy(),
                enabled = { settingsModel.isAutomaticDirectCompatibilityEnabled.get() },
                stillCurrent = { generation == probeGeneration.get() && view.url == url && view.isAttachedToWindow },
            )
        }
    }

    override fun onRenderProcessGone(
        view: WebView?, detail: RenderProcessGoneDetail?
    ): Boolean {
        dispose()
        renderDiagnostics.rendererGone(detail?.didCrash(), detail?.rendererPriorityAtExit())
        if (view != null) {
            (view.parent as? android.view.ViewGroup)?.removeView(view)
            view.destroy()
            onRendererGone(view)
        }
        // Both renderer crashes and system process reclamation must be handled for every affected view.
        return true
    }

    override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
        renderDiagnostics.resourceError(request.url.toString(), request.isForMainFrame, "http=${response.statusCode}")
        super.onReceivedHttpError(view, request, response)
    }

    override fun onReceivedSslError(view: WebView, handler: android.webkit.SslErrorHandler, error: android.net.http.SslError) {
        renderDiagnostics.resourceError(error.url.orEmpty(), null, "ssl=${error.primaryError} frameScope=unknown")
        super.onReceivedSslError(view, handler, error)
    }

    fun readHistoryTitle(view: WebView, url: String, nativeTitle: String?, allowPageFallback: Boolean = false) {
        val visit = historyVisit?.takeIf { it.url == url && view.url == url } ?: return
        if (mainFrameFailed) return
        fun save(title: String) {
            if (title == recordedTitle) return
            recordedTitle = title
            historyModel.updateVisitTitle(visit, title)
        }
        usableHistoryTitle(nativeTitle, url)?.let { save(it); return }
        if (!allowPageFallback || recordedTitle != null || historyTitleFallbackRequested) return
        historyTitleFallbackRequested = true
        val navigation = probeGeneration.get()
        view.evaluateJavascript("""
            (function () {
                var heading = document.querySelector('h1[itemprop~="headline"], article h1, h1.post-title');
                var type = document.querySelector('meta[property="og:type"][content="article"]');
                var headline = document.querySelector('meta[itemprop="headline"], meta[property="og:title"]');
                var title = (heading && heading.textContent.trim()) ||
                    (type && headline && headline.content.trim()) || document.title;
                return [location.href, title];
            })()
        """.trimIndent()) { result ->
            if (historyVisit !== visit || navigation != probeGeneration.get() ||
                recordedTitle != null || mainFrameFailed || view.url != url) return@evaluateJavascript
            val page = runCatching { org.json.JSONArray(result ?: "[]") }.getOrNull()
            if (page?.optString(0) != url) return@evaluateJavascript
            usableHistoryTitle(page.optString(1), url)?.let(::save)
        }
    }
}

internal fun usableHistoryTitle(value: String?, url: String): String? {
    val title = value?.trim()?.takeIf(String::isNotEmpty) ?: return null
    return title.takeUnless { it.trimEnd('/') == url.trimEnd('/') || it.trimEnd('/') == url.substringAfter("://").trimEnd('/') }
}
