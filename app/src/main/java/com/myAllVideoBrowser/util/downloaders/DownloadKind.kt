package com.myAllVideoBrowser.util.downloaders

import com.myAllVideoBrowser.data.local.room.entity.VideoInfo
import java.util.Locale

enum class DownloadKind(val key: String, val label: String) {
    VIDEO("video", "视频"), IMAGE("image", "图片"), AUDIO("audio", "音频"), OTHER("other", "其它");

    companion object {
        private val videoExtensions = setOf("mp4", "m4v", "mkv", "webm", "avi", "mov", "ts", "flv", "3gp", "m3u8", "mpd")
        private val imageExtensions = setOf("jpg", "jpeg", "png", "gif", "webp", "avif", "heif", "heic", "bmp", "svg")
        private val audioExtensions = setOf("mp3", "m4a", "aac", "wav", "flac", "ogg", "opus", "wma", "aiff", "amr")

        fun fromFile(name: String, mime: String = ""): DownloadKind {
            val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
            val type = mime.substringBefore(';').lowercase(Locale.ROOT)
            return when {
                type.startsWith("video/") -> VIDEO
                type.startsWith("image/") -> IMAGE
                type.startsWith("audio/") -> AUDIO
                extension in videoExtensions -> VIDEO
                extension in imageExtensions -> IMAGE
                extension in audioExtensions -> AUDIO
                else -> OTHER
            }
        }

        fun of(info: VideoInfo): DownloadKind {
            if (info.isAudioOnlyExtract) return AUDIO
            val kind = fromFile("file.${info.ext}")
            return if (kind == OTHER && !info.isRegularDownload) VIDEO else kind
        }
    }
}
