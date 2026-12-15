package com.myAllVideoBrowser.ui.main.home.browser

import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.os.Message
import android.view.View
import android.view.WindowManager
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.Toast
import com.myAllVideoBrowser.databinding.FragmentWebTabBinding
import com.myAllVideoBrowser.ui.component.widget.NestedWebView
import com.myAllVideoBrowser.ui.main.home.MainActivity
import com.myAllVideoBrowser.ui.main.home.browser.webTab.WebTab
import com.myAllVideoBrowser.ui.main.home.browser.webTab.WebTabViewModel
import com.myAllVideoBrowser.ui.main.settings.SettingsViewModel
import com.myAllVideoBrowser.util.AppLogger
import com.myAllVideoBrowser.util.AppUtil
import com.myAllVideoBrowser.util.SingleLiveEvent
import com.myAllVideoBrowser.util.WebViewAudio

class CustomWebChromeClient(
    private val tabViewModel: WebTabViewModel,
    private val settingsViewModel: SettingsViewModel,
    private val updateTabEvent: SingleLiveEvent<WebTab>,
    private val pageTabProvider: PageTabProvider,
    private val dataBinding: FragmentWebTabBinding,
    private val appUtil: AppUtil,
    private val mainActivity: MainActivity,
    private val onPageProgress: (WebView) -> Unit = {},
    private val onPageTitle: (WebView, String, String?) -> Unit = { _, _, _ -> },
    private val onConsole: (String, String, String, Int) -> Unit = { _, _, _, _ -> }
) : WebChromeClient() {
    private var fullScreenCallback: CustomViewCallback? = null
    val isVideoFullScreen get() = fullScreenCallback != null

    override fun onConsoleMessage(message: android.webkit.ConsoleMessage): Boolean {
        if (message.messageLevel() in setOf(android.webkit.ConsoleMessage.MessageLevel.ERROR, android.webkit.ConsoleMessage.MessageLevel.WARNING))
            onConsole(message.messageLevel().name, message.message().orEmpty(), message.sourceId().orEmpty(), message.lineNumber())
        return super.onConsoleMessage(message)
    }

    override fun onReceivedTitle(view: WebView?, title: String?) {
        super.onReceivedTitle(view, title)
        tabViewModel.currentTitle.set(title)
        if (view != null) view.url?.let { onPageTitle(view, it, title) }
    }

    override fun onPermissionRequest(request: PermissionRequest?) {
        val resources = request?.resources
        if (resources?.contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE) == true ||
            resources?.contains(PermissionRequest.RESOURCE_VIDEO_CAPTURE) == true
        ) {
            request.deny()
        } else {
            super.onPermissionRequest(request)
        }
    }

    override fun onCreateWindow(
        view: WebView?,
        isDialog: Boolean,
        isUserGesture: Boolean,
        resultMsg: Message?
    ): Boolean {
        if (!isUserGesture || view == null || resultMsg == null) {
            return false
        }
        val hitTestResult = view.hitTestResult
        val url = hitTestResult.extra

        // Check if the click was on a valid link URL.
        if (hitTestResult.type != WebView.HitTestResult.SRC_ANCHOR_TYPE || url.isNullOrBlank()) {
            return false
        }
        AppLogger.d("ON_CREATE_WINDOW: URL from HitTestResult: $url")

        if (!url.startsWith("http")) {
            AppLogger.d("ON_CREATE_WINDOW: Blocking ad or non-http scheme: $url")
            return false // Blocked
        }

        try {
            val transport = resultMsg.obj as WebView.WebViewTransport
            val newWebView = NestedWebView(view.context)
            WebViewAudio.setMuted(newWebView, mainActivity.sharedPrefHelper.browserMuted.value)
            transport.webView = newWebView

            tabViewModel.openPageEvent.value =
                WebTab(
                    webview = newWebView,
                    resultMsg = resultMsg,
                    url = url,
                    title = "Loading...",
                    icon = null
                )

            return true
        } catch (e: Exception) {
            AppLogger.e("Failed to create new WebView window: ${e.message}")
            Toast.makeText(view.context, "WebView provider not available.", Toast.LENGTH_SHORT)
                .show()
            return false
        }
    }

    override fun onReceivedIcon(view: WebView?, icon: Bitmap?) {
        val pageTab = pageTabProvider.getPageTab(tabViewModel.thisTabIndex.get())

        val headers = pageTab.getHeaders() ?: emptyMap()
        val updateTab = WebTab(
            pageTab.getUrl(),
            pageTab.getTitle(),
            icon ?: pageTab.getFavicon(),
            headers,
            view,
            id = pageTab.id, refreshToken = pageTab.refreshToken, visitedPositions = pageTab.visitedPositions, pageHistory = pageTab.pageHistory
        )
        updateTabEvent.value = updateTab
    }

    override fun onProgressChanged(view: WebView?, newProgress: Int) {
        super.onProgressChanged(view, newProgress)
        tabViewModel.updateWebProgress(newProgress)
        if (view != null) onPageProgress(view)
    }

    override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
        super.onShowCustomView(view, callback)
        if (view == null || fullScreenCallback != null) { callback?.onCustomViewHidden(); return }
        fullScreenCallback = callback
        mainActivity.requestedOrientation = if (settingsViewModel.isLockPortrait.get())
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_FULL_USER
        dataBinding.webviewContainer.visibility = View.GONE
        mainActivity.setWebVideoFullscreen(true)
        (mainActivity).window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        dataBinding.customView.addView(view)
        appUtil.hideSystemUI(mainActivity.window, dataBinding.customView)
        dataBinding.customView.visibility = View.VISIBLE
        dataBinding.containerBrowser.visibility =
            View.GONE
    }

    override fun onHideCustomView() {
        super.onHideCustomView()
        val callback = fullScreenCallback ?: return
        fullScreenCallback = null
        dataBinding.customView.removeAllViews()
        dataBinding.webviewContainer.visibility = View.VISIBLE
        dataBinding.customView.visibility = View.GONE
        (mainActivity).window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        mainActivity.setWebVideoFullscreen(false)
        dataBinding.containerBrowser.visibility =
            View.VISIBLE
        mainActivity.requestedOrientation = if (settingsViewModel.isLockPortrait.get()) {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        } else {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        appUtil.showSystemUI(mainActivity.window, dataBinding.customView)
        runCatching { callback.onCustomViewHidden() }
    }
}
