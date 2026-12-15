package com.myAllVideoBrowser.util

import android.content.Context
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import java.io.File
import java.util.concurrent.locks.ReentrantReadWriteLock
import java.util.zip.ZipFile
import kotlin.concurrent.read
import kotlin.concurrent.write

/** A hot update must never rewrite the Python zipapp while an extractor is importing it. */
object YtDlpEngine {
    private val access = ReentrantReadWriteLock(true)
    @Volatile private var initialized = false

    fun initialize(context: Context) {
        if (initialized) return
        access.write {
            if (initialized) return@write
            val archive=File(context.noBackupFilesDir,"youtubedl-android/yt-dlp/yt-dlp")
            if (archive.isFile && runCatching {
                ZipFile(archive).use { zip ->
                    val entry=zip.getEntry("yt_dlp/__init__.py") ?: error("Incomplete yt-dlp archive")
                    zip.getInputStream(entry).use { it.readBytes() }
                }
            }.isFailure) {
                if (!archive.delete()) error("Cannot replace damaged yt-dlp archive")
            }
            YoutubeDL.getInstance().init(context.applicationContext)
            FFmpeg.getInstance().init(context.applicationContext)
            initialized=true
        }
    }

    fun <T> use(context: Context, block: () -> T): T {
        initialize(context)
        return access.read(block)
    }

    fun <T> updateIfIdle(context: Context, block: () -> T): T? {
        initialize(context)
        val write=access.writeLock()
        if (!write.tryLock()) return null
        return try { block() } finally { write.unlock() }
    }
}
