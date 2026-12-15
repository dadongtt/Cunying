package com.myAllVideoBrowser.util.downloaders.super_x_downloader

import com.myAllVideoBrowser.util.AppLogger
import com.myAllVideoBrowser.util.downloaders.DownloadTuning
import com.myAllVideoBrowser.util.SegmentDiagnosticPolicy
import com.myAllVideoBrowser.util.downloaders.DownloadTuning.Parameter
import com.myAllVideoBrowser.util.downloaders.super_x_downloader.control.FileBasedDownloadController
import kotlinx.coroutines.*
import okhttp3.ConnectionPool
import okhttp3.Headers.Companion.toHeaders
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Call
import okhttp3.Connection
import okhttp3.EventListener
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ProtocolException
import java.net.Proxy
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

open class PermanentSegmentException(message: String) : IOException(message)
internal class ExpiredSegmentUrlException(message: String) : PermanentSegmentException(message)
internal class SegmentUrlUpdatedException : IOException("已获取新的分段地址")
internal class SegmentHttpException(val retryAfter: Long, message: String) : IOException(message)

/** Publish only complete segments. HLS requests discard incomplete attempts before retrying. */
class SegmentDownloader(
    client: OkHttpClient,
    private val headers: Map<String, String>,
    private val controller: FileBasedDownloadController,
    private val onProgress: ((Long) -> Unit)? = null,
    private val maxAttempts: Int = 8,
    private val retryDelayMillis: (Int) -> Long = { (1500L * it).coerceAtMost(8000L) },
    private val onRetry: (String, Int, Int) -> Unit = { _, _, _ -> },
    private val onActivity: () -> Unit = {},
    private val network: SegmentNetworkGate = SegmentNetworkGate.shared,
    private val recoveryOnly: Boolean = false,
    private val diagnosticTaskId: String = "",
    private val routePlanner: SegmentRoutePlanner = SegmentRoutePlanner(),
    retryIdleTimeoutMillis: Long = 0,
    private val preferOpenEndedResume: Boolean = false,
    private val retryState: SegmentRetryState? = null,
    private val beforeAttempt: suspend () -> Unit = {},
    tuning: DownloadTuning.Snapshot = DownloadTuning.current(),
    private val onValidatedProgress: (String) -> Unit = {},
    private val onFailure: (String) -> Unit = {},
    private val restartFromZero: Boolean = false,
    private val onRequest: () -> Unit = {},
    private val directNetworkHandle: () -> Long? = { null },
    private val onQueuedCompletion: () -> Unit = {},
) {
    private var peerHealth: HlsPeerHealth? = null

    internal fun usePeerHealth(health: HlsPeerHealth) = apply { peerHealth = health }

    private val retryIdleTimeoutNanos = TimeUnit.MILLISECONDS.toNanos(retryIdleTimeoutMillis)
    private val client = client.newBuilder().connectTimeout(tuning[Parameter.CONNECT].toLong(), TimeUnit.SECONDS)
        .readTimeout(tuning[Parameter.READ].toLong(), TimeUnit.SECONDS)
        .callTimeout(tuning[Parameter.CALL].toLong(), TimeUnit.SECONDS).build()

    init { require(maxAttempts > 0) }

    private fun clearPartialFiles(outputFile: File) {
        var removedBytes = 0L
        var removedFiles = 0
        for (suffix in listOf(".part", ".part.validator", ".part.replacement")) {
            val file = File(outputFile.path + suffix)
            if (!file.exists()) continue
            val bytes = file.length()
            if (!file.delete()) throw PermanentSegmentException("无法清理失败分段的临时文件 ${file.name}")
            removedBytes += bytes
            removedFiles++
        }
        if (removedFiles > 0) AppLogger.downloadDetail { "task=$diagnosticTaskId segmentFile=${outputFile.name} cleanup=complete files=$removedFiles bytes=$removedBytes" }
    }

    suspend fun download(segmentUrl: String, outputFile: File, logPrefix: String,
        segmentIdentifier: Any, diagnosticAttempt: Int = 0, alternateUrl: () -> String? = { null }): Long = coroutineScope {
        if (restartFromZero) clearPartialFiles(outputFile)
        if (outputFile.exists() && outputFile.length() > 0) return@coroutineScope outputFile.length()
        val partial = File(outputFile.path + ".part")
        val validatorFile = File(partial.path + ".validator")
        val replacementPartial = File(partial.path + ".replacement")
        val url = Request.Builder().url(segmentUrl).build().url
        val host = url.host
        val origin = HlsPeerHealth.Origin(url)
        val scorePeers = peerHealth?.takeIf {
            client.proxy?.let { it.type() == Proxy.Type.DIRECT }
                ?: runCatching { client.proxySelector.select(url.toUri()).all { p -> p.type() == Proxy.Type.DIRECT } }
                    .getOrDefault(false)
        }
        val retryKey = outputFile.absolutePath
        if (!restartFromZero && validatorFile.isFile) retryState?.progressed(retryKey, partial.length())
        var failure: IOException? = null
        var fullRequestNext = false
        for (attempt in 1..maxAttempts) {
            currentCoroutineContext().ensureActive()
            if (controller.isInterrupted()) throw CancellationException("Download interrupted by user")
            val networkWaitStarted = com.myAllVideoBrowser.util.DownloadClock.nanos()
            beforeAttempt()
            val networkWaitMillis = TimeUnit.NANOSECONDS.toMillis(com.myAllVideoBrowser.util.DownloadClock.nanos() - networkWaitStarted)
            val startedAt = com.myAllVideoBrowser.util.DownloadClock.nanos()
            var stage = "waiting_for_slot"
            var status = 0
            var resumeOffset = 0L
            var transferred = 0L
            var protocol = ""
            var requestRange: String? = null
            val rememberedFullRequest = retryState?.takeFullRequest(retryKey) == true
            val fullRequest = restartFromZero || fullRequestNext || rememberedFullRequest
            fullRequestNext = false
            var peer = ""
            var directPeer = ""
            var readNanos = 0L
            var peerAttempt: HlsPeerHealth.Attempt? = null
            var isolatedPool: ConnectionPool? = null
            var transportFailed = false
            var complete = false
            var slotAt = startedAt
            var requestProgressAt = startedAt
            var responseAt = 0L
            var firstByteAt = 0L
            var replacementValidator: String? = null
            var replacementTotal = -1L
            val retrying = recoveryOnly || attempt > 1
            val sampledDetails = SegmentDiagnosticPolicy.detailed(
                segmentIdentifier, retrying, attempt, diagnosticAttempt)
            val traceSteps = sampledDetails && (!restartFromZero || retrying || diagnosticAttempt > 1)
            try {
                val bytes = network.transfer(host, recovering = retrying) {
                    slotAt = com.myAllVideoBrowser.util.DownloadClock.nanos()
                    requestProgressAt = slotAt
                    if (controller.isInterrupted()) throw CancellationException("Download interrupted by user")
                    if (restartFromZero) {
                        if (alternateUrl()?.let { it != segmentUrl } == true) throw SegmentUrlUpdatedException()
                        clearPartialFiles(outputFile)
                    }
                    val ranked = scorePeers?.let { health ->
                        directNetworkHandle()?.let { health.begin(it, origin, allowTrial = !retrying) }
                    }
                    peerAttempt = ranked
                    val base = if (!retrying && ranked != null) routePlanner.normalClient(client, ranked) else client
                    if (!retrying && ranked?.trial != null) isolatedPool = base.connectionPool
                    val attemptClient = base.newBuilder().eventListener(object : EventListener() {
                        override fun connectionAcquired(call: Call, connection: Connection) {
                            val route = connection.route()
                            peer = route.socketAddress.address?.hostAddress.orEmpty()
                            directPeer = peer.takeIf {
                                ranked != null &&
                                route.proxy.type() == Proxy.Type.DIRECT && HlsPeerHealth.Origin(route.address.url) == origin
                            }.orEmpty()
                        }

                        override fun requestHeadersEnd(call: Call, request: Request) {
                            if (ranked != null && HlsPeerHealth.Origin(request.url) != origin) directPeer = ""
                        }
                    }).apply {
                        if (retrying) {
                            protocols(listOf(Protocol.HTTP_1_1))
                            cache(null)
                            val retryDns = routePlanner.dns(client.dns, segmentUrl)
                            dns(ranked?.dns(retryDns) ?: retryDns)
                            connectionPool(ConnectionPool(2, 30, TimeUnit.SECONDS).also { isolatedPool = it })
                        } else if (ranked?.trial != null) cache(null)
                    }.build()
                    var bounded = !fullRequest && !preferOpenEndedResume && (recoveryOnly || attempt > 1)
                    var completedBytes: Long? = null
                    while (completedBytes == null) {
                    val validator = if (validatorFile.isFile) validatorFile.readText() else ""
                    val offset = if (!fullRequest && validator.isNotBlank()) partial.length() else 0L
                    resumeOffset = offset
                    val rangeEnd = if (bounded) offset + 512 * 1024 - 1 else null
                    val request = Request.Builder().url(segmentUrl).headers(headers.toHeaders())
                        .removeHeader("Range").removeHeader("If-Range").header("Accept-Encoding", "identity").apply {
                        if (bounded || offset > 0) header("Range", "bytes=$offset-${rangeEnd ?: ""}")
                        if (offset > 0) header("If-Range", validator)
                        if (recoveryOnly || attempt > 1 || offset > 0 || fullRequest) {
                            header("Cache-Control", "no-cache"); header("Pragma", "no-cache")
                        }
                    }.build()
                    requestRange = request.header("Range")
                    val call = attemptClient.newCall(request)
                    stage = "request"
                    onRequest()
                    if (traceSteps) AppLogger.downloadDetail { "$logPrefix task=$diagnosticTaskId segment=$segmentIdentifier cycle=$diagnosticAttempt attempt=$attempt/$maxAttempts request url=$segmentUrl mode=${if (restartFromZero) "whole" else "resumable"} range=${requestRange ?: "none"} queueMs=${(slotAt-startedAt)/1000000} networkWaitMs=$networkWaitMillis recovering=$retrying" }
                    val lastActivity = if (retryIdleTimeoutNanos > 0) {
                        AtomicLong(com.myAllVideoBrowser.util.DownloadClock.nanos())
                    } else null
                     val receivingBody = AtomicBoolean()
                    val idleExpired = AtomicBoolean()
                    val routeUpdated = AtomicBoolean()
                    val watch = launch(Dispatchers.IO) {
                        try {
                            while (isActive && !controller.isInterrupted()) {
                                 val idle = lastActivity != null &&
                                     com.myAllVideoBrowser.util.DownloadClock.nanos() - lastActivity.get() >= retryIdleTimeoutNanos
                                 // A new address is useful when waiting, but switching a live body
                                 // would discard bytes and restart the entire HLS segment.
                                 if ((lastActivity == null || !receivingBody.get() || idle) &&
                                     alternateUrl()?.let { it != segmentUrl } == true) {
                                    routeUpdated.set(true)
                                    break
                                }
                                 if (idle) {
                                    idleExpired.set(true)
                                    break
                                }
                                delay(250)
                            }
                        } finally { call.cancel() }
                    }
                    try {
                        completedBytes = call.execute().use { response ->
                             if (lastActivity != null) lastActivity.set(com.myAllVideoBrowser.util.DownloadClock.nanos())
                            status = response.code; protocol = response.protocol.toString(); stage = "response"
                            responseAt = com.myAllVideoBrowser.util.DownloadClock.nanos()
                            if (traceSteps || !response.isSuccessful) AppLogger.downloadDetail { "$logPrefix task=$diagnosticTaskId segment=$segmentIdentifier response http=$status protocol=$protocol peer=$peer headersMs=${(responseAt-slotAt)/1000000} url=${response.request.url} length=${response.body.contentLength()} contentRange=${response.header("Content-Range")} etag=${response.header("ETag")} modified=${response.header("Last-Modified")}" }
                            if (response.code in setOf(401, 403, 404, 410))
                                throw ExpiredSegmentUrlException("分段 $segmentIdentifier: HTTP ${response.code}，请更新视频地址后重试")
                            if (response.code == 400)
                                throw PermanentSegmentException("分段 $segmentIdentifier: HTTP 400，请更新视频地址后重试")
                            if (!response.isSuccessful) {
                                if (response.code == 416) {
                                    fullRequestNext = true
                                    retryState?.requestFullNext(retryKey)
                                }
                                throw SegmentHttpException((response.header("Retry-After")?.toLongOrNull() ?: 0L)
                                    .coerceIn(0, 30) * 1000, "分段 $segmentIdentifier: HTTP ${response.code}")
                            }
                            var append = false
                            var expectedTotal = response.body.contentLength()
                            var receivedRangeEnd: Long? = null
                            var expectedRangeBytes: Long? = null
                            if (response.code == 206) {
                                val range = Regex("bytes (\\d+)-(\\d+)/(\\d+)")
                                    .matchEntire(response.header("Content-Range").orEmpty())
                                val start = range?.groupValues?.get(1)?.toLongOrNull()
                                val end = range?.groupValues?.get(2)?.toLongOrNull()
                                val total = range?.groupValues?.get(3)?.toLongOrNull()
                                if (start != offset || end == null || total == null || end < offset || end >= total) {
                                    throw IOException("Invalid segment Content-Range")
                                }
                                append = offset > 0
                                expectedTotal = total
                                receivedRangeEnd = end
                                expectedRangeBytes = end - offset + 1
                            }
                            val nextValidator = response.header("ETag")?.takeUnless { it.startsWith("W/") }
                                ?: response.header("Last-Modified").orEmpty()
                            if (append && nextValidator.isNotBlank() && nextValidator != validator) {
                                partial.delete(); validatorFile.delete()
                                throw IOException("Segment validator changed during range download")
                            }
                            // A response from byte zero is a separate candidate until verified in full.
                            val keepOldPartial = !append && validator.isNotBlank() && partial.length() > 0
                            val target = if (keepOldPartial) replacementPartial else partial
                            if (keepOldPartial && nextValidator == validator) {
                                replacementValidator = validator
                                replacementTotal = expectedTotal
                            }
                            var copied = 0L
                            stage = "body"
                            response.body.byteStream().use { input ->
                                FileOutputStream(target, append).use { output ->
                                    if (!restartFromZero && !keepOldPartial) {
                                        val savedValidator = nextValidator.ifBlank { if (append) validator else "" }
                                        if (savedValidator.isNotBlank()) validatorFile.writeText(savedValidator)
                                        else validatorFile.delete()
                                    }
                                    val buffer = ByteArray(32 * 1024)
                                    while (true) {
                                        currentCoroutineContext().ensureActive()
                                        if (controller.isInterrupted()) throw CancellationException("Download interrupted by user")
                                        val readStarted = if (ranked != null) System.nanoTime() else 0L
                                        val size = input.read(buffer)
                                        if (ranked != null) readNanos += System.nanoTime() - readStarted
                                        if (size < 0) break
                                        if (firstByteAt == 0L) firstByteAt = com.myAllVideoBrowser.util.DownloadClock.nanos()
                                         if (lastActivity != null && size > 0) {
                                             lastActivity.set(com.myAllVideoBrowser.util.DownloadClock.nanos())
                                             receivingBody.set(true)
                                         }
                                        output.write(buffer, 0, size)
                                        copied += size
                                        transferred += size
                                        // A replacement response repeating the same prefix is not saved progress.
                                        if (restartFromZero) {
                                            onActivity()
                                        } else if (!keepOldPartial) {
                                            if (validatorFile.isFile && retryState?.progressed(retryKey, target.length()) == true) {
                                                requestProgressAt = com.myAllVideoBrowser.util.DownloadClock.nanos()
                                                onValidatedProgress("$logPrefix:$segmentIdentifier")
                                            }
                                            onActivity()
                                        } else if (replacementValidator != null && copied > partial.length()) {
                                            if (retryState?.progressed(retryKey, copied) == true) {
                                                requestProgressAt = com.myAllVideoBrowser.util.DownloadClock.nanos()
                                                onValidatedProgress("$logPrefix:$segmentIdentifier")
                                            }
                                            onActivity()
                                        }
                                    }
                                }
                            }
                            val expectedBody = response.body.contentLength()
                            stage = "validation"
                            if (copied <= 0 || (expectedBody >= 0 && copied != expectedBody) ||
                                (expectedRangeBytes != null && copied != expectedRangeBytes))
                                throw IOException("Incomplete segment: ${target.length()} of $expectedTotal bytes")
                            if (receivedRangeEnd != null && receivedRangeEnd + 1 < expectedTotal) {
                                if (restartFromZero) throw IOException("Incomplete segment response range")
                                if (keepOldPartial) throw IOException("Full segment request returned an incomplete range")
                                // Only resume a representation the server can validate; otherwise fall back to a full response.
                                if (!validatorFile.isFile || validatorFile.readText().isBlank()) {
                                    if (!bounded) throw IOException("Partial segment response has no usable validator")
                                    bounded = false
                                }
                                null
                            } else {
                                if (expectedTotal >= 0 && target.length() != expectedTotal)
                                    throw IOException("Incomplete segment: ${target.length()} of $expectedTotal bytes")
                                if (!target.renameTo(outputFile)) throw PermanentSegmentException("Could not finalize segment")
                                if (keepOldPartial) partial.delete()
                                validatorFile.delete()
                                outputFile.length()
                            }
                        }
                    } catch (error: IOException) {
                        if (routeUpdated.get() && error !is PermanentSegmentException) throw SegmentUrlUpdatedException()
                        if (idleExpired.get() && error !is PermanentSegmentException && error !is SegmentHttpException) {
                            throw SocketTimeoutException("Segment retry idle timeout").apply { initCause(error) }
                        }
                        throw error
                    } finally { watch.cancelAndJoin() }
                    }
                    checkNotNull(completedBytes)
                }
                retryState?.completed(retryKey)
                complete = true
                if (restartFromZero) onValidatedProgress("$logPrefix:$segmentIdentifier")
                val requestMillis = (com.myAllVideoBrowser.util.DownloadClock.nanos()-slotAt)/1000000
                val queueMillis = (slotAt-startedAt)/1000000
                if (queueMillis >= SegmentDiagnosticPolicy.QUEUE_SAMPLE_THRESHOLD_MS) onQueuedCompletion()
                if (SegmentDiagnosticPolicy.completion(sampledDetails, requestMillis, networkWaitMillis))
                    AppLogger.downloadDetail {
                        "$logPrefix task=$diagnosticTaskId segment=$segmentIdentifier complete cycle=$diagnosticAttempt " +
                            "bytes=$bytes http=$status protocol=$protocol host=$host peer=$peer range=${requestRange ?: "none"} " +
                            "queueMs=$queueMillis networkWaitMs=$networkWaitMillis requestMs=$requestMillis " +
                            "headersMs=${(responseAt-slotAt)/1000000} firstByteMs=${if (firstByteAt == 0L) -1 else (firstByteAt-slotAt)/1000000}"
                    }
                onProgress?.invoke(bytes)
                return@coroutineScope bytes
            } catch (error: IOException) {
                currentCoroutineContext().ensureActive()
                if (controller.isInterrupted()) throw CancellationException("Download interrupted by user")
                if (restartFromZero && error !is SegmentUrlUpdatedException) onFailure("$logPrefix:$segmentIdentifier")
                if (error is SegmentUrlUpdatedException) AppLogger.downloadDetail { "$logPrefix task=$diagnosticTaskId segment=$segmentIdentifier request=retired reason=verified_address_updated transferred=$transferred nextMode=whole" }
                if (error is SegmentUrlUpdatedException || error is PermanentSegmentException) throw error
                if (error.message.orEmpty().let {
                    it.contains("ENOSPC") || it.contains("denied", true) || it.contains("ENOENT") || it.contains("OOM error")
                }) throw PermanentSegmentException(error.message.orEmpty())
                routePlanner.failed(segmentUrl, peer)
                transportFailed = when (stage) {
                    "request", "body" -> error is InterruptedIOException || error is SocketException ||
                        (stage == "body" && error is ProtocolException)
                    "validation" -> error.message.orEmpty().startsWith("Incomplete segment:")
                    else -> false
                }
                if (!restartFromZero) onFailure("$logPrefix:$segmentIdentifier")
                failure = error
                if (error.message == "Invalid segment Content-Range") {
                    fullRequestNext = true
                    retryState?.requestFullNext(retryKey)
                }
                AppLogger.downloadDetailWarning {
                    "$logPrefix task=$diagnosticTaskId segment $segmentIdentifier cycle=$diagnosticAttempt attempt $attempt/$maxAttempts: " +
                        "${error.javaClass.simpleName}: ${error.message}; host=$host; peer=$peer; stage=$stage; http=$status; protocol=$protocol; " +
                        "elapsedMs=${(com.myAllVideoBrowser.util.DownloadClock.nanos()-startedAt)/1000000}; " +
                        "queueMs=${(slotAt-startedAt)/1000000}; networkWaitMs=$networkWaitMillis; rangeStart=$resumeOffset; " +
                        "range=${requestRange ?: "none"}; transferred=$transferred; partial=${partial.length()}; " +
                        "validator=${validatorFile.isFile}; nextRoute=alternate_dns_peer" +
                        (if (sampledDetails && !traceSteps) " url=$segmentUrl" else "")
                }
                if (stage in setOf("body", "validation") && requestRange != null && transferred == 0L) {
                    // Try a different request shape without erasing the verified prefix.
                    fullRequestNext = true
                    retryState?.requestFullNext(retryKey)
                    AppLogger.downloadDetailWarning { "$logPrefix task=$diagnosticTaskId segment $segmentIdentifier stalled range; retained partial=${partial.length()}; next request from zero without Range, bypass cache" }
                }
                val stalledRequestMillis = TimeUnit.NANOSECONDS.toMillis(com.myAllVideoBrowser.util.DownloadClock.nanos() - requestProgressAt)
                if (retryState?.failed(retryKey, if (restartFromZero) 0 else stalledRequestMillis) == true) {
                    throw SegmentRecoveryExhaustedException(error)
                }
                if (attempt < maxAttempts) {
                    onRetry("$logPrefix:$segmentIdentifier", attempt + 1, maxAttempts)
                    delay(maxOf(retryDelayMillis(attempt), (error as? SegmentHttpException)?.retryAfter ?: 0))
                }
            } finally {
                val scored = peerAttempt
                if (scored != null) scorePeers?.finish(scored, directNetworkHandle(), retryKey, directPeer,
                    transportFailed, if (complete) transferred else 0, readNanos)
                isolatedPool?.evictAll()
                // A verified replacement can improve the checkpoint even when its tail resets.
                if (replacementValidator != null && replacementPartial.isFile &&
                    replacementPartial.length() > partial.length() &&
                    (replacementTotal < 0 || replacementPartial.length() <= replacementTotal)) {
                    runCatching {
                        java.nio.file.Files.move(replacementPartial.toPath(), partial.toPath(),
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                        validatorFile.writeText(replacementValidator)
                    }.onFailure { AppLogger.w("$logPrefix task=$diagnosticTaskId segment=$segmentIdentifier checkpoint replacement failed: ${it.message}") }
                }
                replacementPartial.delete()
                if (restartFromZero) clearPartialFiles(outputFile)
            }
        }
        throw IOException("Failed to download segment $segmentIdentifier after $maxAttempts attempts: ${failure?.message.orEmpty().take(200)}", failure)
    }
}
