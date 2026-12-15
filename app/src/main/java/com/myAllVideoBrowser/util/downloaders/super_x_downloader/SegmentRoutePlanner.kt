package com.myAllVideoBrowser.util.downloaders.super_x_downloader

import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.OkHttpClient
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** Retry the same resource through another DNS answer without changing its URL, Host or TLS name. */
class SegmentRoutePlanner {
    private val sequence = AtomicLong()
    private val failures = ConcurrentHashMap<String, ConcurrentHashMap<String, Long>>()
    private data class RankedClient(val generation: Long, val avoided: Set<String>, val client: OkHttpClient)
    private val rankedClients = LinkedHashMap<HlsPeerHealth.Origin, RankedClient>(8, .75f, true)

    @Synchronized
    internal fun normalClient(base: OkHttpClient, attempt: HlsPeerHealth.Attempt): OkHttpClient {
        if (attempt.trial != null) return rankedClient(base, attempt)
        val old = rankedClients[attempt.origin]
        if (attempt.avoided.isEmpty()) {
            rankedClients.remove(attempt.origin)?.client?.connectionPool?.evictAll()
            return base
        }
        if (old?.generation == attempt.generation && old.avoided == attempt.avoided) return old.client
        old?.client?.connectionPool?.evictAll()
        val client = rankedClient(base, attempt)
        rankedClients[attempt.origin] = RankedClient(attempt.generation, attempt.avoided, client)
        if (rankedClients.size > 8)
            rankedClients.remove(rankedClients.keys.first())?.client?.connectionPool?.evictAll()
        return client
    }

    private fun rankedClient(base: OkHttpClient, attempt: HlsPeerHealth.Attempt): OkHttpClient =
        base.newBuilder().dns(attempt.dns(base.dns))
            .connectionPool(ConnectionPool(4, 30, java.util.concurrent.TimeUnit.SECONDS)).build()

    @Synchronized
    internal fun closeRankedClients() {
        rankedClients.values.forEach { it.client.connectionPool.evictAll() }
        rankedClients.clear()
    }

    fun failed(resource: String, peer: String) {
        if (peer.isNotBlank()) failures.computeIfAbsent(resource) { ConcurrentHashMap() }[peer] = sequence.incrementAndGet()
    }

    fun dns(delegate: Dns, resource: String): Dns = Dns { host ->
        val addresses = delegate.lookup(host)
        val failed = failures[resource]
        // Keep all current DNS answers: unused peers first, then least recently failed peers.
        addresses.sortedBy { failed?.get(it.hostAddress.orEmpty()) ?: Long.MIN_VALUE }
    }
}
