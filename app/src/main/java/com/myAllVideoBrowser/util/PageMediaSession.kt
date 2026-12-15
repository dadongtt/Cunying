package com.myAllVideoBrowser.util

import com.myAllVideoBrowser.data.local.room.entity.VideoInfo

/** Network probes may finish before the DOM describes alternate encodings. */
class PageMediaSession {
    @Volatile var generation = 0L
        private set
    var catalog = PageMediaCatalog()
        private set
    private var ready = true
    private val candidates = linkedMapOf<String, VideoInfo>()

    fun start(waitForCatalog: Boolean, catalog: PageMediaCatalog = PageMediaCatalog(),
        videos: List<VideoInfo> = emptyList()) {
        generation++
        this.catalog = catalog
        ready = !waitForCatalog
        candidates.clear()
        videos.forEach { candidates[it.id] = it }
    }

    fun offer(video: VideoInfo, generation: Long = this.generation): List<VideoInfo>? {
        if (generation != this.generation || !VideoProbeFallback.usable(video)) return null
        candidates[video.id] = video
        return if (ready) catalog.select(candidates.values.toList()) else null
    }

    fun update(catalog: PageMediaCatalog, generation: Long): List<VideoInfo>? {
        if (generation != this.generation) return null
        this.catalog = catalog
        ready = true
        return catalog.select(candidates.values.toList())
    }
}
