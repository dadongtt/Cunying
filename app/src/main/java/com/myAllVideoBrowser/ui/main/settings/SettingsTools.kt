package com.myAllVideoBrowser.ui.main.settings

import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.AppCompatImageButton
import androidx.lifecycle.lifecycleScope
import androidx.webkit.WebStorageCompat
import androidx.webkit.WebViewFeature
import com.bumptech.glide.Glide
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.myAllVideoBrowser.R
import com.myAllVideoBrowser.ui.main.home.MainActivity
import com.myAllVideoBrowser.util.*
import com.myAllVideoBrowser.util.downloaders.DownloadTuning
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/** Shared actions for settings and the shortcut sheet; one export and cleanup flow. */
class SettingsTools(private val mainActivity: MainActivity) {
    private val context get() = mainActivity
    private val settingsViewModel get() = mainActivity.settingsViewModel
    private fun dp(value: Int) = (mainActivity.resources.displayMetrics.density * value).toInt()
    private var preparingDiagnosticExport = false
    private var cleanupJob: Job? = null
    private var cleanupDialog: AlertDialog? = null

    fun exportDiagnostics(capturePage: Boolean = false) {
        if (preparingDiagnosticExport) return
        val fileName = "Cunying-诊断-${System.currentTimeMillis()}.zip"
        if (!capturePage || !DiagnosticSettings.enabled) {
            diagnosticPicker.launch(fileName)
            return
        }
        preparingDiagnosticExport = true
        mainActivity.lifecycleScope.launch {
            try {
                mainActivity.mainViewModel.browserServicesProvider?.capturePageForExport()
                if (!mainActivity.isFinishing) diagnosticPicker.launch(fileName)
            } finally {
                preparingDiagnosticExport = false
            }
        }
    }
    fun showLogMode(onChanged: () -> Unit = {}) {
        val modes = DiagnosticSettings.Mode.entries
        MaterialAlertDialogBuilder(mainActivity).setTitle("日志级别（全应用）")
            .setSingleChoiceItems(modes.map { it.title }.toTypedArray(), DiagnosticSettings.mode.ordinal) { dialog, which ->
                DiagnosticSettings.set(mainActivity.applicationContext, modes[which])
                onChanged(); dialog.dismiss()
            }.setNegativeButton("取消", null).show()
    }
    private data class CleanupChoice(
        val key: String,
        val title: String,
        val help: String,
        val checked: Boolean = false,
        val usageLabel: String? = null,
    )

