package com.myAllVideoBrowser.ui.main.home.browser.detectedVideos

import android.webkit.CookieManager
import androidx.databinding.Observable
import androidx.databinding.Observable.OnPropertyChangedCallback
import androidx.databinding.ObservableBoolean
import androidx.databinding.ObservableField
import androidx.lifecycle.viewModelScope
import com.myAllVideoBrowser.R
import com.myAllVideoBrowser.data.local.room.entity.VideFormatEntityList
import com.myAllVideoBrowser.data.local.room.entity.VideoFormatEntity
import com.myAllVideoBrowser.data.local.room.entity.VideoInfo
import com.myAllVideoBrowser.util.downloaders.DownloadKind
import com.myAllVideoBrowser.data.repository.VideoRepository
import com.myAllVideoBrowser.ui.main.base.BaseViewModel
import com.myAllVideoBrowser.ui.main.home.browser.BrowserFragment
import com.myAllVideoBrowser.ui.main.home.browser.ContentType
import com.myAllVideoBrowser.ui.main.home.browser.DownloadButtonState
import com.myAllVideoBrowser.ui.main.home.browser.DownloadButtonStateCanDownload
import com.myAllVideoBrowser.ui.main.home.browser.DownloadButtonStateCanNotDownload
import com.myAllVideoBrowser.ui.main.home.browser.DownloadButtonStateLoading
import com.myAllVideoBrowser.ui.main.home.browser.webTab.WebTabViewModel
import com.myAllVideoBrowser.ui.main.settings.SettingsViewModel
import com.myAllVideoBrowser.util.AppLogger
import com.myAllVideoBrowser.util.ContextUtils
import com.myAllVideoBrowser.util.DetectionLogger
import com.myAllVideoBrowser.util.DiagnosticSettings
import com.myAllVideoBrowser.util.PageVideoTitles
import com.myAllVideoBrowser.util.PageMediaCatalog
import com.myAllVideoBrowser.util.ResourceProbePolicy
import com.myAllVideoBrowser.util.SingleLiveEvent
import com.myAllVideoBrowser.util.proxy_utils.OkHttpProxyClient
import com.myAllVideoBrowser.util.scheduler.BaseSchedulers
import io.reactivex.rxjava3.disposables.Disposable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import okhttp3.Headers.Companion.toHeaders
import okhttp3.Request
import java.net.HttpCookie
import java.util.concurrent.Executors
import javax.inject.Inject
import java.util.concurrent.ConcurrentHashMap
import io.reactivex.rxjava3.disposables.SerialDisposable
import io.reactivex.rxjava3.schedulers.Schedulers
import com.myAllVideoBrowser.util.RegularMediaProbe

