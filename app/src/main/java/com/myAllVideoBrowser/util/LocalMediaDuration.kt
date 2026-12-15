package com.myAllVideoBrowser.util

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri

/** Called by the library loader on its IO dispatcher, never while binding a row. */
object LocalMediaDuration {
    private val cache = object : LinkedHashMap<String, Long>(64, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?) = size > 256
    }

    @Synchronized fun read(context: Context, uri: Uri, size: Long, revision: Long): Long {
        val key = "$uri|$size|$revision"
        cache[key]?.let { return it }
        val duration = runCatching {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, uri)
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            } finally { retriever.release() }
        }.getOrDefault(0L)
        if (duration > 0) cache[key] = duration
        return duration
    }
}
