package com.myAllVideoBrowser.util

import android.content.Context
import android.net.Uri
import androidx.core.content.edit
import com.google.gson.Gson
import com.myAllVideoBrowser.data.local.room.entity.VideoInfo
import java.io.File
import java.security.MessageDigest

/** Metadata for files we saved; existence is always checked before blocking a new download. */
object MediaLibrary {
    data class Entry(
        var name: String = "", var uri: String = "", var downloadedAt: Long = 0,
        var publishedAt: String = "", var originalUrl: String = "",
        var identities: Set<String> = emptySet(),
        var sizeBytes: Long = -1, var modifiedAt: Long = 0, var durationMillis: Long = 0,
        var batchOrder: Int = 0,
        var metadataChecked: Boolean = false,
        var mimeType: String = "", var downloadUrl: String = "", var taskId: String = "",
    )
    private const val PAGE_DATE_PREFIX = "page:"
    private const val DAY_MILLIS = 24 * 60 * 60 * 1000L
    private val gson = Gson()
    private var cachedEntries: LinkedHashMap<String, Entry>? = null
    private val mutableChanges = kotlinx.coroutines.flow.MutableStateFlow(0L)
    val changes: kotlinx.coroutines.flow.StateFlow<Long> = mutableChanges
    private val listingChecks = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, Boolean>>()
    private fun prefs() = ContextUtils.getApplicationContext().getSharedPreferences("saved_media_library", 0)
    private fun key(uri: String) = MessageDigest.getInstance("SHA-256").digest(uri.toByteArray())
        .joinToString("") { "%02x".format(it) }

