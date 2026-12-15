package com.myAllVideoBrowser.util

import io.reactivex.rxjava3.disposables.Disposable
import okhttp3.Call
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.InterruptedIOException
import java.net.ProtocolException

/** One optional media check, including redirects and its unauthenticated compatibility retry. */
class RegularMediaProbe(client: OkHttpClient, private val cookies: (String) -> String?) : Disposable {
    data class Result(val request: Request, val code: Int, val contentType: String, val contentLength: Long)

    private val client = client.newBuilder().followRedirects(false).followSslRedirects(false).build()
    private var cancelled = false
    private var activeCall: Call? = null

    @Synchronized override fun isDisposed() = cancelled

    override fun dispose() {
        val call = synchronized(this) { cancelled = true; activeCall }
        call?.cancel()
    }

    private fun execute(request: Request): Response {
        val call = client.newCall(request)
        synchronized(this) {
            if (cancelled) throw InterruptedIOException("Media check cancelled")
            activeCall = call
        }
        return call.execute()
    }

    private fun followRedirects(initial: Request, includeCookies: Boolean): Response {
        var request = initial
        for (hop in 0..20) {
            if (isDisposed) throw InterruptedIOException("Media check cancelled")
            if (includeCookies) {
                val value = cookies(request.url.toString())
                if (!value.isNullOrEmpty()) request = request.newBuilder().header("Cookie", value).build()
            }
            val response = execute(request)
            if (response.code !in setOf(301, 302, 303, 307, 308)) return response
            request = response.use {
                val target = response.header("Location")?.let { request.url.resolve(it) }
                    ?: throw ProtocolException("Invalid media redirect")
                if (hop == 20) throw ProtocolException("Too many media redirects")
                request.newBuilder().url(target).apply {
                    response.header("Access-Control-Allow-Origin")?.let { header("Referer", it) }
                    if (target.host != request.url.host || target.port != request.url.port || target.scheme != request.url.scheme) {
                        removeHeader("Authorization")
                        removeHeader("Cookie")
                    }
                }.build()
            }
        }
        throw ProtocolException("Too many media redirects")
    }

    fun inspect(url: String, headers: Headers, includeCookies: Boolean = true): Result {
        // Preserve the existing redirect/Referer compatibility pass, now on cancellable proxy-aware calls.
        val request = Request.Builder().url(url).headers(headers).build()
        val resolved = followRedirects(request, includeCookies = false).use { it.request }
        return followRedirects(resolved, includeCookies).use { response ->
            Result(response.request, response.code, response.body.contentType().toString(), response.body.contentLength())
        }
    }
}
