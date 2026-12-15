package com.myAllVideoBrowser.util

import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.`when`

class MediaProbeCookiesTest {
    private val mediaUrl = "https://cdn.example.com/video/index.m3u8"
    private val pageUrl = "https://player.example.org/watch"

    @Test fun supportedWebViewPreservesItsOriginalCookieHeader() {
        mockStatic(CookieManager::class.java).use { cookies ->
            val request = resourceRequest(mapOf("cOoKiE" to "session=first; session=second"))
            val probe = checkNotNull(CookieUtils.webResourceRequestToOkHttpRequest(request, usesWebViewCookies = true))

            assertEquals("session=first; session=second", probe.header("Cookie"))
            assertEquals(pageUrl, probe.header("Referer"))
            assertEquals("TestAgent", probe.header("User-Agent"))
            cookies.verifyNoInteractions()
        }
    }

    @Test fun supportedWebViewDoesNotAddCookiesWhenTheRequestHasNone() {
        mockStatic(CookieManager::class.java).use { cookies ->
            val probe = checkNotNull(CookieUtils.webResourceRequestToOkHttpRequest(
                resourceRequest(emptyMap()), usesWebViewCookies = true,
            ))

            assertNull(probe.header("Cookie"))
            cookies.verifyNoInteractions()
        }
    }

    @Test fun legacyRequestsKeepTheirExistingCookiePreparation() {
        val manager = mock(CookieManager::class.java)
        `when`(manager.getCookie(mediaUrl)).thenReturn("media=1; common=1")
        `when`(manager.getCookie(pageUrl)).thenReturn("common=1; page=2")
        mockStatic(CookieManager::class.java).use { cookies ->
            cookies.`when`<CookieManager> { CookieManager.getInstance() }.thenReturn(manager)
            val probe = checkNotNull(CookieUtils.webResourceRequestToOkHttpRequest(resourceRequest(emptyMap())))

            assertEquals("media=1; common=1; page=2", probe.header("Cookie"))
        }
    }

    private fun resourceRequest(headers: Map<String, String>): WebResourceRequest {
        val uri = mock(Uri::class.java)
        `when`(uri.toString()).thenReturn(mediaUrl)
        return mock(WebResourceRequest::class.java).also { request ->
            `when`(request.url).thenReturn(uri)
            `when`(request.method).thenReturn("GET")
            `when`(request.requestHeaders).thenReturn(mapOf("User-Agent" to "TestAgent", "Referer" to pageUrl) + headers)
        }
    }
}
