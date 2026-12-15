package com.myAllVideoBrowser.util

import android.content.Context
import androidx.work.WorkManager
import com.myAllVideoBrowser.data.local.VideoMetadataManager
import com.myAllVideoBrowser.data.local.room.entity.ProgressInfo
import com.myAllVideoBrowser.util.downloaders.SystemDownloadManager
import com.myAllVideoBrowser.util.downloaders.generic_downloader.models.VideoTaskState
import com.myAllVideoBrowser.util.downloaders.super_x_downloader.SegmentTaskLocks
import kotlinx.coroutines.CancellationException
import java.io.File

/** Only named, reproducible caches are disposable. Download metadata protects unfinished tasks. */
object AppCacheCleaner {
    const val WEB_CACHE = "网页缓存"
    const val THUMBNAIL_CACHE = "缩略图缓存"
    const val CLEANABLE_DOWNLOADS = "可清理的下载残留（估算）"
    const val DIAGNOSTIC_LOGS = "诊断日志（最多 10 MB／7 天）"
    const val DOWNLOAD_SOURCES = "下载源候选记录（不自动清理）"

    private fun roots(context: Context) = (listOf(context.cacheDir) + context.externalCacheDirs.filterNotNull())
        .map { it.canonicalFile }.distinct()
    fun temporaryRoots(context: Context) = roots(context).map { FileUtil.downloadTemporaryRoot(it) }
    private fun size(file: File): Long = file.listFiles().orEmpty().sumOf { CacheFileSafety.bytes(file, it) }
    fun statistics(context: Context, retainedTasks: Set<String>? = null): Map<String, Long> {
        val caches = roots(context)
        val webRoots = listOf(File(context.applicationInfo.dataDir, "app_webview").canonicalFile) +
            caches.map { File(it, "WebView") }
        val webCaches = listOf("Default/HTTP Cache", "Default/Cache", "Default/Code Cache", "Default/GPUCache", "GPUCache")
        return linkedMapOf(
            WEB_CACHE to webRoots.sumOf { web -> webCaches.sumOf { CacheFileSafety.bytes(web, File(web, it)) } },
            THUMBNAIL_CACHE to caches.sumOf { CacheFileSafety.bytes(it, File(it, "image_manager_disk_cache")) }
        ).apply {
            if (retainedTasks == null) put("下载临时数据（含断点）", temporaryRoots(context).sumOf(::size))
            else putAll(downloadUsage(context, retainedTasks))
            put("解析临时文件", YtDlpCookieCache.current.sizeBytes())
            put(DIAGNOSTIC_LOGS, size(DiagnosticLog.directory().canonicalFile))
            put(DOWNLOAD_SOURCES, DownloadSourceCandidates.current.sizeBytes())
        }
    }
    fun retainedTaskIds(rows: List<ProgressInfo>): Set<String> = rows.asSequence().filter {
        it.downloadStatus != VideoTaskState.SUCCESS && it.downloadStatus != VideoTaskState.CANCELED
    }.map { it.id }.toSet()

    private fun completedTasks(context: Context) = context.getSharedPreferences("completed_temp_cleanup", 0)

    private fun hasTaskReferences(roots: List<File>, id: String, retainedTasks: Set<String>): Boolean =
        id in retainedTasks || VideoMetadataManager.hasStoredVideoInfo(id) || roots.any {
            File(it, id + SystemDownloadManager.DOWNLOADING_EXT).exists() ||
                File(it, id + SystemDownloadManager.PENDING_EXT).exists()
        }

    private fun hasUnfinishedWork(context: Context, id: String): Boolean =
        WorkManager.getInstance(context).getWorkInfosForUniqueWork(id).get().any { !it.state.isFinished }

    private fun downloadUsage(context: Context, retainedTasks: Set<String>): Map<String, Long> {
        val roots = temporaryRoots(context)
        val completed = completedTasks(context).all.keys
        val now = System.currentTimeMillis()
        var protectedBytes = 0L
        var cleanableBytes = 0L
        var otherBytes = 0L
        for (root in roots) {
            for (entry in root.listFiles().orEmpty()) {
                val bytes = CacheFileSafety.bytes(root, entry)
                if (bytes == 0L) continue
                when {
                    !entry.isDirectory -> otherBytes += bytes
                    hasTaskReferences(roots, entry.name, retainedTasks) -> protectedBytes += bytes
                    (entry.name in completed || CacheFileSafety.orphan(false, false, entry.lastModified(), now)) &&
                        runCatching { !hasUnfinishedWork(context, entry.name) }.getOrDefault(false) -> cleanableBytes += bytes
                    else -> otherBytes += bytes
                }
            }
        }
        return linkedMapOf(
            CLEANABLE_DOWNLOADS to cleanableBytes,
            "受保护的下载数据（含断点）" to protectedBytes
        ).apply { if (otherBytes > 0) put("暂留的下载临时数据", otherBytes) }
    }

    /** Reuse the successful-task ledger, never infer completion from a directory name. */
    suspend fun cleanCompleted(context: Context, retainedTasks: Set<String>): Boolean {
        val prefs = completedTasks(context)
        val roots = temporaryRoots(context)
        var allClean = true
        for (id in prefs.all.keys) {
            val result = runCatching {
                if (hasTaskReferences(roots, id, retainedTasks) || hasUnfinishedWork(context, id))
                    return@runCatching false
                for (root in roots) {
                    val directory = File(root, id)
                    SegmentTaskLocks.withTask(directory.absolutePath) {
                        check(!hasTaskReferences(roots, id, retainedTasks)) {
                            "任务仍占用临时目录"
                        }
                        if (directory.exists()) CacheFileSafety.removeChecked(root, directory)
                    }
                }
                check(prefs.edit().remove(id).commit())
                AppLogger.download("task=$id stage=completed_cleanup complete")
                true
            }
            val error = result.exceptionOrNull()
            if (error is CancellationException) throw error
            if (result.getOrDefault(false) != true) {
                allClean = false
                AppLogger.download("task=$id stage=completed_cleanup pending reason=${error?.message ?: "worker_active"}")
            }
        }
        return allClean
    }

    fun cleanOrphanHeaders(context: Context, retainedTasks: Set<String>) {
        val headers = context.getSharedPreferences("custom_downloader", 0)
        val roots = temporaryRoots(context)
        for (id in headers.all.keys) {
            if (!hasTaskReferences(roots, id, retainedTasks) && !hasUnfinishedWork(context, id)) {
                check(headers.edit().remove(id).commit()) { "旧请求信息未清理：$id" }
            }
        }
    }

    private fun canCleanOrphan(roots: List<File>, task: File, retainedTasks: Set<String>, now: Long): Boolean =
        CacheFileSafety.orphan(hasTaskReferences(roots, task.name, retainedTasks), false, task.lastModified(), now)

    suspend fun cleanOrphans(context: Context, retainedTasks: Set<String>, now: Long = System.currentTimeMillis()) {
        val roots = temporaryRoots(context)
        for (root in roots) {
            for (task in root.listFiles().orEmpty()) {
                if (!task.isDirectory || !CacheFileSafety.inside(root, task) ||
                    !canCleanOrphan(roots, task, retainedTasks, now)) continue
                SegmentTaskLocks.withTask(task.absolutePath) {
                    if (!hasUnfinishedWork(context, task.name) && canCleanOrphan(roots, task, retainedTasks, now)) {
                        val bytes = CacheFileSafety.removeChecked(root, task)
                        AppLogger.download("task=${task.name} stage=orphan_cleanup complete bytes=$bytes")
                    }
                }
            }
        }
    }
}