open class VideoDetectionTabViewModel @Inject constructor(
    private val videoRepository: VideoRepository,
    private val baseSchedulers: BaseSchedulers,
    private val okHttpProxyClient: OkHttpProxyClient,
) : BaseViewModel(), IVideoDetector {
    // key: videoInfo.id, value: format - string
    val selectedFormats = ObservableField<Map<String, String>>()

    // key: videoInfo.id, value: title - string
    val formatsTitles = ObservableField<Map<String, String>>()

    private val pageVideoTitles = PageVideoTitles()
    private val mediaSession = com.myAllVideoBrowser.util.PageMediaSession()
    private val mediaCatalog get() = mediaSession.catalog
    private var regularGeneration = 0L
    private var detectorCleared = false
    private val regularCheckJobs = mutableMapOf<SerialDisposable, String>()
    private data class RegularCheckContext(val generation: Long, val mediaGeneration: Long,
        val pageUrl: String, val pageTitle: String, val threshold: Int, val forceStream: Boolean)

    init {
        addCloseable(AutoCloseable {
            synchronized(this) {
                detectorCleared = true
                cancelAllCheckJobs()
            }
        })
    }

    protected open val tracksRegularLoading = true
    @Synchronized fun originOf(info: VideoInfo): com.myAllVideoBrowser.util.DownloadOrigin {
        val index = mediaCatalog.groupIndex(info)
        return com.myAllVideoBrowser.util.DownloadOrigin(
            webTabModel?.getTabTextInput()?.get().orEmpty(), index, mediaCatalog.groups.size,
            mediaCatalog.groups.getOrNull(index)?.urls.orEmpty())
    }
    private val catalogProbes = mutableSetOf<String>()
    private data class PageSnapshot(val videos: List<VideoInfo>, val titles: Map<String, String>,
        val selections: Map<String, String>, val pageTitle: String?, val catalog: PageMediaCatalog)
    private val visitedPages = LinkedHashMap<String, PageSnapshot>(3, .75f, true)

    private data class DetectedPageVideos(val url: String, val videos: List<VideoInfo>)

    @Volatile
    private var detectedPageVideos = DetectedPageVideos("", emptyList())

    @Synchronized
    override fun rememberCurrentPage() {
        val videos = detectedVideosList.get()?.toList().orEmpty()
        if (lastUrl.isBlank() || videos.isEmpty()) return
        visitedPages[lastUrl] = PageSnapshot(videos, formatsTitles.get().orEmpty().toMap(),
            selectedFormats.get().orEmpty().toMap(), webTabModel?.currentTitle?.get(), mediaCatalog)
        while (visitedPages.size > 3) visitedPages.remove(visitedPages.keys.first())
    }

    private val pageTitleCallback = object : OnPropertyChangedCallback() {
        override fun onPropertyChanged(sender: Observable?, propertyId: Int) {
            refreshDownloadTitles(detectedVideosList.get()?.toList() ?: emptyList())
            detectedVideosList.notifyChange()
        }
    }

    override fun onPageMediaCatalog(pageUrl: String, result: String, retry: Boolean) {
        val catalog = PageMediaCatalog.fromJavascript(result)
        val generation = mediaSession.generation
        viewModelScope.launch(executorPusher) {
            val mediaUrls = mutableListOf<String>()
            var needsFallback = false
            synchronized(this@VideoDetectionTabViewModel) {
            if (retry) {
                if (lastUrl != pageUrl) return@launch
            } else if (webTabModel?.getTabTextInput()?.get()?.substringBefore('#') != pageUrl.substringBefore('#')) {
                return@launch
            }
            val old = detectedVideosList.get()?.toList().orEmpty()
            val selected = mediaSession.update(catalog, generation) ?: return@launch
            refreshDownloadTitles(selected)
            publishDetectedVideos(LinkedHashSet(selected))
            val ids = selected.map { it.id }.toSet()
            selectedFormats.set(selectedFormats.get().orEmpty().filterKeys { it in ids })
            if (DiagnosticSettings.detailed &&
                (old.size != selected.size || old.indices.any { index ->
                    old[index].downloadUrls.map { it.url } != selected[index].downloadUrls.map { it.url }
                })) {
                AppLogger.d("Page media: ${catalog.groups.size} player groups, ${old.size} resources -> ${selected.size} videos")
            }
            if (selected.isNotEmpty()) setButtonState(DownloadButtonStateCanDownload(selected.first()))
            if (retry) catalogProbes.clear()
            mediaUrls.addAll(catalog.groups.map { it.preferredUrl }.distinct().filter { catalogProbes.add(it) })
            needsFallback = if (retry) {
                mediaUrls.none {
                    val type = ResourceProbePolicy.knownType(it)
                    type == ContentType.VIDEO || type == ContentType.M3U8 || type == ContentType.MPD
                }
            } else catalog.groups.isEmpty() && selected.isEmpty() && catalogProbes.add(pageUrl)
            }
            // CookieManager and probe setup may block: never hold the monitor also used by UI callbacks.
            mediaUrls.forEach { mediaUrl ->
                if (generation != mediaSession.generation) return@launch
                val type = ResourceProbePolicy.knownType(mediaUrl)
                val request = getRequestWithHeadersForUrl(mediaUrl, pageUrl,
                    webTabModel?.userAgent?.get().orEmpty())?.build() ?: return@forEach
                if ((type == ContentType.M3U8 || type == ContentType.MPD) &&
                    (retry || settingsModel.isCheckIfEveryRequestOnM3u8.get())) {
                    verifyLinkStatus(request, webTabModel?.currentTitle?.get(),
                        type == ContentType.M3U8, type == ContentType.MPD)
                } else if (type == ContentType.VIDEO || type == ContentType.AUDIO) {
                    checkRegularVideoOrAudio(request, settingsModel.isCheckOnAudio.get(),
                        retry || settingsModel.getIsCheckEveryRequestOnMp4Video().get())
                }
            }
            // Sites that expose their player URLs need no second extraction of the article HTML.
            if (needsFallback && generation == mediaSession.generation) {
                getRequestWithHeadersForUrl(pageUrl, pageUrl, webTabModel?.userAgent?.get().orEmpty())
                    ?.build()?.let { request ->
                        if (retry) {
                            val type = ResourceProbePolicy.knownType(pageUrl)
                            startVerifyProcess(request, type == ContentType.M3U8, type == ContentType.MPD)
                        } else verifyLinkStatus(request)
                    }
            }
        }
    }

    @Synchronized
    private fun refreshDownloadTitles(videos: List<VideoInfo>) {
        formatsTitles.set(
            pageVideoTitles.update(
                mediaCatalog.pageTitle?.takeIf(String::isNotBlank) ?: webTabModel?.currentTitle?.get(),
                videos.map { it.id to it.title },
                formatsTitles.get() ?: emptyMap(),
            )
        )
    }

    @Synchronized
    private fun clearDownloadTitles() {
        pageVideoTitles.clear()
        formatsTitles.set(emptyMap())
    }

    val selectedFormatUrl = ObservableField<String>()

    var initialUrl: String = ""

    @Volatile
    var m3u8LoadingList = ObservableField<MutableSet<String>>(ConcurrentHashMap.newKeySet())

    @Volatile
    var regularLoadingList = ObservableField<MutableSet<String>>(ConcurrentHashMap.newKeySet())


    val videoPushedEvent = SingleLiveEvent<Void?>()

    @Volatile
    var downloadButtonState =
        ObservableField<DownloadButtonState>(DownloadButtonStateCanNotDownload())

    val executorPusher = Executors.newSingleThreadExecutor().asCoroutineDispatcher().also { addCloseable(it) }
    private val regularResultScheduler = Schedulers.from(executorPusher.executor)

    var webTabModel: WebTabViewModel? = null
    lateinit var settingsModel: SettingsViewModel
    val detectedVideosList = ObservableField<MutableSet<VideoInfo>>(ConcurrentHashMap.newKeySet())

    val filterRegex =
        Regex("^(.*\\.(apk|html|xml|ico|css|js|png|gif|json|jpg|jpeg|svg|woff|woff2|m3u8|mpd|ts|php|ttf|otf|eot|cur|webp|bmp|tif|tiff|psd|ai|eps|pdf|doc|docx|xls|xlsx|ppt|pptx|csv|md|rtf|vtt|srt|swf|jar|log|txt|m4s))?$")

    @Volatile
    var verifyVideoLinkJobStorage = ConcurrentHashMap<String, Disposable>()

    private val hasCheckLoadingsM3u8 = ObservableBoolean(false)
    private val hasCheckLoadingsRegular = ObservableBoolean(false)

    @Volatile
    private var lastUrl = ""

    private val regularLoadingListCallback = object : OnPropertyChangedCallback() {
        override fun onPropertyChanged(sender: Observable?, propertyId: Int) {
            val notEmpty = regularLoadingList.get()?.isNotEmpty() == true
            hasCheckLoadingsRegular.set(notEmpty)
            if (notEmpty) {
                setButtonState(DownloadButtonStateCanNotDownload())
            }
        }
    }

    private val m3u8LoadingListCallback = object : OnPropertyChangedCallback() {
        override fun onPropertyChanged(sender: Observable?, propertyId: Int) {
            val notEmpty = m3u8LoadingList.get()?.isNotEmpty() == true
            hasCheckLoadingsM3u8.set(notEmpty)
            if (notEmpty) {
                setButtonState(DownloadButtonStateCanNotDownload())
            }
        }
    }

    override fun start() {
        AppLogger.d("START")
        regularLoadingList.addOnPropertyChangedCallback(regularLoadingListCallback)
        m3u8LoadingList.addOnPropertyChangedCallback(m3u8LoadingListCallback)
        webTabModel?.currentTitle?.addOnPropertyChangedCallback(pageTitleCallback)
        refreshDownloadTitles(detectedVideosList.get()?.toList() ?: emptyList())

    }

    override fun stop() {
        AppLogger.d("STOP")
        cancelAllCheckJobs()
        regularLoadingList.removeOnPropertyChangedCallback(regularLoadingListCallback)
        m3u8LoadingList.removeOnPropertyChangedCallback(m3u8LoadingListCallback)
        webTabModel?.currentTitle?.removeOnPropertyChangedCallback(pageTitleCallback)
    }

    @Synchronized
    override fun onStartPage(url: String, userAgentString: String, newDocument: Boolean) {
        if (url == lastUrl) {
            if (newDocument) cancelRegularChecks()
            AppLogger.d("onStartPage: URL is the same. Not clearing list.")
            return
        }
        lastUrl = url
        val knownMedia = com.myAllVideoBrowser.util.ResourceProbePolicy.knownType(url) !=
            com.myAllVideoBrowser.ui.main.home.browser.ContentType.OTHER
        mediaSession.start(waitForCatalog = !knownMedia)
        catalogProbes.clear()
        downloadButtonState.set(DownloadButtonStateCanNotDownload())

        cancelAllCheckJobs()
        publishDetectedVideos(ConcurrentHashMap.newKeySet())
        clearDownloadTitles()
        selectedFormats.set(emptyMap())
        visitedPages[url]?.let { cached ->
            mediaSession.start(false, cached.catalog, cached.videos)
            val restored = ConcurrentHashMap.newKeySet<VideoInfo>().apply { addAll(cached.videos) }
            pageVideoTitles.update(cached.pageTitle, cached.videos.map { it.id to it.title }, emptyMap())
            formatsTitles.set(cached.titles)
            selectedFormats.set(cached.selections)
            publishDetectedVideos(restored)
            setButtonState(DownloadButtonStateCanDownload(cached.videos.first()))
            return
        }

        if (knownMedia) {
            getRequestWithHeadersForUrl(url, url, userAgentString)?.build()?.let { verifyLinkStatus(it) }
        }
    }

    @Synchronized
    fun onReloadPage(url: String, userAgentString: String) {
        visitedPages.remove(url)
        lastUrl = url
        val knownMedia = com.myAllVideoBrowser.util.ResourceProbePolicy.knownType(url) !=
            com.myAllVideoBrowser.ui.main.home.browser.ContentType.OTHER
        // HTML refresh follows normal navigation: wait for the new document's catalog.
        mediaSession.start(waitForCatalog = !knownMedia)
        catalogProbes.clear()
        downloadButtonState.set(DownloadButtonStateCanNotDownload())

        publishDetectedVideos(ConcurrentHashMap.newKeySet())
        clearDownloadTitles()
        cancelAllCheckJobs()

        if (knownMedia) {
            getRequestWithHeadersForUrl(url, url, userAgentString)?.build()?.let { verifyLinkStatus(it) }
        }
    }

    override fun hasCheckLoadingsRegular(): ObservableBoolean {
        return hasCheckLoadingsRegular
    }

    override fun hasCheckLoadingsM3u8(): ObservableBoolean {
        return hasCheckLoadingsM3u8
    }

    private fun publishDetectedVideos(videos: MutableSet<VideoInfo>) {
        // Publish the URL and results together before notifying observers that may run on the UI thread.
        detectedPageVideos = DetectedPageVideos(lastUrl, videos.toList())
        detectedVideosList.set(videos)
    }

    fun pageVideosForPage(url: String): List<VideoInfo> =
        detectedPageVideos.let { page -> if (page.url == url) page.videos else emptyList() }

    fun quickDownloadVideosForPage(url: String): List<VideoInfo> =
        pageVideosForPage(url).filter(::isQuickDownloadVideo)

    internal fun isQuickDownloadVideo(video: VideoInfo): Boolean {
        val formats = video.formats.allFormats()
        return DownloadKind.of(video) == DownloadKind.VIDEO &&
            (formats.isEmpty() || formats.any { it.vcodec != "none" || it.acodec == "none" })
    }

    override fun verifyLinkStatus(
        resourceRequest: Request, hlsTitle: String?, isM3u8: Boolean, isMpd: Boolean
    ) {
        val urlToVerify = resourceRequest.url.toString()
        if (isM3u8 || isMpd) {
            startVerifyProcess(resourceRequest, isM3u8, isMpd, hlsTitle)
        } else {
            if (urlToVerify.contains(
                    ".txt"
                )
            ) {
                return
            }
            if (settingsModel.getIsFindVideoByUrl().get()) {
                startVerifyProcess(resourceRequest, isM3u8 = false, isMpd = false)
            }
        }
    }

    open fun startVerifyProcess(
        resourceRequest: Request, isM3u8: Boolean, isMpd: Boolean, hlsTitle: String? = null
    ) {
        val taskUrl = resourceRequest.url.toString().trim()
        val generation = mediaSession.generation

        val job = verifyVideoLinkJobStorage[taskUrl]
        if (job != null && !job.isDisposed || taskUrl.isEmpty()) {
            return
        }

        m3u8LoadingList.get()?.add(resourceRequest.url.toString())
        m3u8LoadingList.notifyChange()

        if (detectedVideosList.get()?.isEmpty() == true) {
            setButtonState(DownloadButtonStateLoading())
        }

        verifyVideoLinkJobStorage[taskUrl] =
            io.reactivex.rxjava3.core.Observable.create { emitter ->
                val info = try {
                    val isUseLegacyDetection = settingsModel.isUseLegacyM3u8Detection.get()
                    if (isM3u8 || isMpd) {
                        val nativeProbe = { videoRepository.getVideoInfoBySuperXDetector(
                            resourceRequest, isM3u8, isMpd, settingsModel.isCheckOnAudio.get()) }
                        val legacyProbe = { videoRepository.getVideoInfo(
                            resourceRequest, true, settingsModel.isCheckOnAudio.get()) }
                        com.myAllVideoBrowser.util.VideoProbeFallback.resolve(
                            if (isUseLegacyDetection) legacyProbe else nativeProbe,
                            if (isUseLegacyDetection) nativeProbe else legacyProbe,
                            isCancelled = { emitter.isDisposed })
                    } else {
                        videoRepository.getVideoInfo(
                            resourceRequest, false, settingsModel.isCheckOnAudio.get())
                    }
                } catch (e: Throwable) {
                    com.myAllVideoBrowser.util.AppLogger.stackTrace(e)
                    null
                }
                if (info != null) {
                    emitter.onNext(info)
                } else {
                    emitter.onNext(VideoInfo(id = ""))
                }
                emitter.onComplete()
            }.doOnTerminate {
                if (generation == mediaSession.generation) {
                    m3u8LoadingList.get()?.remove(resourceRequest.url.toString())
                    m3u8LoadingList.notifyChange()
                    verifyVideoLinkJobStorage.remove(taskUrl)
                }
            }.observeOn(baseSchedulers.computation).subscribeOn(baseSchedulers.videoService)
                .subscribe { info ->
                    if (info.id.isNotEmpty()) {
                        if (info.isM3u8 && !hlsTitle.isNullOrEmpty()) {
                            info.title = hlsTitle
                        }
                        viewModelScope.launch(executorPusher) {
                            synchronized(this@VideoDetectionTabViewModel) {
                                if (generation == mediaSession.generation) mergeDetectedVideo(info)
                            }
                        }
                    } else if (generation == mediaSession.generation) {
                        setButtonState(DownloadButtonStateCanNotDownload())
                    }
                }
    }

    open suspend fun pushNewVideoInfoToAll(newInfo: VideoInfo) {
        mergeDetectedVideo(newInfo)
    }

    @Synchronized
    private fun mergeDetectedVideo(newInfo: VideoInfo) {
        if (newInfo.formats.allFormats().isEmpty() || newInfo.id.isEmpty()) {
            return
        }

        val detectedVideos = detectedVideosList.get() ?: ConcurrentHashMap.newKeySet()

        val selected = mediaSession.offer(newInfo) ?: return
        if (selected.none { it === newInfo } || detectedVideos.any { it === newInfo }) {
            val type = if (newInfo.isDetectedBySuperX) "内置检测" else if (newInfo.isRegularDownload) "REGULAR" else "yt-dlp"
            DetectionLogger.log(type, "SKIP", newInfo.firstUrlToString.ifBlank {
                newInfo.formats.allFormats().firstOrNull()?.url ?: newInfo.originalUrl
            }, if (mediaCatalog.isAdvertisement(newInfo)) "Player-declared advertisement" else "Duplicate media/alternative encoding")
            return
        }

        AppLogger.d("PUSHING $newInfo to list")
        val nextSet = LinkedHashSet(selected)
        refreshDownloadTitles(nextSet.toList())
        publishDetectedVideos(nextSet)
        setButtonState(DownloadButtonStateCanDownload(newInfo))

        viewModelScope.launch(Dispatchers.Main) {
            videoPushedEvent.call()
        }
    }

    @Synchronized
    override fun checkRegularVideoOrAudio(
        request: Request?, isCheckOnAudio: Boolean, isCheckOnVideo: Boolean
    ): Disposable? {
        if (request == null || detectorCleared) {
            return null
        }

        val uriString = request.url.toString()

        if (!uriString.startsWith("http")) {
            return null
        }

        val clearedUrl = uriString.split("?").first().trim()

        if (clearedUrl.contains(filterRegex)) {
            return null
        }

        val page = RegularCheckContext(regularGeneration, mediaSession.generation,
            webTabModel?.getTabTextInput()?.get() ?: request.header("Referer") ?: uriString,
            webTabModel?.currentTitle?.get() ?: "no_title",
            settingsModel.videoDetectionTreshold.get(), settingsModel.isForceStreamDetection.get())
        val pending = SerialDisposable()
        regularCheckJobs[pending] = uriString
        if (tracksRegularLoading) {
            if (uriString.contains(".mp4")) setButtonState(DownloadButtonStateLoading())
            regularLoadingList.get()?.add(uriString)
            regularLoadingList.notifyChange()
        }
        pending.set(io.reactivex.rxjava3.core.Observable.create<VideoInfo> { emitter ->
            try {
                val probe = RegularMediaProbe(okHttpProxyClient.getProxyOkHttpClient()) { target ->
                    runCatching { CookieManager.getInstance().getCookie(target) }.getOrNull()
                }
                emitter.setDisposable(probe)
                if (!emitter.isDisposed) {
                    val info = probeRegularMedia(request, page, probe, isCheckOnAudio, isCheckOnVideo)
                    if (info != null && !emitter.isDisposed) emitter.onNext(info)
                    emitter.onComplete()
                }
            } catch (failure: Exception) {
                if (!emitter.isDisposed) emitter.onError(failure)
            }
        }.subscribeOn(baseSchedulers.io).observeOn(regularResultScheduler).doFinally {
            synchronized(this) {
                regularCheckJobs.remove(pending)
                if (isCurrentRegularCheck(page) && tracksRegularLoading && uriString !in regularCheckJobs.values) {
                    regularLoadingList.get()?.remove(uriString)
                    regularLoadingList.notifyChange()
                }
            }
        }.subscribe({ info ->
            synchronized(this) {
                if (isCurrentRegularCheck(page)) mergeDetectedVideo(info)
            }
        }, { failure ->
            synchronized(this) {
                if (isCurrentRegularCheck(page)) DetectionLogger.log("REGULAR", "ERROR", uriString, failure.message ?: "unknown")
            }
        }))
        return pending
    }

    @Synchronized
    override fun cancelRegularChecks() {
        regularGeneration++
        val regularJobs = regularCheckJobs.keys.toList()
        regularCheckJobs.clear()
        regularJobs.forEach { it.dispose() }
        regularLoadingList.get()?.clear()
        regularLoadingList.notifyChange()
    }

    @Synchronized
    override fun cancelAllCheckJobs() {
        cancelRegularChecks()
        try {
            m3u8LoadingList.get()?.clear()
            m3u8LoadingList.notifyChange()

            // Iterate over a snapshot of values to safely dispose
            val jobs = verifyVideoLinkJobStorage.values.toMutableList()
            verifyVideoLinkJobStorage.clear()
            jobs.forEach { it.dispose() }
        } catch (e: Throwable) {
            com.myAllVideoBrowser.util.AppLogger.stackTrace(e)
        }
    }


    @Synchronized
    fun setButtonState(state: DownloadButtonState) {
        when (state) {
            is DownloadButtonStateCanDownload -> {
                downloadButtonState.set(state)
            }

            is DownloadButtonStateCanNotDownload -> {
                val list = detectedVideosList.get()
                if (list.isNullOrEmpty()) {
                    downloadButtonState.set(DownloadButtonStateCanNotDownload())
                } else {
                    downloadButtonState.set(
                        DownloadButtonStateCanDownload(
                            list.firstOrNull()
                        )
                    )
                }
            }

            is DownloadButtonStateLoading -> {
                val list = detectedVideosList.get() ?: emptySet()
                if (list.isEmpty()) {
                    downloadButtonState.set(DownloadButtonStateLoading())
                } else {
                    downloadButtonState.set(DownloadButtonStateCanDownload(list.firstOrNull()))
                }
            }
        }
    }

    private fun getRequestWithHeadersForUrl(
        url: String,
        originalUrl: String,
        userAgent: String,
        alternativeHeaders: Map<String, String> = emptyMap()
    ): Request.Builder? {
        try {
            val cookies = try {
                CookieManager.getInstance().getCookie(url) ?: CookieManager.getInstance()
                    .getCookie(originalUrl) ?: ""
            } catch (_: Throwable) {
                ""
            }
            val stringBuilder = StringBuilder()
            if (cookies.isNotEmpty()) {
                for (cookie in cookies.split(";")) {
                    val parsedCookies = HttpCookie.parse(cookie)

                    for (httpCookie in parsedCookies) {
                        stringBuilder.append("${httpCookie.name}=${httpCookie.value};")
                    }
                }
            }

            if (alternativeHeaders.isEmpty()) {
                val builder = try {
                    Request.Builder().url(url.trim())
                } catch (_: Throwable) {
                    null
                }
                if (originalUrl.startsWith("http")) builder?.addHeader("Referer", originalUrl)

                builder?.addHeader("User-Agent", userAgent)

                try {
                    if (cookies.isNotEmpty()) {
                        builder?.addHeader("Cookie", stringBuilder.toString())
                    }
                } catch (e: Throwable) {
                    AppLogger.d("Url parse error ${e.message}")
                }
                return builder

            } else {
                val builder = try {
                    Request.Builder().url(url.trim())
                } catch (_: Throwable) {
                    null
                }
                builder?.headers(alternativeHeaders.toHeaders())
                if (cookies.isNotEmpty() && alternativeHeaders["Cookie"] == null) {
                    builder?.addHeader("Cookie", stringBuilder.toString())
                }

                return builder
            }
        } catch (e: Throwable) {
            com.myAllVideoBrowser.util.AppLogger.stackTrace(e)
        }

        return null
    }

    private fun isCurrentRegularCheck(page: RegularCheckContext) = !detectorCleared &&
        page.generation == regularGeneration && page.mediaGeneration == mediaSession.generation

    private fun probeRegularMedia(request: Request, page: RegularCheckContext, probe: RegularMediaProbe,
        checkAudio: Boolean, checkVideo: Boolean): VideoInfo? {
        val url = request.url.toString()
        DetectionLogger.log("REGULAR", "START", url)
        var result = probe.inspect(url, request.headers)
        val unauthorized = result.code == 401 || result.code == 403
        if (unauthorized && !probe.isDisposed) {
            DetectionLogger.log("REGULAR", "ERROR", url, "HTTP ${result.code}")
            result = probe.inspect(url, okhttp3.Headers.headersOf(), includeCookies = false)
        }
        if (probe.isDisposed) return null
        val video = result.contentType.contains("video", true) && checkVideo
        val audio = result.contentType.contains("audio", true) && checkAudio
        val largeEnough = result.contentLength > page.threshold
        val accepted = if (unauthorized) (video && largeEnough) || audio else {
            val tikTok = url.contains(".tiktok.com/") && result.contentLength > 1024 * 1024 / 3
            (video || audio) && (largeEnough || tikTok || page.forceStream)
        }
        if (!accepted) {
            if (video || audio) DetectionLogger.log("REGULAR", "FAILED", url, "Below User's Threshold")
            return null
        }
        DetectionLogger.log(if (audio) "REGULAR AUDIO" else "REGULAR", "SUCCESS", url)
        val ext = if (audio) "mp3" else "mp4"
        return VideoInfo(
            downloadUrls = listOf(result.request), title = page.pageTitle, ext = ext,
            originalUrl = page.pageUrl, isRegularDownload = true,
            formats = VideFormatEntityList(listOf(VideoFormatEntity(
                formatId = "0", format = if (audio) "audio" else ContextUtils.getApplicationContext()
                    .getString(R.string.player_resolution), ext = ext,
                url = result.request.url.toString(), httpHeaders = result.request.headers.toMap(),
                fileSize = result.contentLength
            )))
        )
    }
}
