package com.myAllVideoBrowser.util.downloaders.super_x_downloader

import com.myAllVideoBrowser.util.AppLogger
import com.myAllVideoBrowser.util.DownloadClock
import okhttp3.Dns
import okhttp3.HttpUrl
import java.util.concurrent.TimeUnit

/** Transfer outcomes are shared by HLS tasks on the current network. Nothing is written to disk. */
internal class HlsPeerHealth(
    private val now: () -> Long = { TimeUnit.NANOSECONDS.toMillis(DownloadClock.nanos()) },
    private val event: (String) -> Unit = { message -> AppLogger.downloadDetail { message } },
) {
    data class Origin(val scheme: String, val host: String, val port: Int) {
        constructor(url: HttpUrl) : this(url.scheme, url.host, url.port)
    }

    data class Attempt(
        val generation: Long,
        val origin: Origin,
        val avoided: Set<String>,
        val trial: String?,
    ) {
        fun dns(delegate: Dns): Dns = Dns { host ->
            val addresses = delegate.lookup(host)
            if (host != origin.host) addresses else addresses.sortedBy {
                val ip = it.hostAddress.orEmpty()
                when {
                    ip == trial -> 0
                    ip in avoided -> 2
                    else -> 1
                }
            }
        }
    }

    private class Peer(var seenAt: Long) {
        var bytesPerSecond = 0L
        var lastStrike: String? = null
        var strikeAt = 0L
        var retryAt: Long? = null
        var trying = false
    }

    private var network: Long? = null
    private var generation = 0L
    private val origins = LinkedHashMap<Origin, LinkedHashMap<String, Peer>>(32, .75f, true)

    @Synchronized
    fun begin(network: Long, origin: Origin, allowTrial: Boolean): Attempt {
        if (this.network != network) {
            this.network = network
            generation++
            origins.clear()
        }
        val time = now()
        val peers = recentPeers(origin, time)
        val avoided = peers?.filterValues { it.retryAt != null }?.keys?.toSet().orEmpty()
        val trial = if (allowTrial && peers?.values?.none { it.trying } == true) {
            peers.entries.firstOrNull { (_, peer) -> peer.retryAt?.let { time >= it } == true }?.key
        } else null
        trial?.let {
            peers?.get(it)?.trying = true
            event("HLS peer_health=trial host=${origin.host} peer=$it")
        }
        return Attempt(generation, origin, avoided, trial)
    }

    @Synchronized
    fun finish(attempt: Attempt, currentNetwork: Long?, segment: String, peerIp: String,
               transportFailed: Boolean, bytes: Long, readNanos: Long) {
        if (attempt.generation != generation) return
        val time = now()
        val known = recentPeers(attempt.origin, time)
        val trial = attempt.trial?.let { known?.get(it) }
        if (trial != null) {
            trial.trying = false
            trial.retryAt = time + COOLDOWN_MS
        }
        if (network != currentNetwork || peerIp.isEmpty()) return
        val readMs = TimeUnit.NANOSECONDS.toMillis(readNanos)
        val rate = if (bytes >= MIN_SAMPLE_BYTES && readMs > 0) bytes * 1000 / readMs else 0
        if (!transportFailed && rate == 0L) return
        val peers = known ?: LinkedHashMap<String, Peer>(8, .75f, true).also {
            origins[attempt.origin] = it
            if (origins.size > MAX_ORIGINS) origins.remove(origins.keys.first())
        }
        val reference = peers.entries.asSequence().filter { (ip, value) ->
            ip != peerIp && value.retryAt == null
        }.maxOfOrNull { it.value.bytesPerSecond } ?: 0
        val peer = peers.getOrPut(peerIp) { Peer(time) }
        if (peers.size > MAX_PEERS) {
            val discard = peers.entries.firstOrNull { !it.value.trying && it.key != peerIp }
            if (discard != null) peers.remove(discard.key)
        }
        peer.seenAt = time
        val slow = rate > 0 && readMs >= SLOW_READ_MS && rate < reference / 3
        if (transportFailed || slow) {
            val repeated = peer.lastStrike != null && peer.lastStrike != segment &&
                time - peer.strikeAt <= STRIKE_WINDOW_MS
            if (peer.retryAt == null && repeated) {
                peer.retryAt = time + COOLDOWN_MS
                event("HLS peer_health=deprioritized host=${attempt.origin.host} peer=$peerIp " +
                    "reason=${if (transportFailed) "transport" else "slow_body"}")
            }
            peer.lastStrike = segment
            peer.strikeAt = time
        } else {
            peer.bytesPerSecond = if (peer.bytesPerSecond == 0L) rate else (peer.bytesPerSecond + rate) / 2
            peer.lastStrike = null
            if (attempt.trial == peerIp && peer.retryAt != null) {
                peer.retryAt = null
                event("HLS peer_health=recovered host=${attempt.origin.host} peer=$peerIp")
            }
        }
    }

    private fun recentPeers(origin: Origin, time: Long): LinkedHashMap<String, Peer>? {
        val peers = origins[origin] ?: return null
        peers.entries.removeAll { !it.value.trying && time - it.value.seenAt >= EXPIRY_MS }
        if (peers.isEmpty()) {
            origins.remove(origin)
            return null
        }
        return peers
    }

    companion object {
        private const val MAX_ORIGINS = 32
        private const val MAX_PEERS = 8
        private const val COOLDOWN_MS = 60_000L
        private const val STRIKE_WINDOW_MS = 120_000L
        private const val EXPIRY_MS = 600_000L
        private const val SLOW_READ_MS = 3_000L
        private const val MIN_SAMPLE_BYTES = 256 * 1024L
        val shared = HlsPeerHealth()
    }
}
