package com.myAllVideoBrowser.util

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import com.google.gson.GsonBuilder
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

object DiagnosticBundle {
    internal fun processExitHistory(context: Context): Map<String, Any> {
        val exits = try {
            context.getSystemService(ActivityManager::class.java)
                ?.getHistoricalProcessExitReasons(context.packageName, 0, 12)
                ?.map { exit ->
                    mapOf(
                        "timestampMs" to exit.timestamp,
                        "process" to exit.processName,
                        "pid" to exit.pid,
                        "reason" to exitReasonName(exit.reason),
                        "reasonCode" to exit.reason,
                        "status" to exit.status,
                        "importance" to exit.importance,
                        "lastPssKb" to exit.pss.takeIf { it > 0 },
                        "lastRssKb" to exit.rss.takeIf { it > 0 },
                    )
                }
        } catch (_: RuntimeException) {
            null
        }
        return mapOf("status" to if (exits == null) "unavailable" else "ok", "records" to exits.orEmpty())
    }

    private fun exitReasonName(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF"
        ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
        ApplicationExitInfo.REASON_CRASH -> "CRASH"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
        ApplicationExitInfo.REASON_ANR -> "ANR"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "INITIALIZATION_FAILURE"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "PERMISSION_CHANGE"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE_USAGE"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
        ApplicationExitInfo.REASON_USER_STOPPED -> "USER_STOPPED"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "DEPENDENCY_DIED"
        ApplicationExitInfo.REASON_OTHER -> "OTHER"
        ApplicationExitInfo.REASON_FREEZER -> "FREEZER"
        ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE -> "PACKAGE_STATE_CHANGE"
        ApplicationExitInfo.REASON_PACKAGE_UPDATED -> "PACKAGE_UPDATED"
        else -> "UNKNOWN"
    }

    fun write(output: OutputStream, environment: Map<String, Any?>, tasks: List<Map<String, Any?>>, logs: String) {
        val json = GsonBuilder().setPrettyPrinting().create()
        ZipOutputStream(output).use { zip ->
            fun entry(name: String, text: String) {
                zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray(Charsets.UTF_8)); zip.closeEntry()
            }
            entry("说明.txt", "此包包含应用、设备、WebView 版本，下载设置、任务状态和当前保留的诊断日志。\n" +
                "environment.json 包含安卓可提供的近期进程退出记录，内存值是最近一次采样。\n" +
                "诊断保留网页和资源网址、跳转及签名参数，用于核对请求。Cookie、密码和认证头经过脱敏。\n" +
                "日志最多保留 10 MB／7 天，任一超限删除最旧记录。导出范围和丢弃记录数见日志开头。\n")
            entry("environment.json", json.toJson(environment))
            entry("tasks.json", json.toJson(tasks.take(200)))
            entry("logs/recent.log", logs.lineSequence()
                .joinToString("\n", transform = DiagnosticRedactor::redact))
        }
    }
}
