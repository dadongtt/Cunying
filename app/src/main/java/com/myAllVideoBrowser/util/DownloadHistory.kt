package com.myAllVideoBrowser.util

import com.myAllVideoBrowser.data.local.room.entity.VideoInfo

/** Successful source identities survive task-metadata cleanup and app restarts. */
object DownloadHistory {
    fun contains(info: VideoInfo): Boolean = MediaLibrary.existingFor(info) != null

    fun record(info: VideoInfo) {
        MediaLibrary.complete(info)
    }
}
