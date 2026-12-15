package com.myAllVideoBrowser.util

import com.myAllVideoBrowser.ui.main.home.browser.ContentType
import com.myAllVideoBrowser.util.proxy_utils.OkHttpProxyClient
import okhttp3.Headers
import okhttp3.Request
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import java.io.IOException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.CancellationException
import kotlin.coroutines.resume

class VideoUtils {
    companion object {
        suspend fun probeContentType(url: String, headers: Headers?, proxyClient: OkHttpProxyClient): ContentType = try {
            probeContentType(url, headers, proxyClient.getProxyOkHttpClient())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            ContentType.OTHER
        }

        internal suspend fun probeContentType(url: String, headers: Headers?, calls: Call.Factory): ContentType {
            val known = ResourceProbePolicy.knownType(url)
            if (known != ContentType.OTHER) return known
            if (!ResourceProbePolicy.shouldProbe(url, "GET", false, "")) return ContentType.OTHER
            return try {
                val call = calls.newCall(Request.Builder().url(url).headers(headers ?: Headers.headersOf()).get().build())
                suspendCancellableCoroutine { continuation ->
                    continuation.invokeOnCancellation { call.cancel() }
                    call.enqueue(object : Callback {
                        override fun onFailure(call: Call, e: IOException) {
                            continuation.resume(ContentType.OTHER)
                        }
                        override fun onResponse(call: Call, response: Response) {
                            // Closing the response also covers cancellation racing a delivered header/body.
                            val type = runCatching { response.use {
                                if (continuation.isActive) contentType(it) else ContentType.OTHER
                            } }.getOrDefault(ContentType.OTHER)
                            continuation.resume(type)
                        }
                    })
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ContentType.OTHER
            }
        }

        private fun contentType(response: Response): ContentType {
            val contentTypeStr = response.header("Content-Type")

            return when {
                contentTypeStr?.contains("mpegurl") == true -> ContentType.M3U8
                contentTypeStr?.contains("dash") == true -> ContentType.MPD
                contentTypeStr?.contains("video") == true -> ContentType.VIDEO
                contentTypeStr?.contains(
                    "audio",
                    ignoreCase = true
                ) == true -> ContentType.AUDIO

                contentTypeStr?.contains("application/octet-stream") == true -> {
                    response.body.charStream().use { reader ->
                        val buffer = CharArray(512)
                        val count = reader.read(buffer)
                        val content = if (count > 0) String(buffer, 0, count).trimStart() else ""
                        when {
                            content.startsWith("#EXTM3U") -> ContentType.M3U8
                            content.contains("<MPD") -> ContentType.MPD
                            else -> ContentType.OTHER
                        }
                    }
                }

                else -> ContentType.OTHER
            }
        }
    }
}
