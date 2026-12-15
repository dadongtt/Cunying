package com.myAllVideoBrowser.data.repository

import androidx.annotation.VisibleForTesting
import com.myAllVideoBrowser.data.local.room.entity.VideoInfo
import com.myAllVideoBrowser.di.qualifier.RemoteData
import com.myAllVideoBrowser.util.VideoProbeFallback
import okhttp3.Request
import javax.inject.Inject
import javax.inject.Singleton

interface VideoRepository {
    fun getVideoInfoBySuperXDetector(
        url: Request,
        isM3u8: Boolean = false,
        isMpd: Boolean = false,
        isAudioCheck: Boolean
    ): VideoInfo?

    fun getVideoInfo(url: Request, isM3u8OrMpd: Boolean = false, isAudioCheck: Boolean): VideoInfo?

    fun saveVideoInfo(videoInfo: VideoInfo)
    fun invalidateResources(urls: Set<String>) {}
}

@Singleton
class VideoRepositoryImpl @Inject constructor(
    @param:RemoteData private val remoteDataSource: VideoRepository
) : VideoRepository {

    @VisibleForTesting
    internal var cachedVideos: MutableMap<String, VideoInfo> = boundedCache()
    internal var cachedVideosFfmpeg: MutableMap<String, VideoInfo> = boundedCache()
    private fun boundedCache(): MutableMap<String, VideoInfo> = java.util.Collections.synchronizedMap(
        object : LinkedHashMap<String, VideoInfo>(128, .75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, VideoInfo>?) = size > 128
        })

    override fun invalidateResources(urls: Set<String>) {
        val targets = urls.mapNotNull(com.myAllVideoBrowser.util.PageMediaCatalog::canonical).toSet()
        for (cache in listOf(cachedVideos, cachedVideosFfmpeg)) synchronized(cache) {
            cache.entries.removeAll { entry ->
                com.myAllVideoBrowser.util.PageMediaCatalog.canonical(entry.key) in targets ||
                    com.myAllVideoBrowser.util.DownloadRecovery.resources(entry.value).any { it in targets }
            }
        }
    }

    override fun getVideoInfoBySuperXDetector(
        url: Request,
        isM3u8: Boolean,
        isMpd: Boolean,
        isAudioCheck: Boolean
    ): VideoInfo? {
        cachedVideosFfmpeg[url.url.toString()]?.takeIf(VideoProbeFallback::usable)?.let { return it }

        return getAndCacheRemoteVideoFfmpeg(url, isM3u8, isMpd, isAudioCheck)
    }

    override fun getVideoInfo(
        url: Request,
        isM3u8OrMpd: Boolean,
        isAudioCheck: Boolean
    ): VideoInfo? {
        cachedVideos[url.url.toString()]?.takeIf(VideoProbeFallback::usable)?.let { return it }

        return getAndCacheRemoteVideo(url, isM3u8OrMpd, isAudioCheck)
    }

    override fun saveVideoInfo(videoInfo: VideoInfo) {
        cachedVideos[videoInfo.originalUrl] = videoInfo
    }

    private fun getAndCacheRemoteVideoFfmpeg(
        url: Request,
        isM3u8: Boolean,
        isMpd: Boolean,
        isAudioCheck: Boolean
    ): VideoInfo? {
        val videoInfo = remoteDataSource.getVideoInfoBySuperXDetector(url, isM3u8, isMpd, isAudioCheck)
            ?.takeIf(VideoProbeFallback::usable) ?: return null
        videoInfo.originalUrl = url.url.toString()
        cachedVideosFfmpeg[videoInfo.originalUrl] = videoInfo
        return videoInfo
    }

    private fun getAndCacheRemoteVideo(
        url: Request,
        isM3u8OrMpd: Boolean,
        isAudioCheck: Boolean
    ): VideoInfo? {
        val videoInfo = remoteDataSource.getVideoInfo(url, isM3u8OrMpd, isAudioCheck)
            ?.takeIf(VideoProbeFallback::usable) ?: return null
        videoInfo.originalUrl = url.url.toString()
        cachedVideos[videoInfo.originalUrl] = videoInfo
        return videoInfo
    }
}
