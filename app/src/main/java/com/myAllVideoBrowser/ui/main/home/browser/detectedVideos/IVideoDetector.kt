package com.myAllVideoBrowser.ui.main.home.browser.detectedVideos

import androidx.databinding.ObservableBoolean
import io.reactivex.rxjava3.disposables.Disposable
import okhttp3.Request

interface IVideoDetector {
    fun rememberCurrentPage() {}
    fun onPageMediaCatalog(pageUrl: String, result: String, retry: Boolean = false) {}

    fun onStartPage(url: String, userAgentString: String, newDocument: Boolean = false)

    fun verifyLinkStatus(
        resourceRequest: Request,
        hlsTitle: String? = null,
        isM3u8: Boolean = false,
        isMpd: Boolean = false
    )

    fun checkRegularVideoOrAudio(
        request: Request?,
        isCheckOnAudio: Boolean,
        isCheckOnVideo: Boolean
    ): Disposable?

    fun cancelAllCheckJobs()

    fun cancelRegularChecks() {}

    fun hasCheckLoadingsRegular(): ObservableBoolean

    fun hasCheckLoadingsM3u8(): ObservableBoolean
}
