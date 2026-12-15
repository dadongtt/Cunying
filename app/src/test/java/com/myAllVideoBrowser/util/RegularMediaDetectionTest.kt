package com.myAllVideoBrowser.util

import android.content.Context
import android.content.SharedPreferences
import androidx.databinding.ObservableBoolean
import androidx.databinding.ObservableInt
import androidx.lifecycle.ViewModelStore
import com.myAllVideoBrowser.data.local.room.entity.VideoInfo
import com.myAllVideoBrowser.data.local.room.entity.VideFormatEntityList
import com.myAllVideoBrowser.data.local.room.entity.VideoFormatEntity
import com.myAllVideoBrowser.data.repository.HistoryRepository
import com.myAllVideoBrowser.data.repository.VideoRepository
import com.myAllVideoBrowser.ui.main.home.browser.detectedVideos.VideoDetectionTabViewModel
import com.myAllVideoBrowser.ui.main.home.browser.webTab.WebTabViewModel
import com.myAllVideoBrowser.ui.main.settings.SettingsViewModel
import com.myAllVideoBrowser.util.proxy_utils.OkHttpProxyClient
import com.myAllVideoBrowser.util.scheduler.BaseSchedulers
import io.reactivex.rxjava3.disposables.Disposable
import kotlinx.coroutines.runBlocking
import io.reactivex.rxjava3.schedulers.TestScheduler
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class RegularMediaDetectionTest {
    private val store = ViewModelStore()
    private val scheduler = TestScheduler()
    private val schedulers = mock(BaseSchedulers::class.java)
    private val proxy = mock(OkHttpProxyClient::class.java)
    private val settings = mock(SettingsViewModel::class.java)
    private lateinit var model: VideoDetectionTabViewModel
    private lateinit var tab: WebTabViewModel
    private var requests = 0
    private var responseCode = 200
    private lateinit var diagnosticContext: Context
    private var previousMode = DiagnosticSettings.Mode.DETAILED

    @Before fun setup() {
        val context = mock(Context::class.java)
        diagnosticContext = context
        previousMode = DiagnosticSettings.mode
        val preferences = mock(SharedPreferences::class.java)
        `when`(context.getSharedPreferences("diagnostic_settings", 0)).thenReturn(preferences)
        `when`(preferences.edit()).thenReturn(mock(SharedPreferences.Editor::class.java))
        DiagnosticSettings.set(context, DiagnosticSettings.Mode.OFF)
        `when`(schedulers.io).thenReturn(scheduler)
        `when`(settings.videoDetectionTreshold).thenReturn(ObservableInt(0))
        `when`(settings.isForceStreamDetection).thenReturn(ObservableBoolean(false))
        `when`(proxy.getProxyOkHttpClient()).thenReturn(OkHttpClient.Builder().addInterceptor { chain ->
            requests++
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(responseCode)
                .message("test").body("media".toResponseBody("audio/mpeg".toMediaType())).build()
        }.build())
        tab = WebTabViewModel(mock(HistoryRepository::class.java), schedulers)
        model = VideoDetectionTabViewModel(mock(VideoRepository::class.java), schedulers, proxy)
        model.settingsModel = settings
        model.webTabModel = tab
        store.put("detector", model)
        store.put("tab", tab)
        page("https://site.test/article-a", "Article A")
    }

    @After fun cleanup() {
        store.clear()
        DiagnosticSettings.set(diagnosticContext, previousMode)
    }

    private fun page(url: String, title: String) {
        tab.setTabTextInput(url, true)
        tab.currentTitle.set(title)
        model.onStartPage(url, "test-agent")
    }

    private fun start() = model.checkRegularVideoOrAudio(Request.Builder()
        .url("https://cdn.test/media.mp3").header("Referer", "https://site.test/article-a").build(), true, false)!!

    private var reloadProbes = 0
    private val explicitRequests = mutableListOf<Request>()
    private val regularVideoRequests = mutableListOf<Request>()
    private fun reloadModel(): VideoDetectionTabViewModel {
        val detector = object : VideoDetectionTabViewModel(mock(VideoRepository::class.java), schedulers, proxy) {
            override fun verifyLinkStatus(resourceRequest: Request, hlsTitle: String?, isM3u8: Boolean, isMpd: Boolean) {
                reloadProbes++
            }

            override fun startVerifyProcess(resourceRequest: Request, isM3u8: Boolean, isMpd: Boolean, hlsTitle: String?) {
                explicitRequests += resourceRequest
            }

            override fun checkRegularVideoOrAudio(request: Request?, isCheckOnAudio: Boolean, isCheckOnVideo: Boolean): Disposable? {
                if (request != null && isCheckOnVideo) regularVideoRequests += request
                return null
            }
        }
        detector.settingsModel = settings
        detector.webTabModel = tab
        store.put("reload-detector", detector)
        return detector
    }

    @Test fun refreshingHtmlDoesNotLaunchPageUrlExtraction() {
        val detector = reloadModel()
        detector.onReloadPage("https://site.test/article-a", "test-agent")
        assertEquals(0, reloadProbes)
        assertTrue(detector.detectedVideosList.get().isNullOrEmpty())
    }

    @Test fun refreshingADirectMediaUrlStillRunsDetection() {
        reloadModel().onReloadPage("https://cdn.test/master.m3u8?token=test", "test-agent")
        assertEquals(1, reloadProbes)
    }

    @Test fun sameUrlRefreshCancelsOldQueuedRegularChecks() {
        val pending = start()
        model.onReloadPage("https://site.test/article-a", "test-agent")
        scheduler.triggerActions()
        drainResults()
        assertTrue(pending.isDisposed)
        assertEquals(0, requests)
        assertTrue(candidates().isEmpty())
    }

    @Test fun manualRescanChecksTheCurrentPageEvenWithAutomaticUrlDetectionOff() {
        val detector = reloadModel()
        val url = "https://site.test/article-a"
        `when`(settings.getIsFindVideoByUrl()).thenReturn(ObservableBoolean(false))
        detector.onStartPage(url, "test-agent")
        tab.setTabTextInput("https://site.test/typed-but-not-opened", true)
        detector.onPageMediaCatalog(url, "{}", retry = true)
        drainResults(detector)
        assertEquals(url, explicitRequests.single().url.toString())
        assertEquals(0, reloadProbes)

        detector.onStartPage("https://site.test/article-b", "test-agent")
        detector.onPageMediaCatalog(url, "{}", retry = true)
        drainResults(detector)
        assertEquals(1, explicitRequests.size)
    }

    @Test fun actualProbeStateClearsWhenNetworkCheckEndsOrViewStops() {
        model.start()
        responseCode = 404
        start()
        assertTrue(model.hasCheckLoadingsRegular().get())
        scheduler.triggerActions()
        drainResults()
        assertFalse(model.hasCheckLoadingsRegular().get())

        val pending = start()
        assertTrue(model.hasCheckLoadingsRegular().get())
        model.stop()
        assertTrue(pending.isDisposed)
        assertFalse(model.hasCheckLoadingsRegular().get())
    }

    @Test fun manualRescanChecksThePlayerMp4WithAutomaticMp4DetectionOff() {
        val detector = reloadModel()
        val pageUrl = "https://site.test/article-a"
        val videoUrl = "https://cdn.test/clip.mp4"
        `when`(settings.isCheckOnAudio).thenReturn(ObservableBoolean(false))
        `when`(settings.getIsCheckEveryRequestOnMp4Video()).thenReturn(ObservableBoolean(false))
        detector.onStartPage(pageUrl, "test-agent")
        detector.onPageMediaCatalog(pageUrl,
            """{"groups":[{"urls":["$videoUrl"],"preferredUrl":"$videoUrl"}]}""", retry = true)
        drainResults(detector)
        assertEquals(videoUrl, regularVideoRequests.single().url.toString())
        assertTrue(explicitRequests.isEmpty())
    }

    @Test fun mediaCatalogProvidesNamesBeforeTheWebViewTitleCallback() = runBlocking {
        val url = "https://site.test/article-a"
        tab.currentTitle.set(null)
        for (id in listOf("a", "b")) {
            val format = VideoFormatEntity(url = "https://cdn.test/$id.m3u8")
            model.pushNewVideoInfoToAll(VideoInfo(id = id, title = "HLS Stream",
                formats = VideFormatEntityList(listOf(format))))
        }
        assertTrue(model.quickDownloadVideosForPage(url).isEmpty())

        model.onPageMediaCatalog(url, """{"pageTitle":"真实文章标题"}""")
        drainResults()

        assertEquals(mapOf("a" to "1-真实文章标题", "b" to "2-真实文章标题"), model.formatsTitles.get())
        assertEquals(2, model.pageVideosForPage(url).size)
        assertNull(tab.currentTitle.get())
    }

    private fun drainResults(detector: VideoDetectionTabViewModel = model) {
        (detector.executorPusher.executor as ExecutorService).submit {}.get(3, TimeUnit.SECONDS)
    }

    @Test fun quickDownloadReadDoesNotWaitForTheDetectorLock() {
        val executor = model.executorPusher.executor as ExecutorService
        synchronized(model) {
            val result = executor.submit<List<VideoInfo>> {
                model.quickDownloadVideosForPage("https://site.test/article-a")
            }
            assertTrue(result.get(3, TimeUnit.SECONDS).isEmpty())
        }
    }

    private fun candidates(): List<VideoInfo> {
        val field = VideoDetectionTabViewModel::class.java.getDeclaredField("mediaSession").apply { isAccessible = true }
        val session = field.get(model) as PageMediaSession
        val candidates = PageMediaSession::class.java.getDeclaredField("candidates").apply { isAccessible = true }
        // Inspect pending candidates without pretending a DOM catalog has arrived.
        @Suppress("UNCHECKED_CAST")
        return synchronized(model) { (candidates.get(session) as Map<String, VideoInfo>).values.toList() }
    }

    @Test fun aQueuedCheckIsCancelledBeforeItCanStartAnyNetworkWork() {
        val pending = start()
        page("https://site.test/article-b", "Article B")
        scheduler.triggerActions()
        drainResults()
        assertTrue(pending.isDisposed)
        assertEquals(0, requests)
        assertTrue(candidates().isEmpty())
        assertTrue(model.regularLoadingList.get().isNullOrEmpty())
    }

    @Test fun completedNetworkResultCannotEnterTheNextPageEvenWhenPublicationWasQueued() {
        val release = CountDownLatch(1)
        val entered = CountDownLatch(1)
        (model.executorPusher.executor as ExecutorService).submit { entered.countDown(); release.await(5, TimeUnit.SECONDS) }
        assertTrue(entered.await(3, TimeUnit.SECONDS))
        try {
            val pending = start()
            scheduler.triggerActions()
            assertEquals(2, requests)
            page("https://site.test/article-b", "Article B")
            assertTrue(pending.isDisposed)
        } finally { release.countDown() }
        drainResults()
        assertTrue(candidates().isEmpty())
    }

    @Test fun ordinaryResultKeepsThePageUrlAndTitleCapturedBeforeTheRequest() {
        start()
        tab.setTabTextInput("https://site.test/changed-address", true)
        tab.currentTitle.set("Changed title")
        scheduler.triggerActions()
        drainResults()
        val info = candidates().single()
        assertEquals("https://site.test/article-a", info.originalUrl)
        assertEquals("Article A", info.title)
        assertEquals("https://cdn.test/media.mp3", info.downloadUrls.single().url.toString())
        assertEquals("https://site.test/article-a", info.downloadUrls.single().header("Referer"))
    }

    @Test fun stopInvalidatesChecksWithoutEndingTheModelAndTheSameUrlCanBeCheckedAgain() {
        val old = start()
        model.cancelRegularChecks()
        assertTrue(old.isDisposed)
        start()
        scheduler.triggerActions()
        drainResults()
        assertEquals(2, requests)
        assertEquals(1, candidates().size)
    }

    @Test fun sameUrlCancelsPendingMediaOnlyWhenANewDocumentStarts() {
        val url = "https://site.test/article-a"
        val pending = start()
        model.onStartPage(url, "test-agent")
        assertFalse(pending.isDisposed)

        model.onStartPage(url, "test-agent", newDocument = true)
        assertTrue(pending.isDisposed)
        start()
        scheduler.triggerActions()
        drainResults()
        assertEquals(2, requests)
        assertEquals(1, candidates().size)
    }

    @Test fun clearingTheModelCancelsPendingWorkAndRejectsLateChecks() {
        val pending = start()
        store.clear()
        scheduler.triggerActions()
        assertTrue(pending.isDisposed)
        assertNull(model.checkRegularVideoOrAudio(Request.Builder().url("https://cdn.test/late.mp3").build(), true, false))
        assertEquals(0, requests)
    }

    @Test fun cancellingThePageAlsoCancelsAnAlreadyRunningOkHttpCall() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val active = AtomicReference<Call>()
        val worker = Executors.newSingleThreadExecutor()
        `when`(proxy.getProxyOkHttpClient()).thenReturn(OkHttpClient.Builder().addInterceptor { chain ->
            active.set(chain.call())
            entered.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            if (chain.call().isCanceled()) throw java.io.IOException("cancelled")
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200)
                .message("test").body("media".toResponseBody("audio/mpeg".toMediaType())).build()
        }.build())
        try {
            val pending = start()
            val running = worker.submit { scheduler.triggerActions() }
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            model.cancelRegularChecks()
            assertTrue(pending.isDisposed)
            assertTrue(active.get().isCanceled())
            release.countDown()
            running.get(3, TimeUnit.SECONDS)
            drainResults()
            assertTrue(candidates().isEmpty())
        } finally { release.countDown(); worker.shutdownNow() }
    }

    @Test fun belowThresholdAudioIsRejectedButTheExistingUnauthorizedFallbackStillWorks() {
        `when`(settings.videoDetectionTreshold).thenReturn(ObservableInt(1000))
        start()
        scheduler.triggerActions()
        drainResults()
        assertTrue(candidates().isEmpty())
        model.cancelRegularChecks()
        responseCode = 403
        start()
        scheduler.triggerActions()
        drainResults()
        assertEquals(6, requests)
        assertEquals(1, candidates().size)
    }
}
