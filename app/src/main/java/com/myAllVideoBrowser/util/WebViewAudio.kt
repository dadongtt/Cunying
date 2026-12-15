package com.myAllVideoBrowser.util

import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

internal object WebViewAudio {
    val supported: Boolean by lazy {
        runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.MUTE_AUDIO) }.getOrDefault(false)
    }

    fun setMuted(webView: WebView, muted: Boolean) {
        if (!supported) return
        try {
            WebViewCompat.setAudioMuted(webView, muted)
        } catch (error: RuntimeException) {
            AppLogger.w("WebView audio mute could not be applied: ${error.javaClass.simpleName}")
        }
    }
}