    fun showCacheManagement() {
        if (cleanupJob?.isActive == true || cleanupDialog?.isShowing == true) return
        val app = mainActivity.applicationContext
        val supportsFullCleanup = runCatching {
            WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA)
        }.getOrDefault(false)
        val choices = listOf(
            CleanupChoice("web", "网页缓存", "清理网页资源缓存，保留登录状态。", usageLabel = AppCacheCleaner.WEB_CACHE),
            CleanupChoice("thumb", "缩略图和图标缓存", "预览图在需要时重新生成。", usageLabel = AppCacheCleaner.THUMBNAIL_CACHE),
            CleanupChoice("completed", "已完成任务残留", "清理已完成任务的临时分段、合并中间文件及无主请求信息。", true),
            CleanupChoice("orphan", "过期无主临时文件", "清理闲置超过一天且没有任务使用的下载残留和解析副本。", true),
            CleanupChoice("history", "浏览历史和地址栏建议", "清除浏览历史及由它生成的地址栏建议。"),
            CleanupChoice("cookies", "Cookies", "清除后，网站可能需要重新登录。"),
            CleanupChoice("site", "网站本地存储（保留 Cookies）", "清除本地存储和网站数据库。依赖本地存储登录的网站可能需要重新登录。"),
            CleanupChoice("full_site", "所有网站数据（会退出登录）", "包含网页缓存、Cookies、网站本地存储和离线数据，也会重置网站偏好。"),
            CleanupChoice("logs", "诊断日志", "最多保留 10 MB 或 7 天。排查问题时建议保留。", usageLabel = AppCacheCleaner.DIAGNOSTIC_LOGS),
            CleanupChoice("sources", "下载源候选记录", "保留已验证的备用下载源。清理后会重新积累。", usageLabel = AppCacheCleaner.DOWNLOAD_SOURCES)
        ).filter { supportsFullCleanup || it.key != "full_site" }
        cleanupJob = mainActivity.lifecycleScope.launch {
            val stats = try {
                val rows = mainActivity.progressViewModel.maintenanceTasks()
                withContext(Dispatchers.IO) { AppCacheCleaner.statistics(app, AppCacheCleaner.retainedTaskIds(rows)) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                AppLogger.stackTrace(error)
                emptyMap()
            }
            if (mainActivity.isFinishing || mainActivity.isDestroyed) return@launch
            val selected = choices.filter { it.checked }.mapTo(mutableSetOf()) { it.key }
            val siteOptions = setOf("web", "cookies", "site")
            val siteCheckboxes = mutableListOf<MaterialCheckBox>()
            val rowUsageLabels = choices.mapNotNull(CleanupChoice::usageLabel).toSet()
            val panel = LinearLayout(mainActivity).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(4), dp(16), dp(4)) }
            panel.addView(TextView(mainActivity).apply {
                val summary = stats.filter { (label, bytes) ->
                    label !in rowUsageLabels && (bytes > 0 || label == AppCacheCleaner.CLEANABLE_DOWNLOADS)
                }.map { (label, bytes) -> "$label　${FileUtil.getFileSizeReadable(bytes.toDouble())}" }
                text = (summary + "保留书签、下载断点和已保存文件。").joinToString("\n")
                textSize = 12f
            })
            choices.forEach { option ->
                panel.addView(LinearLayout(mainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
                    addView(MaterialCheckBox(context).apply {
                        val bytes = option.usageLabel?.let(stats::get)
                        text = if (bytes == null) option.title else
                            "${option.title}　${FileUtil.getFileSizeReadable(bytes.toDouble())}"
                        textSize = 14f
                        isChecked = option.checked
                        if (option.key in siteOptions) siteCheckboxes.add(this)
                        setOnCheckedChangeListener { _, checked ->
                            if (checked) selected.add(option.key) else selected.remove(option.key)
                            if (option.key == "full_site") siteCheckboxes.forEach { it.isEnabled = !checked }
                            cleanupDialog?.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = selected.isNotEmpty()
                        }
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                    addView(AppCompatImageButton(context).apply {
                        setImageResource(R.drawable.help_24px)
                        val color = com.google.android.material.color.MaterialColors.getColor(
                            this, com.google.android.material.R.attr.colorOnSurfaceVariant)
                        imageTintList = android.content.res.ColorStateList.valueOf(color)
                        val ripple = android.util.TypedValue()
                        context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, ripple, true)
                        setBackgroundResource(ripple.resourceId)
                        contentDescription = "${option.title}说明"
                        setPadding(dp(12), dp(12), dp(12), dp(12))
                        setOnClickListener { MaterialAlertDialogBuilder(mainActivity).setTitle(option.title)
                            .setMessage(option.help).setPositiveButton("知道了", null).show() }
                    }, LinearLayout.LayoutParams(dp(48), dp(48)))
                })
            }
            cleanupDialog = MaterialAlertDialogBuilder(mainActivity).setTitle("选择清理项目")
                .setView(android.widget.ScrollView(mainActivity).apply { addView(panel) })
                .setPositiveButton("清理所选") { _, _ -> cleanSelectedCaches(selected.toSet()) }
                .setNegativeButton("取消", null).show()
        }
    }

    private fun cleanSelectedCaches(selected: Set<String>) {
        if (selected.isEmpty() || cleanupJob?.isActive == true) return
        val app = mainActivity.applicationContext
        cleanupJob = mainActivity.lifecycleScope.launch {
            Toast.makeText(app, "正在清理所选项目", Toast.LENGTH_SHORT).show()
            val results = mutableListOf<String>()
            suspend fun clean(label: String, success: String = "已清理", operation: suspend () -> Unit) {
                try {
                    operation()
                    results.add("$label　$success")
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    AppLogger.stackTrace(error)
                    val reason = error.message?.takeIf { it.isNotBlank() }
                    results.add(if (reason == null) "$label　清理未完成" else "$label　清理未完成（$reason）")
                }
            }
            val fullSite = "full_site" in selected
            if (fullSite) clean("全部网站数据") { clearAllWebsiteData() }
            if (!fullSite && "web" in selected) clean("网页缓存", "已提交清理") {
                WebView(mainActivity).apply { try { clearCache(true) } finally { destroy() } }
            }
            if ("thumb" in selected) clean("缩略图缓存") {
                Glide.get(app).clearMemory()
                withContext(Dispatchers.IO) { Glide.get(app).clearDiskCache() }
            }
            if ("completed" in selected) clean("任务临时残留") {
                val rows = mainActivity.progressViewModel.maintenanceTasks()
                val completed = withContext(Dispatchers.IO) {
                    val retained = AppCacheCleaner.retainedTaskIds(rows)
                    val result = AppCacheCleaner.cleanCompleted(app, retained)
                    AppCacheCleaner.cleanOrphanHeaders(app, retained)
                    result
                }
                check(completed) { "部分残留仍待清理" }
            }
            if ("orphan" in selected) clean("过期临时文件") {
                val rows = mainActivity.progressViewModel.maintenanceTasks()
                withContext(Dispatchers.IO) {
                    AppCacheCleaner.cleanOrphans(app, AppCacheCleaner.retainedTaskIds(rows))
                    YtDlpCookieCache.current.cleanExpired()
                }
            }
            if ("history" in selected) clean("历史记录") { mainActivity.historyViewModel.clearHistory() }
            if (!fullSite && "cookies" in selected) clean("Cookies") {
                val cookies = CookieManager.getInstance()
                suspendCancellableCoroutine<Unit> { continuation ->
                    cookies.removeAllCookies {
                        if (continuation.isActive) continuation.resume(Unit)
                    }
                }
                withContext(Dispatchers.IO) { cookies.flush() }
            }
            if (!fullSite && "site" in selected) clean("网站本地存储", "已提交清理") {
                WebStorage.getInstance().deleteAllData()
            }
            if ("sources" in selected) clean("下载源候选记录") { withContext(Dispatchers.IO) { com.myAllVideoBrowser.util.DownloadSourceCandidates.current.clear() } }
            if ("logs" in selected) clean("诊断日志") { withContext(Dispatchers.IO) { DiagnosticLog.clear() } }
            if (!mainActivity.isFinishing && !mainActivity.isDestroyed) {
                cleanupDialog = MaterialAlertDialogBuilder(mainActivity).setTitle("清理结果")
                    .setMessage(results.joinToString("\n"))
                    .setPositiveButton("完成", null).show()
            }
        }
    }

    private suspend fun clearAllWebsiteData() {
        check(WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA)) {
            "当前 WebView 不支持完整清理"
        }
        suspendCancellableCoroutine<Unit> { continuation ->
            WebStorageCompat.deleteBrowsingData(WebStorage.getInstance()) {
                if (continuation.isActive) continuation.resume(Unit)
            }
        }
    }

    private val diagnosticPicker = mainActivity.registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) {
            val app = mainActivity.applicationContext
            mainActivity.lifecycleScope.launch {
                val rows = mainActivity.progressViewModel.maintenanceTasks()
                @Suppress("DEPRECATION")
                val installedPackage = runCatching { app.packageManager.getPackageInfo(app.packageName, 0) }.getOrNull()
                val options = mapOf<String, Any?>(
                    "应用版本" to (installedPackage?.versionName ?: com.myAllVideoBrowser.BuildConfig.VERSION_NAME),
                    "版本代码" to installedPackage?.longVersionCode,
                    "设备" to "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}",
                    "Android" to android.os.Build.VERSION.RELEASE, "API" to android.os.Build.VERSION.SDK_INT,
                    "ABI" to android.os.Build.SUPPORTED_ABIS.joinToString(),
                    "WebView" to runCatching { androidx.webkit.WebViewCompat.getCurrentWebViewPackage(app)?.let {
                        "${it.packageName} ${it.versionName}" } }.getOrNull(),
                    "日志级别" to com.myAllVideoBrowser.util.DiagnosticSettings.mode.title,
                    "同时下载视频数" to settingsViewModel.queueSize.get(),
                    "常规线程数" to settingsViewModel.regularThreadsCount.get(),
                    "M3U8线程数" to settingsViewModel.m3u8ThreadsCount.get(),
                    "M3U8重试方式" to "失败分段从零完整下载",
                    "高级下载参数（有效值）" to DownloadTuning.read(app).diagnostic())
                val result = withContext(Dispatchers.IO) { runCatching {
                    val tasks = rows.sortedBy { it.downloadStatus == com.myAllVideoBrowser.util.downloaders.generic_downloader.models.VideoTaskState.SUCCESS }.take(200).map { row -> mapOf<String, Any?>(
                        "任务编号" to row.id, "状态" to row.downloadStatus,
                        "首次创建时间" to com.myAllVideoBrowser.util.DownloadTimes.get(row.id).time.takeIf { it > 0 },
                        "下载类型" to if (row.isM3u8) "HLS" else if (row.isRegularDownload) "常规文件" else "通用解析",
                        "已下载字节" to row.progressDownloaded, "总字节" to row.progressTotal,
                        "已完成分段" to row.fragmentsDownloaded, "总分段" to row.fragmentsTotal,
                        "详情" to DiagnosticRedactor.redact(row.infoLine).take(2000),
                        "原网页" to com.myAllVideoBrowser.data.local.VideoMetadataManager.getVideoInfo(row.id)?.let {
                            DiagnosticRedactor.redact(com.myAllVideoBrowser.util.SourcePages.page(it)) }) }
                    val environment = options + mapOf(
                        "缓存占用字节" to AppCacheCleaner.statistics(app),
                        "进程退出记录" to DiagnosticBundle.processExitHistory(app),
                    )
                    app.contentResolver.openOutputStream(uri)?.use {
                        DiagnosticBundle.write(it, environment, tasks, DiagnosticLog.snapshot())
                    } ?: error("无法写入所选文件")
                } }
                Toast.makeText(app, result.fold({ "诊断包已导出" }, { "导出失败：${it.message}" }), Toast.LENGTH_LONG).show()
            }
        }
    }

}
