package com.myAllVideoBrowser.util.downloaders

import android.content.Context
import androidx.core.content.edit
import com.myAllVideoBrowser.util.ContextUtils
import com.myAllVideoBrowser.util.SharedPrefHelper
import com.myAllVideoBrowser.util.downloaders.super_x_downloader.SegmentNetworkGate

/** Shared defaults and bounds for the settings, requests and diagnostic export. */
object DownloadTuning {
    internal const val INITIAL_SEGMENT_LIMIT_KEY = "INITIAL_SEGMENT_LIMIT"

    enum class Parameter(val title: String, val unit: String, val default: Int, val min: Int, val max: Int, val step: Int = 1) {
        GLOBAL("内置流媒体分段并发上限", "路", 16, 1, 16),
        HOST("同域名补下上限", "路", 4, 1, 16),
        IDLE("HLS 请求无数据超时", "秒", 8, 2, 60),
        CONNECT("分段连接超时", "秒", 20, 3, 120),
        READ("分段读取超时", "秒", 30, 5, 120),
        CALL("分段请求总超时", "秒", 120, 10, 600),
        PLAYLIST("M3U8 清单请求超时", "秒", 25, 5, 120),
        CANDIDATE_PROBE("候选下载源内容核验超时", "秒", 8, 3, 30),
        REGULAR_READ("常规下载读取超时", "秒", 45, 5, 180),
        RETRY_DELAY("快速重试间隔", "毫秒", 200, 0, 5000, 50),
        FAILURE_LIMIT("连续失败多少次后冷却", "次", 6, 1, 20),
        COOLDOWN("分段重试冷却", "秒", 1, 1, 60),
        REFRESH_AFTER("重试无有效进展后刷新清单", "秒", 5, 2, 60),
        REFRESH_INTERVAL("清单刷新最短间隔", "秒", 10, 5, 300),
    }

    class Snapshot(
        private val saved: Map<Parameter, Int> = emptyMap(),
        val automaticRefresh: Boolean = true,
        val avoidSlowHlsPeers: Boolean = true,
    ) {
        private fun value(p: Parameter): Int {
            val n = (saved[p] ?: p.default).coerceIn(p.min, p.max)
            return p.min + (n - p.min) / p.step * p.step
        }

        operator fun get(p: Parameter): Int = when (p) {
            Parameter.HOST -> value(p).coerceAtMost(value(Parameter.GLOBAL))
            Parameter.CALL -> maxOf(value(p), value(Parameter.IDLE), value(Parameter.CONNECT), value(Parameter.READ))
            Parameter.REFRESH_INTERVAL -> maxOf(value(p), value(Parameter.REFRESH_AFTER))
            Parameter.CANDIDATE_PROBE -> minOf(value(p), this[Parameter.PLAYLIST])
            else -> value(p)
        }

        fun minimum(p: Parameter): Int = when (p) {
            Parameter.CALL -> maxOf(p.min, this[Parameter.IDLE], this[Parameter.CONNECT], this[Parameter.READ])
            Parameter.REFRESH_INTERVAL -> maxOf(p.min, this[Parameter.REFRESH_AFTER])
            else -> p.min
        }

        fun maximum(p: Parameter): Int = when (p) {
            Parameter.HOST -> this[Parameter.GLOBAL]
            Parameter.CANDIDATE_PROBE -> minOf(p.max, this[Parameter.PLAYLIST])
            else -> p.max
        }
        fun segmentSlots(preferred: Int): Int = preferred.coerceIn(1, this[Parameter.GLOBAL])
        fun recoverySlots(preferred: Int): Int = minOf(segmentSlots(preferred), this[Parameter.HOST])
        fun diagnostic(): String = Parameter.entries.joinToString(" ") { "${it.name}=${this[it]}" } +
            " refresh=$automaticRefresh hlsRetry=whole_segment avoidSlowHlsPeers=$avoidSlowHlsPeers"
    }

    private fun prefs(context: Context) = context.getSharedPreferences("download_tuning", Context.MODE_PRIVATE)
    @Volatile private var cached: Snapshot? = null
    private val defaults = Snapshot()

    fun current(): Snapshot = cached ?: runCatching { read(ContextUtils.getApplicationContext()) }.getOrDefault(defaults)

    @Synchronized fun read(context: Context): Snapshot {
        val stored = prefs(context)
        if (!stored.contains("whole_segment_settings")) {
            stored.edit {
                if (!stored.contains(Parameter.FAILURE_LIMIT.name) && stored.contains("ATTEMPTS")) {
                    val old = runCatching { stored.getInt("ATTEMPTS", Parameter.FAILURE_LIMIT.default) }
                        .getOrDefault(Parameter.FAILURE_LIMIT.default)
                    putInt(Parameter.FAILURE_LIMIT.name, old.coerceIn(Parameter.FAILURE_LIMIT.min, Parameter.FAILURE_LIMIT.max))
                }
                remove("ATTEMPTS")
                remove("STALL_LIMIT")
                putBoolean("whole_segment_settings", true)
            }
        }
        val initialSegmentLimit = context.getSharedPreferences(SharedPrefHelper.PREF_KEY, Context.MODE_PRIVATE)
            .getInt(INITIAL_SEGMENT_LIMIT_KEY, Parameter.GLOBAL.default)
        return Snapshot(
            Parameter.entries.associateWith {
                val fallback = if (it == Parameter.GLOBAL) initialSegmentLimit else it.default
                runCatching { stored.getInt(it.name, fallback) }.getOrDefault(fallback)
            },
            runCatching { stored.getBoolean("refresh", true) }.getOrDefault(true),
            runCatching { stored.getBoolean("avoid_slow_hls_peers", true) }.getOrDefault(true),
        ).also { cached = it }
    }

    fun save(context: Context, p: Parameter, value: Int) {
        val current = read(context)
        val n = value.coerceIn(current.minimum(p), current.maximum(p))
        prefs(context).edit { putInt(p.name, n) }
        read(context)
        SegmentNetworkGate.shared.limitsChanged()
    }

    fun setRefresh(context: Context, enabled: Boolean) {
        prefs(context).edit { putBoolean("refresh", enabled) }
        read(context)
    }

    fun setAvoidSlowHlsPeers(context: Context, enabled: Boolean) {
        prefs(context).edit { putBoolean("avoid_slow_hls_peers", enabled) }
        read(context)
    }

    fun reset(context: Context) {
        prefs(context).edit { clear() }
        read(context)
        SegmentNetworkGate.shared.limitsChanged()
    }
}
