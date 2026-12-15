package com.myAllVideoBrowser.ui.component

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import android.util.LruCache
import android.view.PixelCopy
import android.view.View
import android.view.Window
import kotlin.math.roundToInt

/** Ephemeral, bounded thumbnails. Never loads pages, polls, or writes browser content to disk. */
class TabPreviewCache {
    private data class Preview(val url: String?, val bitmap: Bitmap)
    private val images = object : LruCache<String, Preview>(4 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Preview) = value.bitmap.allocationByteCount
    }
    private var copyInProgress = false
    private var lastRequestAt = -1_000L

    fun get(id: String, url: String?): Bitmap? = images.get(id)?.takeIf { it.url == url }?.bitmap

    fun put(id: String, url: String?, bitmap: Bitmap) {
        images.put(id, Preview(url, bitmap))
    }

    fun capture(window: Window, view: View, onCopied: (Bitmap) -> Unit) {
        val now = SystemClock.uptimeMillis()
        if (copyInProgress || now - lastRequestAt < 1_000L) return
        if (!view.isAttachedToWindow || !view.isShown || !view.isHardwareAccelerated ||
            view.windowVisibility != View.VISIBLE || view.rootView !== window.peekDecorView()
        ) return
        val handler = view.handler ?: return
        val bounds = Rect()
        if (!view.getGlobalVisibleRect(bounds) || bounds.isEmpty) return
        val decorLocation = IntArray(2)
        view.rootView.getLocationInWindow(decorLocation)
        bounds.offset(decorLocation[0], decorLocation[1])
        val scale = minOf(1f, 240f / bounds.width(), 360f / bounds.height())
        val width = (bounds.width() * scale).roundToInt().coerceAtLeast(1)
        val height = (bounds.height() * scale).roundToInt().coerceAtLeast(1)

        lastRequestAt = now
        copyInProgress = true
        try {
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            PixelCopy.request(window, bounds, bitmap, { result ->
                copyInProgress = false
                if (result == PixelCopy.SUCCESS) onCopied(bitmap)
            }, handler)
        } catch (_: IllegalArgumentException) {
            // The platform can release the window surface before the copy starts.
            copyInProgress = false
        }
    }

    fun retain(ids: Set<String>) { images.snapshot().keys.filterNot(ids::contains).forEach(images::remove) }
    fun clear() = images.evictAll()
}
