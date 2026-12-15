package com.myAllVideoBrowser.util

import java.io.File
import java.util.UUID

/** Owns only the temporary copies our legacy yt-dlp path creates. */
internal class YtDlpCookieCache(private val root: File) {
    private val active = mutableSetOf<File>()
    private val workDirectoryName = Regex("cookie-[0-9a-f-]{36}")

    @Synchronized
    fun create(fileName: String): File {
        require(fileName == "cookies.txt" || fileName == "cookies.db")
        check(root.isDirectory || root.mkdirs()) { "无法创建解析缓存目录" }
        val directory = File(root, "cookie-${UUID.randomUUID()}")
        check(directory.mkdir()) { "无法创建解析临时目录" }
        active += directory
        return File(directory, fileName)
    }

    @Synchronized
    fun release(file: File?) {
        val directory = file?.parentFile ?: return
        if (active.remove(directory)) {
            runCatching { CacheFileSafety.removeChecked(root, directory) }
                .onFailure { AppLogger.d("解析临时副本等待清理") }
        }
    }

    @Synchronized
    fun sizeBytes(): Long = directories().sumOf { CacheFileSafety.bytes(root, it) }

    @Synchronized
    fun cleanExpired(now: Long = System.currentTimeMillis()) {
        for (directory in directories()) {
            if (CacheFileSafety.orphan(directory in active, false, directory.lastModified(), now)) {
                CacheFileSafety.removeChecked(root, directory)
            }
        }
    }

    private fun directories() = root.listFiles().orEmpty().filter {
        it.isDirectory && workDirectoryName.matches(it.name) && CacheFileSafety.inside(root, it)
    }

    companion object {
        val current by lazy {
            YtDlpCookieCache(File(ContextUtils.getApplicationContext().cacheDir, "yt_dlp_cookies"))
        }
    }
}
