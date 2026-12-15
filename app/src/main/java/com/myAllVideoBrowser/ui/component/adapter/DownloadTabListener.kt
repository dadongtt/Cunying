package com.myAllVideoBrowser.ui.component.adapter

import com.myAllVideoBrowser.data.local.room.entity.VideoInfo

interface DownloadTabListener {
    fun onPreviewVideo(videoInfo: VideoInfo, format: String, isForce: Boolean)
    fun onDownloadVideo(videoInfo: VideoInfo, format: String, videoTitle: String)
}
