package com.myAllVideoBrowser.util

import com.myAllVideoBrowser.data.local.room.entity.VideoInfo
import java.util.concurrent.CancellationException

/** A metadata wrapper without formats is not a successful detection. */
object VideoProbeFallback {
    fun usable(info: VideoInfo?): Boolean = info != null && info.id.isNotBlank() &&
        info.formats.allFormats().isNotEmpty()

    fun resolve(primary: () -> VideoInfo?, secondary: () -> VideoInfo?,
        isCancelled: () -> Boolean = { false }): VideoInfo? {
        if (isCancelled()) return null
        val first = attempt(primary)
        if (usable(first)) return first
        if (isCancelled() || Thread.currentThread().isInterrupted) return null
        return attempt(secondary)?.takeIf(::usable)
    }

    private fun attempt(probe: () -> VideoInfo?): VideoInfo? = try { probe() }
    catch (canceled: CancellationException) { throw canceled }
    catch (_: Exception) { null }
}
