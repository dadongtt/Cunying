package com.myAllVideoBrowser.util

import kotlin.math.abs

/** Only a new downward gesture starting at the top can trigger a refresh on release. */
class PullRefreshGesture(private val slop: Float, private val triggerDistance: Float) {
    private var active = false
    private var startX = 0f
    private var startY = 0f
    var claimed = false
        private set
    var progress = 0f
        private set
    fun start(x: Float, y: Float, atTop: Boolean) {
        startX = x; startY = y; active = atTop; claimed = false; progress = 0f
    }
    fun move(x: Float, y: Float, atTop: Boolean, pointers: Int, targetAllowed: () -> Boolean): Boolean {
        if (!active) return false
        if (pointers != 1 || !atTop) { cancel(); return false }
        val dx = abs(x - startX); val dy = y - startY
        if (!claimed && (dy < -slop || dx > slop && dx > abs(dy))) { cancel(); return false }
        if (!claimed && dy > slop && dy > dx * 1.5f && targetAllowed()) claimed = true
        progress = (dy / triggerDistance).coerceIn(0f, 1f)
        return claimed
    }
    fun release(y: Float): Boolean {
        val refresh = active && claimed && y - startY >= triggerDistance
        cancel(); return refresh
    }
    fun cancel() { active = false; claimed = false; progress = 0f }
}
