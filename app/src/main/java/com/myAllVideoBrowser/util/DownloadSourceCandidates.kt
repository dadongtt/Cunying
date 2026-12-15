package com.myAllVideoBrowser.util

import com.google.gson.Gson
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Only proven media origins, scoped to the manifest provider. Never stores signed URLs. */
class DownloadSourceCandidates(private val file: File) {
    data class Entry(val scope: String, val origin: String, val successes: Long, val lastSuccess: Long)
    private var entries: List<Entry>? = null
    private var generation = 0L
    private fun load(): List<Entry> = entries ?: runCatching {
        Gson().fromJson(file.readText(), Array<Entry>::class.java)?.toList().orEmpty()
            .filter { it.scope.toHttpUrlOrNull() != null && it.origin.toHttpUrlOrNull() != null }
    }.getOrDefault(emptyList()).also { entries = it }
    @Synchronized fun generation() = generation
    @Synchronized fun sizeBytes() = file.length()
    @Synchronized fun count() = load().size
    @Synchronized fun alternatives(manifest: String, resource: String): List<String> {
        val scope = origin(manifest) ?: return emptyList()
        val original = resource.toHttpUrlOrNull() ?: return emptyList()
        return load().filter { it.scope == scope && it.origin != origin(resource) }
            .sortedWith(compareByDescending<Entry> { it.lastSuccess }.thenByDescending { it.successes })
            .mapNotNull { entry ->
                val endpoint = entry.origin.toHttpUrlOrNull() ?: return@mapNotNull null
                if (original.isHttps && !endpoint.isHttps) return@mapNotNull null
                original.newBuilder().scheme(endpoint.scheme).host(endpoint.host).port(endpoint.port).build().toString()
            }
    }
    @Synchronized fun succeeded(manifest: String, resource: String, expectedGeneration: Long) {
        if (expectedGeneration != generation) return
        val scope = origin(manifest) ?: return
        val host = origin(resource) ?: return
        val old = load().firstOrNull { it.scope == scope && it.origin == host }
        // Persist once per successful origin per run, not once per segment.
        val next = load().filterNot { it.scope == scope && it.origin == host } +
            Entry(scope, host, (old?.successes ?: 0) + 1, System.currentTimeMillis())
        save(next)
    }
    private fun save(next: List<Entry>) {
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, file.name + ".new")
        temp.writeText(Gson().toJson(next))
        Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        entries = next
    }
    @Synchronized fun clear() {
        check(!file.exists() || file.delete()) { "下载源候选记录未清除" }
        val temp = File(file.parentFile, file.name + ".new")
        check(!temp.exists() || temp.delete()) { "候选记录临时文件未清除" }
        generation++
        entries = emptyList()
    }
    companion object {
        internal fun origin(url: String): String? = url.toHttpUrlOrNull()?.let {
            it.newBuilder().encodedPath("/").query(null).fragment(null).username("").password("").build().toString()
        }
        val current: DownloadSourceCandidates by lazy {
            DownloadSourceCandidates(File(ContextUtils.getApplicationContext().filesDir, "download_sources/candidates.json"))
        }
    }
}
