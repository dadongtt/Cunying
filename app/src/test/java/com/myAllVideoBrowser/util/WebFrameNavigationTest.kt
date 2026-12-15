package com.myAllVideoBrowser.util

import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebView
import com.myAllVideoBrowser.ui.main.home.browser.CustomWebViewClient
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.CALLS_REAL_METHODS
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`

class WebFrameNavigationTest {
    // Embedded-frame decisions do not require a running tab or WebView.
    private val client = mock(CustomWebViewClient::class.java, CALLS_REAL_METHODS)
    private val view = mock(WebView::class.java)

    @Test fun embeddedHttpAndHttpsStayInWebView() {
        for (scheme in listOf("http", "https")) {
            assertFalse(client.shouldOverrideUrlLoading(view, frameRequest(scheme)))
        }
        verifyNoInteractions(view)
    }

    @Test fun embeddedNonWebSchemesKeepExistingBlocking() {
        for (scheme in listOf("file", "intent", "data", "http-custom", null)) {
            assertTrue(client.shouldOverrideUrlLoading(view, frameRequest(scheme)))
        }
        verifyNoInteractions(view)
    }

    private fun frameRequest(scheme: String?): WebResourceRequest {
        val destination = mock(Uri::class.java)
        `when`(destination.scheme).thenReturn(scheme)
        return mock(WebResourceRequest::class.java).also { request ->
            `when`(request.url).thenReturn(destination)
            `when`(request.isForMainFrame).thenReturn(false)
        }
    }
}
