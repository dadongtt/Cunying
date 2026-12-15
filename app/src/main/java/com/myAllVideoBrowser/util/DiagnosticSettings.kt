package com.myAllVideoBrowser.util

import android.content.Context
import androidx.core.content.edit

/** One cached policy for collection, disk output and application Logcat messages. */
object DiagnosticSettings {
    enum class Mode(val title: String) { OFF("关闭"), BASIC("基础"), DETAILED("详细排查") }
    // Keep the current investigation enabled until the user makes a choice.
    @Volatile var mode = Mode.DETAILED; private set
    val enabled get() = mode != Mode.OFF
    val detailed get() = mode == Mode.DETAILED
    internal fun recordsDetection(state: String) = enabled && (detailed || state == "ERROR" || state == "FAILED")
    fun load(context: Context) {
        mode = parse(context.getSharedPreferences("diagnostic_settings", 0).getString("mode", null))
    }
    fun set(context: Context, value: Mode) {
        context.getSharedPreferences("diagnostic_settings", 0).edit { putString("mode", value.name) }
        mode = value
    }
    internal fun parse(value: String?) = Mode.entries.firstOrNull { it.name == value } ?: Mode.DETAILED
}
