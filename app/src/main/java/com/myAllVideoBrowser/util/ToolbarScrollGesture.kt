package com.myAllVideoBrowser.util

import kotlin.math.abs

/** Do not replay accumulated reverse movement when the toolbar changes direction. */
class ToolbarScrollGesture(private val reverseThreshold: Float) {
    private var direction = 0
    private var reverse = 0f
    fun reset() { direction = 0; reverse = 0f }
    fun filter(delta: Int): Int {
        if (delta == 0) return 0
        val next = if (delta > 0) 1 else -1
        if (direction == 0 || next == direction) { direction = next; reverse = 0f; return delta }
        reverse += abs(delta)
        if (reverse < reverseThreshold) return 0
        direction = next; reverse = 0f
        return delta
    }
}

/** WebView gets only the finger distance not already consumed by its parent toolbar. */
class FingerScrollCoordinates {
    private var screenY = 0f
    var localY = 0f
        private set
    fun begin(screen: Float, local: Float) { screenY = screen; localY = local }
    fun delta(screen: Float) = (screenY - screen).toInt()
    fun move(screen: Float, consumed: Int): Float {
        localY -= screenY - screen - consumed
        screenY = screen
        return localY
    }
}
