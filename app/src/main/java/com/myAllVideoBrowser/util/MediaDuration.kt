package com.myAllVideoBrowser.util

import java.util.Locale

object MediaDuration {
    fun format(milliseconds: Long): String {
        if (milliseconds <= 0) return ""
        val seconds = milliseconds / 1000
        return if (seconds < 3600) String.format(Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60)
        else String.format(Locale.ROOT, "%02d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
    }
}