    @Synchronized private fun index(): LinkedHashMap<String, Entry> {
        cachedEntries?.let { return it }
        return linkedMapOf<String, Entry>().apply {
            prefs().all.filterKeys { !it.startsWith(PAGE_DATE_PREFIX) }.values.forEach { value ->
                runCatching { gson.fromJson(value as String, Entry::class.java) }.getOrNull()?.let { put(it.uri, it) }
            }
        }.also { cachedEntries = it }
    }
    @Synchronized fun entries(): List<Entry> = index().values.map { it.copy() }
    private fun changed() { mutableChanges.value += 1 }
    @Synchronized fun save(entry: Entry) {
        prefs().edit { putString(key(entry.uri), gson.toJson(entry)) }
        index()[entry.uri] = entry.copy()
        listingChecks.remove(entry.uri)
        changed()
    }
    @Synchronized fun find(uri: Uri): Entry? = index()[uri.toString()]?.copy()
    @Synchronized fun findTask(id: String): Entry? =
        id.takeIf(String::isNotBlank)?.let { task -> index().values.firstOrNull { it.taskId == task }?.copy() }
    @Synchronized fun remove(uri: Uri) {
        index().remove(uri.toString())
        prefs().edit { remove(key(uri.toString())) }
        listingChecks.remove(uri.toString()); changed()
    }
    @Synchronized fun updateFacts(uri: Uri, size: Long, modified: Long, duration: Long) {
        val current = index()[uri.toString()] ?: return
        save(current.copy(sizeBytes = size, modifiedAt = modified, durationMillis = duration, metadataChecked = true))
    }
    @Synchronized fun reconcile(discovered: List<Entry>, missing: Set<String>, scanned: List<Entry>) {
        val entries = index()
        val previous = scanned.associateBy(Entry::uri)
        fun sameFile(old: Entry?, before: Entry?): Boolean = old != null && before != null &&
            old.downloadedAt == before.downloadedAt && old.taskId == before.taskId
        var any = false
        prefs().edit {
            missing.forEach { uri ->
                if (sameFile(entries[uri], previous[uri])) { entries.remove(uri); remove(key(uri)); any = true }
            }
            discovered.forEach { file ->
                val old = entries[file.uri] ?: return@forEach
                if (!sameFile(old, previous[file.uri])) return@forEach
                val next = old.copy(name = file.name, sizeBytes = file.sizeBytes, modifiedAt = file.modifiedAt,
                    durationMillis = if (old.sizeBytes == file.sizeBytes && old.modifiedAt == file.modifiedAt) old.durationMillis else 0,
                    metadataChecked = old.metadataChecked && old.sizeBytes == file.sizeBytes && old.modifiedAt == file.modifiedAt)
                if (old != next) { entries[file.uri] = next; putString(key(file.uri), gson.toJson(next)); any = true }
            }
        }
        if (any) changed()
    }
    fun byName(name: String): Entry? = entries().filter { it.name == name }.maxByOrNull { it.downloadedAt }
    fun register(name: String, uri: Uri, mime: String = "", taskId: String = "") {
        val file = uri.path?.takeIf { uri.scheme == "file" }?.let(::File)
        val size = file?.length() ?: runCatching {
            ContextUtils.getApplicationContext().contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize }
        }.getOrNull() ?: -1
        val entry = Entry(name, uri.toString(), System.currentTimeMillis(), mimeType = mime, taskId = taskId,
            sizeBytes = size, modifiedAt = file?.lastModified() ?: 0)
        if (taskId.isNotBlank()) {
            com.myAllVideoBrowser.data.local.VideoMetadataManager.getVideoInfo(taskId)?.let { withSource(entry, it) }
        }
        save(entry)
    }
    fun exists(context: Context, uri: Uri): Boolean = try {
        if (uri.scheme == "file") File(uri.path.orEmpty()).let { it.isFile && it.length() > 0 }
        else context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize != 0L } == true
    } catch (_: Exception) { false }
    fun existsForListing(context: Context, uri: Uri): Boolean {
        val now = System.currentTimeMillis()
        listingChecks[uri.toString()]?.let { if (now - it.first < 10000) return it.second }
        return exists(context, uri).also { listingChecks[uri.toString()] = now to it }
    }
    fun invalidate(uri: Uri) { listingChecks.remove(uri.toString()) }
    fun existingFor(info: VideoInfo, forListing: Boolean = false): Uri? {
        val keys = DownloadIdentity.keys(info)
        val manifestPaths = DownloadIdentity.manifestPaths(info)
        return entries().firstOrNull { entry ->
            val matches = entry.identities.any { it in keys } ||
                (DownloadIdentity.manifestPath(entry.downloadUrl) in manifestPaths &&
                    DownloadIdentity.matchesSavedManifest(entry.downloadUrl, entry.identities, keys, info.isAudioOnlyExtract))
            matches && Uri.parse(entry.uri).let { uri ->
                if (forListing) existsForListing(ContextUtils.getApplicationContext(), uri)
                else exists(ContextUtils.getApplicationContext(), uri)
            }
        }?.let { Uri.parse(it.uri) }
    }
    @Synchronized fun complete(info: VideoInfo) {
        val name = FileNameCleaner.cleanFileName(info.title) + "." + if (info.isAudioOnlyExtract) "mp3" else info.ext
        val entry = findTask(info.id) ?: byName(name)?.takeIf { it.taskId.isBlank() } ?: return
        val before = entry.copy()
        withSource(entry, info)
        if (before != entry) save(entry)
    }

    private fun withSource(entry: Entry, info: VideoInfo) {
        entry.taskId = info.id
        val format = info.formats.allFormats().singleOrNull()
        entry.downloadUrl = format?.manifestUrl?.takeIf(DownloadSource::isManifest)
            ?: format?.url?.takeIf { it.startsWith("http") } ?: info.firstUrlToString
        entry.originalUrl = SourcePages.page(info)
        entry.publishedAt = pageDate(entry.originalUrl)
        entry.identities = DownloadIdentity.keys(info).toSet()
        val stamp = DownloadTimes.get(info.id)
        if (stamp.time > 0) { entry.downloadedAt = stamp.time; entry.batchOrder = stamp.order }
    }
    private fun pageUrl(url: String) = url.substringBefore('#').trimEnd('/')
    fun pageDate(url: String): String {
        val store = prefs()
        return (store.getString(PAGE_DATE_PREFIX + pageUrl(url), null)
            ?: store.getString(PAGE_DATE_PREFIX + url, null)).orEmpty().substringAfter('\n')
    }

    @Synchronized fun savePageDate(url: String, date: String) {
        if (date.isBlank()) return
        val target = pageUrl(url)
        val store = prefs()
        val pageKey = PAGE_DATE_PREFIX + target
        val previous = store.getString(pageKey, "").orEmpty()
        val now = System.currentTimeMillis()
        val timestamp = previous.substringBefore('\n').toLongOrNull()
        val updatePageCache = previous.substringAfter('\n') != date ||
            timestamp == null || now - timestamp >= DAY_MILLIS
        val updates = index().values.filter {
            it.originalUrl.isNotBlank() && pageUrl(it.originalUrl) == target && it.publishedAt != date
        }.map { it.copy(publishedAt = date) }
        if (!updatePageCache && updates.isEmpty()) return
        store.edit {
            if (updatePageCache) putString(pageKey, "$now\n$date")
            updates.forEach { putString(key(it.uri), gson.toJson(it)) }
        }
        if (updates.isNotEmpty()) {
            updates.forEach { index()[it.uri] = it }
            changed()
        }
    }

    @Synchronized fun prunePageDates(now: Long = System.currentTimeMillis()) {
        val store = prefs()
        val cutoff = now - 7 * DAY_MILLIS
        store.edit {
            for ((key, value) in store.all) {
                if (!key.startsWith(PAGE_DATE_PREFIX) || value !is String) continue
                val timestamp = value.substringBefore('\n').toLongOrNull()
                if (timestamp == null) putString(key, "$now\n$value")
                else if (timestamp < cutoff) remove(key)
            }
        }
    }

    @Synchronized fun clearPageDates() {
        val store = prefs()
        val keys = store.all.keys.filter { it.startsWith(PAGE_DATE_PREFIX) }
        if (keys.isEmpty()) return
        val editor = store.edit()
        keys.forEach(editor::remove)
        check(editor.commit()) { "网页日期缓存未清理" }
    }
    @Synchronized fun renamed(oldUri: Uri, newUri: Uri, name: String) {
        invalidate(oldUri)
        if (oldUri == newUri) {
            find(oldUri)?.let { save(it.copy(name = name)) }
            return
        }
        find(oldUri)?.let { entry ->
            remove(oldUri)
            save(entry.copy(name = name, uri = newUri.toString()))
        }
    }
}
