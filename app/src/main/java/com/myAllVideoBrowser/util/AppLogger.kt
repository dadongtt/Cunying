package com.myAllVideoBrowser.util

import android.util.Log
import com.myAllVideoBrowser.BuildConfig
import com.myAllVideoBrowser.DLApplication

class AppLogger {

    companion object {

        private const val TAG = DLApplication.DEBUG_TAG

        fun download(message: String) = i("[下载诊断] $message")
        fun download(message: () -> String) { if (DiagnosticSettings.enabled) download(message()) }
        fun downloadDetail(message: () -> String) {
            if (DiagnosticSettings.detailed) detail("信息", "[下载诊断] ${message()}")
        }
        fun downloadDetailWarning(message: () -> String) {
            if (DiagnosticSettings.detailed) detail("警告", "[下载诊断] ${message()}")
        }
        fun browser(message: String) { if (DiagnosticSettings.detailed) detail("信息", "[网页诊断] $message") }
        fun browserSummary(message: () -> String) { if (DiagnosticSettings.enabled) i("[网页诊断] ${message()}") }
        fun browserError(message: () -> String) { if (DiagnosticSettings.enabled) e("[网页诊断] ${message()}") }
        fun raw(block: () -> Unit) { if (DiagnosticSettings.enabled) block() }
        fun stackTrace(error: Throwable) { if (DiagnosticSettings.enabled) error.printStackTrace() }
        private fun detail(level: String, message: String) {
            if (!DiagnosticSettings.detailed) return
            DiagnosticLog.append(level, message, detailedOnly = true)
            if (BuildConfig.DEBUG) Log.println(if (level == "警告") Log.WARN else Log.INFO, TAG, DiagnosticRedactor.redact(message))
        }

        fun d(message: String) {
            if (!DiagnosticSettings.detailed) return
            if (message.startsWith("Page media:") || message.contains("Recovering ") ||
                message.contains("Strategy download completed") || message.contains("queue is paused", true))
                DiagnosticLog.append("信息", message, detailedOnly = true)
            if (BuildConfig.DEBUG) {
                Log.d(TAG, DiagnosticRedactor.redact(message))
            }
        }

        fun i(message: String) {
            if (!DiagnosticSettings.enabled) return
            DiagnosticLog.append("信息", message)
            if (BuildConfig.DEBUG) {
                Log.i(TAG, DiagnosticRedactor.redact(message))
            }
        }

        fun w(message: String) {
            if (!DiagnosticSettings.enabled) return
            DiagnosticLog.append("警告", message)
            if (BuildConfig.DEBUG) {
                Log.w(TAG, DiagnosticRedactor.redact(message))
            }
        }

        fun e(message: String) {
            if (!DiagnosticSettings.enabled) return
            DiagnosticLog.append("错误", message)
            if (BuildConfig.DEBUG) {
                Log.e(TAG, DiagnosticRedactor.redact(message))
            }
        }
        fun e(message: () -> String) { if (DiagnosticSettings.enabled) e(message()) }
    }
}
