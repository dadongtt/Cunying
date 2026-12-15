package com.myAllVideoBrowser.ui.main.settings

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import com.google.android.material.materialswitch.MaterialSwitch
import kotlin.math.abs
import android.view.ViewGroup
import android.widget.Toast
import android.widget.LinearLayout
import android.widget.TextView
import android.webkit.WebView
import android.net.Uri
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnNextLayout
import androidx.databinding.Observable
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.bumptech.glide.Glide
import com.myAllVideoBrowser.util.StorageLocations
import com.myAllVideoBrowser.util.downloaders.DownloadKind
import com.myAllVideoBrowser.util.downloaders.DownloadTuning
import com.myAllVideoBrowser.util.downloaders.DownloadTuning.Parameter
import com.myAllVideoBrowser.util.AppCacheCleaner
import com.myAllVideoBrowser.util.DiagnosticBundle
import com.myAllVideoBrowser.util.DiagnosticLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.slider.Slider
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.myAllVideoBrowser.R
import com.myAllVideoBrowser.data.local.room.entity.HistoryItem
import com.myAllVideoBrowser.databinding.FragmentSettingsBinding
import com.myAllVideoBrowser.ui.main.base.BaseFragment
import com.myAllVideoBrowser.ui.main.home.MainActivity
import com.myAllVideoBrowser.ui.main.settings.adblock.AdBlockSettingsFragment
import com.myAllVideoBrowser.util.FileUtil
import com.myAllVideoBrowser.util.IntentUtil
import com.myAllVideoBrowser.util.SharedPrefHelper
import com.myAllVideoBrowser.util.SystemUtil
import javax.inject.Inject

class SettingsFragment : BaseFragment() {

    companion object {
        fun newInstance() = SettingsFragment()
        private const val ABSOLUTE_MAX_THREADS = 16
        private const val STATE_PAGE = "settings_page"
        private const val STATE_MAIN_SCROLL = "settings_main_scroll"
    }

    @Inject
    lateinit var fileUtil: FileUtil

    @Inject
    lateinit var intentUtil: IntentUtil

    @Inject
    lateinit var systemUtil: SystemUtil

    @Inject
    lateinit var mainActivity: MainActivity

    @Inject
    lateinit var viewModelFactory: ViewModelProvider.Factory

    private lateinit var dataBinding: FragmentSettingsBinding
    private lateinit var settingsViewModel: SettingsViewModel
    private val settingObservers = mutableListOf<Pair<androidx.databinding.ObservableBoolean, Observable.OnPropertyChangedCallback>>()

    private fun menuAction(action: Int) { mainActivity.mainViewModel.browserServicesProvider?.performMenuAction(action) }

    private fun settingSwitch(label: String, state: androidx.databinding.ObservableBoolean,
        summary: String? = null, change: (Boolean) -> Unit): MaterialSwitch {
        val control = MaterialSwitch(requireContext()).apply {
            text = label
            if (summary != null) setTag(R.id.settings_switch_summary, summary)
            isChecked = state.get()
            setOnCheckedChangeListener { _, checked -> if (checked != state.get()) change(checked) }
        }
        val observer = object : Observable.OnPropertyChangedCallback() {
            override fun onPropertyChanged(sender: Observable?, propertyId: Int) { control.post { control.isChecked = state.get() } }
        }
        state.addOnPropertyChangedCallback(observer); settingObservers.add(state to observer)
        return control
    }

    private fun settingsHelp(title: CharSequence, explanation: CharSequence) =
        androidx.appcompat.widget.AppCompatImageButton(requireContext()).apply {
            setImageResource(R.drawable.help_24px)
            imageTintList = android.content.res.ColorStateList.valueOf(
                com.google.android.material.color.MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant))
            val ripple = android.util.TypedValue()
            context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, ripple, true)
            setBackgroundResource(ripple.resourceId)
            contentDescription = "${title}说明"
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setOnClickListener {
                showExplanationDialog(title, explanation)
            }
        }

    private fun switchWithHelp(control: MaterialSwitch, explanation: CharSequence) =
        LinearLayout(requireContext()).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(settingsHelp(control.text, explanation))
            addView(control)
        }

    private fun directCompatibilitySwitch(): View {
        val control = settingSwitch(getString(R.string.automatic_direct_compatibility),
            settingsViewModel.isAutomaticDirectCompatibilityEnabled,
            change = settingsViewModel::setAutomaticDirectCompatibilityEnabled)
        return switchWithHelp(control, getString(R.string.automatic_direct_compatibility_explanation))
    }
    private fun positionSettingsSwitches(group: ViewGroup) {
        // Take a snapshot because standalone switches are replaced with rows here.
        val children = List(group.childCount, group::getChildAt)
        for (child in children) {
            when (child) {
                is MaterialSwitch -> positionSwitch(group as LinearLayout, child)
                is ViewGroup -> positionSettingsSwitches(child)
            }
        }
    }

    private fun positionSwitch(parent: LinearLayout, control: MaterialSwitch) {
        val title = control.text ?: ""
        val summaryRes = when (control.id) {
            R.id.ask_redirection_check_box -> R.string.setting_explanation_ask_redirection
            R.id.show_video_action_button_check_box -> R.string.setting_explanation_show_action_button
            R.id.is_check_every_request_on_mp4 -> R.string.setting_explanation_check_every_mp4
            R.id.is_check_every_request_on_m3u8 -> R.string.setting_explanation_check_every_m3u8
            R.id.is_check_every_request_on_audio -> R.string.setting_explanation_check_every_audio
            else -> null
        }
        val summary = summaryRes?.let { getString(it) }
            ?: control.getTag(R.id.settings_switch_summary) as? String
        val label = settingLabel(title, summary).apply {
            setPadding(0, dp(8), dp(8), dp(8))
            getChildAt(0).importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        control.contentDescription = title
        control.text = null
        control.setPadding(0, 0, 0, 0)

        val row = if (parent.orientation == LinearLayout.HORIZONTAL) {
            parent.removeView(control)
            parent.getChildAt(0)?.let { help ->
                help.layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
                help.setPadding(dp(12), dp(12), dp(12), dp(12))
                help.contentDescription = "${title}说明"
            }
            parent
        } else {
            val index = parent.indexOfChild(control)
            parent.removeViewAt(index)
            LinearLayout(requireContext()).apply {
                parent.addView(this, index, LinearLayout.LayoutParams(-1, -2))
            }
        }
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = android.view.Gravity.CENTER_VERTICAL
        row.minimumHeight = dp(52)
        row.setPadding(dp(16), 0, dp(16), 0)
        row.addView(label, 0, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(control, LinearLayout.LayoutParams(dp(56), dp(48)))
        restrictSwitchTouch(control)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun restrictSwitchTouch(control: MaterialSwitch) {
        val slop = ViewConfiguration.get(control.context).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var tapped = false
        control.setOnTouchListener { _, event ->
            val moved = abs(event.x - downX) > slop || abs(event.y - downY) > slop
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                    tapped = true
                }
                MotionEvent.ACTION_MOVE -> if (moved) tapped = false
                MotionEvent.ACTION_UP -> {
                    if (tapped && !moved && event.x >= 0 && event.x < control.width &&
                        event.y >= 0 && event.y < control.height
                    ) control.performClick()
                    tapped = false
                }
                MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> tapped = false
            }
            true
        }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun actionButton(label: String, action: () -> Unit) = MaterialButton(requireContext()).apply {
        text = label; isAllCaps = false
        setOnClickListener { action() }
    }

    private fun settingText(text: CharSequence, secondary: Boolean = false) = TextView(requireContext()).apply {
        this.text = text
        setTextAppearance(if (secondary) R.style.TextAppearance_Cunying_SettingsSummary
            else R.style.TextAppearance_Cunying_SettingsItem)
        includeFontPadding = false
    }

    private fun settingLabel(title: CharSequence, summary: String?) = LinearLayout(requireContext()).apply {
        orientation = LinearLayout.VERTICAL
        addView(settingText(title))
        if (summary != null) addView(settingText(summary, true).apply { tag = "summary" },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(3) })
    }

    private fun LinearLayout.addSettingsChevron() {
        addView(settingText("›", true).apply {
            textSize = 24f
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(12) })
    }

    private fun settingHeading(title: String) = settingText(title, true).apply {
        setTextAppearance(R.style.TextAppearance_Cunying_SettingsValue)
        setPadding(dp(16), dp(10), dp(16), dp(4))
        setTextColor(com.google.android.material.color.MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary))
    }

    /** One list-row style for actions, folders and secondary settings entries. */
    private fun settingAction(title: String, summary: String? = null, navigation: Boolean = false,
        explanation: String? = null,
        action: () -> Unit): LinearLayout = LinearLayout(requireContext()).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = android.view.Gravity.CENTER_VERTICAL
        minimumHeight = dp(52)
        setPadding(dp(16), dp(8), dp(16), dp(8))
        isClickable = true; isFocusable = true
        val style = context.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
        background = style.getDrawable(0); style.recycle()
        addView(settingLabel(title, summary), LinearLayout.LayoutParams(0, -2, 1f))
        if (explanation != null) addView(settingsHelp(title, explanation), LinearLayout.LayoutParams(dp(48), dp(48)))
        if (navigation) addSettingsChevron()
        setOnClickListener { action() }
    }

    private fun settingNote(text: String) = settingText(text, true).apply {
        setPadding(dp(16), 0, dp(16), dp(8))
    }

    private fun normalizeLegacyRows(group: ViewGroup) {
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i)
            if (child is androidx.constraintlayout.widget.ConstraintLayout && child.isClickable) {
                child.minimumHeight = dp(52)
                child.layoutParams.height = ViewGroup.LayoutParams.WRAP_CONTENT
                child.setPadding(dp(16), dp(8), dp(16), dp(8))
            }
            if (child is ViewGroup) normalizeLegacyRows(child)
        }
    }

    private data class ValueSpec(val value: Int, val min: Int, val max: Int, val unit: String = "", val step: Int = 1)
    private val valueRefreshers = mutableListOf<() -> Unit>()
    private val valueObservers = mutableListOf<Pair<Observable, Observable.OnPropertyChangedCallback>>()
    private val settingPages = linkedMapOf<String, View>()
    private lateinit var settingsMain: LinearLayout
    private var settingsPage: String? = null
    private var mainScroll = 0
    private var valueDialog: com.google.android.material.bottomsheet.BottomSheetDialog? = null

    private fun refreshValues() { valueRefreshers.forEach { it() } }
    private fun watchValue(state: Observable) {
        val observer = object : Observable.OnPropertyChangedCallback() {
            override fun onPropertyChanged(sender: Observable?, propertyId: Int) { refreshValues() }
        }
        state.addOnPropertyChangedCallback(observer)
        valueObservers.add(state to observer)
    }

    private fun valueRow(title: String, read: () -> ValueSpec, slider: Boolean = false,
        enabled: () -> Boolean = { true }, explanation: String? = null,
        displayValue: ((Int) -> String)? = null, save: (Int) -> Unit): View {
        val label = settingText(title)
        val value = settingText("", true).apply {
            setTextAppearance(R.style.TextAppearance_Cunying_SettingsValue)
            gravity = android.view.Gravity.END
        }
        val row = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
            minimumHeight = dp(52); setPadding(dp(16), dp(8), dp(16), dp(8))
            isClickable = true; isFocusable = true
            val a = requireContext().obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
            background = a.getDrawable(0); a.recycle()
            addView(label, LinearLayout.LayoutParams(0, -2, 1f))
            if (explanation != null) addView(settingsHelp(title, explanation), LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(value, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(12) })
            addSettingsChevron()
            setOnClickListener { showValueDialog(title, read, slider, enabled, save) }
        }
        valueRefreshers.add {
            val spec = read()
            row.isEnabled = enabled() && spec.max > spec.min
            row.alpha = if (row.isEnabled) 1f else .45f
            value.text = displayValue?.invoke(spec.value) ?: "${spec.value} ${spec.unit}".trimEnd()
            row.contentDescription = "$title，${value.text}" +
                if (row.isEnabled) "" else "，受关联设置限制"
        }
        return row
    }

    private fun showValueDialog(title: String, read: () -> ValueSpec, slider: Boolean,
        enabled: () -> Boolean, save: (Int) -> Unit) {
        if (valueDialog?.isShowing == true) return
        val spec = read()
        val body = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(20), dp(24), dp(24))
        }
        body.addView(TextView(requireContext()).apply { text = title; textSize = 20f })
        body.addView(TextView(requireContext()).apply {
            text = "允许范围：${spec.min}～${spec.max} ${spec.unit}" +
                if (spec.step > 1) "，步长 ${spec.step}" else ""
            setPadding(0, dp(12), 0, dp(12))
        })
        val input = android.widget.EditText(requireContext()).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText(spec.value.toString()); selectAll(); contentDescription = title
            setSingleLine(true)
        }
        var selected = spec.value
        if (slider) {
            val preview = TextView(requireContext()).apply { text = "${spec.value} ${spec.unit}"; textSize = 18f }
            body.addView(preview)
            body.addView(Slider(requireContext()).apply {
                valueFrom = spec.min.toFloat(); valueTo = spec.max.toFloat(); stepSize = spec.step.toFloat()
                value = spec.value.coerceIn(spec.min, spec.max).toFloat()
                contentDescription = title
                addOnChangeListener { _, n, fromUser -> if (fromUser) {
                    selected = n.toInt(); preview.text = "$selected ${spec.unit}"
                } }
            })
        } else body.addView(input)
        val error = TextView(requireContext()).apply {
            setTextColor(com.google.android.material.color.MaterialColors.getColor(this, androidx.appcompat.R.attr.colorError))
            visibility = View.GONE
        }
        body.addView(error)
        val dialog = com.google.android.material.bottomsheet.BottomSheetDialog(requireContext())
        val buttons = LinearLayout(requireContext()).apply { gravity = android.view.Gravity.END }
        buttons.addView(actionButton("取消") { dialog.dismiss() })
        buttons.addView(actionButton("确定") {
            val current = read()
            val candidate = if (slider) selected else input.text.toString().trim().toIntOrNull()
            if (!enabled() || candidate == null || candidate !in current.min..current.max ||
                (candidate - current.min) % current.step != 0) {
                error.text = "请输入 ${current.min}～${current.max} ${current.unit}" +
                    if (current.step > 1) "，步长 ${current.step}" else ""
                error.visibility = View.VISIBLE
            } else {
                if (candidate != current.value) save(candidate)
                refreshValues(); dialog.dismiss()
            }
        })
        body.addView(buttons)
        dialog.setContentView(body)
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dialog.setOnDismissListener { if (valueDialog === dialog) valueDialog = null }
        valueDialog = dialog
        dialog.show()
    }

    private fun openSettingsPage(title: String?) {
        val scroll = dataBinding.settingsScroll
        if (settingsPage == null && title != null) mainScroll = scroll.scrollY
        showSettingsPage(title)
        val destination = settingsPage
        scroll.doOnNextLayout {
            if (view === dataBinding.root && destination == settingsPage) {
                scroll.scrollTo(0, if (destination == null) mainScroll else 0)
            }
        }
        scroll.requestLayout()
    }

    private fun showSettingsPage(title: String?) {
        settingsPage = title?.takeIf { it in settingPages }
        settingsMain.visibility = if (settingsPage == null) View.VISIBLE else View.GONE
        settingPages.forEach { (name, panel) -> panel.visibility = if (name == settingsPage) View.VISIBLE else View.GONE }
        dataBinding.toolbar.title = settingsPage ?: "设置"
    }

    private fun settingsBack() {
        if (settingsPage != null) openSettingsPage(null) else parentFragmentManager.popBackStack()
    }

    /** Existing bindings/preferences are retained; only long groups become second-level pages. */
    private fun organizeSettings() {
        val content = dataBinding.localStorageSettings.parent as LinearLayout
        normalizeLegacyRows(content)
        fun cardOf(control: View): View {
            var row = control
            while (row !is com.google.android.material.card.MaterialCardView) row = row.parent as View
            return row
        }
        fun rowOf(control: View): View {
            var row = control
            while (row.parent?.parent !is com.google.android.material.card.MaterialCardView) row = row.parent as View
            return row
        }
        val detection = cardOf(dataBinding.findVideosByUrl)
        val downloadModes = listOf(rowOf(dataBinding.isDownloadSubtitles), rowOf(dataBinding.isForceStreamDownloading),
            rowOf(dataBinding.isAlwaysRemuxRegularDownloads), rowOf(dataBinding.isRemuxOnlyLiveRegularDownloads))
        val storage = cardOf(dataBinding.storageOptions)
        val appearance = listOf(rowOf(dataBinding.isAutoThemeCheckBox), rowOf(dataBinding.restoreBrowserSession),
            rowOf(dataBinding.lockOrientationCheckBox))
        val redirection = rowOf(dataBinding.askRedirectionCheckBox)
        val data = listOf(dataBinding.layoutExportHistory, dataBinding.layoutImportHistory,
            dataBinding.layoutExportBookmarks, dataBinding.layoutImportBookmarks)
        val bottom = dataBinding.bottomBar
        val locations = dataBinding.localStorageSettings
        content.removeAllViews()
        settingsMain = LinearLayout(requireContext()).apply { orientation = LinearLayout.VERTICAL }
        content.addView(settingsMain)
        var target = settingsMain
        fun attach(view: View) {
            (view.parent as? ViewGroup)?.removeView(view)
            target.addView(view, LinearLayout.LayoutParams(-1, -2))
        }
        fun heading(title: String) {
            if (target.childCount > 0) target.addView(com.google.android.material.divider.MaterialDivider(requireContext()),
                LinearLayout.LayoutParams(-1, -2).apply {
                    topMargin = dp(8)
                    marginStart = dp(16)
                    marginEnd = dp(16)
                })
            attach(settingHeading(title))
        }
        fun group(title: String, controls: List<View>) { heading(title); controls.forEach(::attach) }
        fun note(text: String) = settingNote(text)
        fun page(title: String, build: () -> Unit) {
            val panel = LinearLayout(requireContext()).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
            settingPages[title] = panel; content.addView(panel)
            val parent = target; target = panel; build(); target = parent
            attach(settingAction(title, navigation = true) { openSettingsPage(title) })
        }
        val manualTheme = settingSwitch("深色模式", settingsViewModel.isDarkMode, change = settingsViewModel::setIsDarkMode)
        manualTheme.isEnabled = !settingsViewModel.isAutoDarkMode.get()
        manualTheme.alpha = if (manualTheme.isEnabled) 1f else .45f
        val autoObserver = object : Observable.OnPropertyChangedCallback() {
            override fun onPropertyChanged(sender: Observable?, propertyId: Int) {
                manualTheme.isEnabled = !settingsViewModel.isAutoDarkMode.get()
                manualTheme.alpha = if (manualTheme.isEnabled) 1f else .45f
            }
        }
        settingsViewModel.isAutoDarkMode.addOnPropertyChangedCallback(autoObserver)
        settingObservers.add(settingsViewModel.isAutoDarkMode to autoObserver)
        group("网页浏览", listOf(
            settingAction(getString(R.string.address_bar_display), navigation = true) {
                val modes = com.myAllVideoBrowser.util.AddressBarMode.entries
                val labels = resources.getTextArray(R.array.address_bar_modes)
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.address_bar_display)
                    .setSingleChoiceItems(labels, settingsViewModel.addressBarMode.get()?.ordinal ?: 0) { dialog, which ->
                        settingsViewModel.setAddressBarMode(modes[which])
                        dialog.dismiss()
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            },
            valueRow("网页滚动滑块宽度", {
                ValueSpec(settingsViewModel.pageScrollWidth.get(),
                    SharedPrefHelper.MIN_PAGE_SCROLL_WIDTH, SharedPrefHelper.MAX_PAGE_SCROLL_WIDTH, "dp")
            }, slider = true, save = settingsViewModel::setPageScrollWidth),
            settingSwitch("网页返回顶部按钮", settingsViewModel.showPageTopButton, change = settingsViewModel::setShowPageTopButton),
            settingSwitch(getString(R.string.save_web_image_on_long_press), settingsViewModel.saveImageOnLongPress,
                change = settingsViewModel::setSaveImageOnLongPress),
            settingAction("底部导航与菜单排列", navigation = true) {
                mainActivity.showShortcutMenu(startEditing = true)
            },
            settingSwitch("桌面模式", settingsViewModel.isDesktopMode) {
                settingsViewModel.setIsDesktopMode(it); menuAction(R.id.desktop_mode)
            }, redirection, appearance[1],
            settingSwitch(getString(R.string.confirm_browser_exit), settingsViewModel.isConfirmExitEnabled,
                change = settingsViewModel::setConfirmExitEnabled)))
        group("外观与显示", listOf(appearance[0], manualTheme, appearance[2]))
        heading("下载与保存")
        page("保存位置") {
            attach(locations); attach(note("未选择单独目录的类别使用下方默认位置。")); attach(storage)
        }
        val tuning = advancedDownloadControls()
        page("下载与并发") {
            attach(queueControl())
            attach(valueRow("常规线程数", { ValueSpec(settingsViewModel.regularThreadsCount.get(), 1, ABSOLUTE_MAX_THREADS, "路") }, true) {
                val old = settingsViewModel.regularThreadsCount.get()
                settingsViewModel.setRegularThreadsCount(it)
                if (old == 1 && it > 1) showDownloadWarningDialog(requireContext())
            })
            attach(valueRow("M3U8 线程数", {
                val t = DownloadTuning.current()
                ValueSpec(t.segmentSlots(settingsViewModel.m3u8ThreadsCount.get()), 1, t[Parameter.GLOBAL], "路")
            }, slider = true, explanation = "M3U8 实际并发受分段并发上限限制。降低上限后，仍会保留原先设置的线程数。同域名还设有补下并发上限。") {
                settingsViewModel.setM3u8ThreadsCount(it)
            })
            attach(tuning.limits)
        }
        page("下载方式与处理") { downloadModes.forEach(::attach) }
        page("失败恢复与超时") {
            group("失败恢复", listOf(tuning.recovery,
                settingAction("清理下载断点", navigation = true) { showPartialCleanup() }))
            group("请求超时", listOf(tuning.timeouts))
        }
        page("视频检测") {
            val floatingButtonRow = rowOf(dataBinding.showVideoActionButtonCheckBox)
            val rows = floatingButtonRow.parent as ViewGroup
            rows.addView(settingSwitch(
                getString(R.string.show_quick_page_download),
                settingsViewModel.showQuickPageDownload,
                change = settingsViewModel::setShowQuickPageDownload
            ), rows.indexOfChild(floatingButtonRow) + 1)
            rows.addView(valueRow("小文件过滤阈值", {
                ValueSpec(settingsViewModel.videoDetectionTreshold.get(), 0, 52428800, "字节")
            }, explanation = getString(R.string.setting_explanation_ads_treshold),
                displayValue = { FileUtil.getFileSizeReadable(it.toDouble()) },
                save = settingsViewModel::setVideoDetectionTreshold))
            attach(detection)
            attach(settingAction("视频检测记录", navigation = true) { menuAction(R.id.detection_logs) })
        }
        group("安全与广告", listOf(
            settingSwitch(getString(R.string.website_security_toggle), settingsViewModel.isSafeBrowsingEnabled,
                getString(R.string.website_security_description)) {
                settingsViewModel.setSafeBrowsingEnabled(it)
                Toast.makeText(context, R.string.website_security_reload, Toast.LENGTH_SHORT).show()
            },
            settingSwitch("广告拦截", settingsViewModel.isAdBlockOn) { settingsViewModel.setIsAdBlockOn(it); showAdReloadHint() },
            settingSwitch("网页广告清理", settingsViewModel.isPageAdCleanupEnabled) { settingsViewModel.setPageAdCleanupEnabled(it); showAdReloadHint() },
            settingSwitch("跳过可识别的片头广告", settingsViewModel.isPrerollSkipEnabled) { settingsViewModel.setPrerollSkipEnabled(it); showAdReloadHint() },
            settingAction(getString(R.string.adblock_lists_title), navigation = true,
                explanation = getString(R.string.setting_explanation_adblock_settings)) {
                settingsViewModel.openAdBlockSettings()
            }))
        group("网络与代理", listOf(
            directCompatibilitySwitch(),
            settingAction("代理设置", navigation = true) { menuAction(R.id.proxies) }.apply {
                isEnabled = com.myAllVideoBrowser.util.proxy_utils.proxy_manager.ProxyManager.isProxySupported()
            }))
        group("缓存与清理", listOf(
            settingAction("缓存占用与清理", navigation = true,
                explanation = "自动清理已完成任务和超过一天的无主临时目录，保留暂停、失败任务的断点。诊断日志最多 10 MB／7 天，候选下载源长期保留。取消清理失败会自动补清。") {
                mainActivity.settingsTools.showCacheManagement()
            }))
        heading("数据管理")
        attach(settingHeading("浏览历史"))
        data.take(2).forEach(::attach)
        attach(com.google.android.material.divider.MaterialDivider(requireContext()))
        attach(settingHeading("书签"))
        data.drop(2).forEach(::attach)
        fun refreshExportRows() { data.filterIndexed { index, _ -> index % 2 == 0 }.forEach { row ->
            row.isEnabled = !settingsViewModel.isExporting.get()
            row.alpha = if (row.isEnabled) 1f else .45f
        } }
        val exportObserver = object : Observable.OnPropertyChangedCallback() {
            override fun onPropertyChanged(sender: Observable?, propertyId: Int) { content.post { refreshExportRows() } }
        }
        settingsViewModel.isExporting.addOnPropertyChangedCallback(exportObserver)
        settingObservers.add(settingsViewModel.isExporting to exportObserver)
        refreshExportRows()
        group("诊断与维护", listOf(logModeControl(),
            settingAction("导出诊断包", navigation = true) { mainActivity.settingsTools.exportDiagnostics() },
            settingSwitch("禁止 yt-dlp 启动时更新",
                androidx.databinding.ObservableBoolean(mainActivity.sharedPrefHelper.isAutomaticUpdateBlocked()),
                "默认禁止启动时更新。仍可手动更新解析组件，浏览器本体通过安装包升级。") {
                mainActivity.sharedPrefHelper.setAutomaticUpdateBlocked(it)
            },
            settingAction("手动更新 yt-dlp") { updateExtractorManually() }))
        group("帮助与关于", listOf(
            settingAction("使用帮助", navigation = true) { menuAction(R.id.help) },
            settingAction("关于${getString(R.string.app_name)}", com.myAllVideoBrowser.BuildConfig.VERSION_NAME,
                navigation = true) { menuAction(R.id.about) }))
        attach(bottom)
        positionSettingsSwitches(content)
        for (state in listOf(settingsViewModel.queueSize, settingsViewModel.regularThreadsCount,
            settingsViewModel.m3u8ThreadsCount, settingsViewModel.videoDetectionTreshold,
            settingsViewModel.pageScrollWidth)) watchValue(state)
        refreshValues()
    }

    private fun logModeControl(): View {
        val control = settingAction("日志级别", com.myAllVideoBrowser.util.DiagnosticSettings.mode.title,
            navigation = true,
            explanation = "基础：记录网页慢加载、关键错误和任务阶段。\n详细排查：增加异常时的网页快照，以及分段与恢复明细。\n关闭：停止新增诊断记录，下载断点与文件索引仍正常保存。") {}
        control.setOnClickListener { mainActivity.settingsTools.showLogMode {
            control.findViewWithTag<TextView>("summary").text = com.myAllVideoBrowser.util.DiagnosticSettings.mode.title
        } }
        return control
    }

    private fun updateExtractorManually() {
        val app = requireContext().applicationContext
        Toast.makeText(app, "正在检查解析组件更新…", Toast.LENGTH_SHORT).show()
        viewLifecycleOwner.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching {
                com.myAllVideoBrowser.util.YtDlpEngine.updateIfIdle(app) {
                    com.yausername.youtubedl_android.YoutubeDL.getInstance()
                        .updateYoutubeDL(app, com.yausername.youtubedl_android.YoutubeDL.UpdateChannel._MASTER)
                }
            } }
            Toast.makeText(app, result.fold({ if (it == null) "解析组件正在使用，请稍后再更新" else "解析组件检查完成：$it" },
                { "更新未完成：${it.message}" }), Toast.LENGTH_LONG).show()
        }
    }

    private fun queueControl(): View = valueRow("同时下载任务数", {
        ValueSpec(settingsViewModel.queueSize.get(), 1, 8, "个")
    }, true) { settingsViewModel.setSimulationsCount(it) }

    private data class DownloadControls(val limits: View, val recovery: View, val timeouts: View)
    private fun advancedDownloadControls(): DownloadControls {
        val context = requireContext()
        fun panel() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val recovery = panel(); val limits = panel(); val timeouts = panel()
        val avoidSlowPeers = MaterialSwitch(context).apply {
            setText(R.string.hls_avoid_slow_peers)
            setTag(R.id.settings_switch_summary, getString(R.string.hls_avoid_slow_peers_summary))
            isChecked = DownloadTuning.current().avoidSlowHlsPeers
            setOnCheckedChangeListener { _, checked -> DownloadTuning.setAvoidSlowHlsPeers(context, checked) }
        }
        val refresh = MaterialSwitch(context).apply {
            text = "卡住时自动刷新清单、核验候选源"
            isChecked = DownloadTuning.current().automaticRefresh
            setOnCheckedChangeListener { _, checked ->
                DownloadTuning.setRefresh(context, checked); refreshValues()
            }
        }
        fun section(target: LinearLayout, title: String, entries: List<Parameter>) {
            if (target.childCount > 0) target.addView(com.google.android.material.divider.MaterialDivider(context))
            if (title.isNotEmpty()) target.addView(settingHeading(title))
            entries.forEach { parameter ->
                val isRefresh = parameter in listOf(Parameter.REFRESH_AFTER, Parameter.REFRESH_INTERVAL, Parameter.CANDIDATE_PROBE)
                target.addView(valueRow(parameter.title, {
                    val tuning = DownloadTuning.current()
                    ValueSpec(tuning[parameter], tuning.minimum(parameter), tuning.maximum(parameter), parameter.unit, parameter.step)
                }, slider = parameter == Parameter.GLOBAL || parameter == Parameter.HOST,
                    enabled = { !isRefresh || DownloadTuning.current().automaticRefresh }) {
                    DownloadTuning.save(context, parameter, it); refreshValues()
                })
            }
        }
        recovery.addView(settingNote("失败分段每次完整重下，保留已完成分段。修改后，新启动或继续的任务采用新值。"))
        section(recovery, "完整分段重试", listOf(Parameter.FAILURE_LIMIT, Parameter.RETRY_DELAY, Parameter.COOLDOWN))
        recovery.addView(com.google.android.material.divider.MaterialDivider(context))
        recovery.addView(avoidSlowPeers)
        recovery.addView(switchWithHelp(refresh,
            "关闭后，清单恢复及候选源核验参数不可调整。已有清单地址用于获取最新分段地址，候选源经内容核验后才使用。"))
        section(recovery, "M3U8 清单恢复", listOf(Parameter.REFRESH_AFTER, Parameter.REFRESH_INTERVAL))
        section(limits, "分段并发限制", listOf(Parameter.GLOBAL, Parameter.HOST))
        section(timeouts, "请求超时", listOf(Parameter.IDLE, Parameter.CONNECT, Parameter.READ, Parameter.CALL,
            Parameter.PLAYLIST, Parameter.CANDIDATE_PROBE, Parameter.REGULAR_READ))
        timeouts.addView(settingAction("恢复并发上限、重试和超时参数默认值") {
            MaterialAlertDialogBuilder(context).setTitle("恢复下载参数默认值？")
                .setMessage("恢复分段并发上限、重试和超时参数；保留目录、常规及 M3U8 线程数等个人设置。")
                .setNegativeButton("取消", null).setPositiveButton("恢复") { _, _ ->
                    DownloadTuning.reset(context)
                    val tuning = DownloadTuning.current()
                    refresh.isChecked = tuning.automaticRefresh
                    avoidSlowPeers.isChecked = tuning.avoidSlowHlsPeers
                    refreshValues()
                }.show()
        })
        return DownloadControls(limits, recovery, timeouts)
    }

    private fun showAdReloadHint() {
        Toast.makeText(context, "刷新网页后应用广告拦截设置", Toast.LENGTH_SHORT).show()
    }

    private val historyExportPicker = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        settingsViewModel.writeExport(SettingsViewModel.ExportKind.HISTORY, uri, requireContext().applicationContext.contentResolver)
    }
    private val bookmarksExportPicker = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        settingsViewModel.writeExport(SettingsViewModel.ExportKind.BOOKMARKS, uri, requireContext().applicationContext.contentResolver)
    }

    private fun openExportPicker(launcher: androidx.activity.result.ActivityResultLauncher<String>, kind: SettingsViewModel.ExportKind) {
        val timestamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.ROOT).format(java.util.Date())
        try {
            launcher.launch("Cunying-${kind.label}-$timestamp.json")
        } catch (error: Exception) {
            settingsViewModel.exportPickerFailed(kind, error)
        }
    }

    private val videoFolderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        saveFolder(StorageLocations.VIDEO, uri)
    }
    private val imageFolderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        saveFolder(StorageLocations.IMAGE, uri)
    }
    private val audioFolderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        saveFolder(StorageLocations.AUDIO, uri)
    }
    private val otherFolderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        saveFolder(StorageLocations.OTHER, uri)
    }
    private val presetImageFolderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        saveFolder(StorageLocations.IMAGE, uri, preset = true)
    }
    private val presetBaseFolderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val context = context ?: return@registerForActivityResult
        if (saveFolder(StorageLocations.VIDEO, uri, preset = true) && view != null &&
            !StorageLocations.isPresetApplied(context, StorageLocations.IMAGE)) {
            presetImageFolderPicker.launch(StorageLocations.presetFolderPickerStart(StorageLocations.IMAGE))
        }
    }

    private fun saveFolder(kind: String, uri: Uri?, preset: Boolean = false): Boolean {
        val context = context ?: return false
        if (uri == null) return false
        return try {
            if (preset) {
                if (!StorageLocations.selectPreset(context, kind, uri)) {
                    Toast.makeText(context, getString(R.string.settings_select_preset_folder,
                        StorageLocations.presetFolderName(kind)), Toast.LENGTH_SHORT).show()
                    return false
                }
            } else {
                StorageLocations.select(context, kind, uri)
            }
            if (view != null) showStorageSettings()
            true
        } catch (error: Exception) {
            Toast.makeText(context, "无法使用此目录：${error.message}", Toast.LENGTH_LONG).show()
            false
        }
    }

    private fun showStorageSettings() {
        val panel = dataBinding.localStorageSettings
        panel.removeAllViews()
        val context = requireContext()
        val baseReady = StorageLocations.isPresetApplied(context, StorageLocations.VIDEO)
        val imagesReady = StorageLocations.isPresetApplied(context, StorageLocations.IMAGE)
        if (!baseReady || !imagesReady) {
            panel.addView(settingAction(getString(R.string.settings_use_preset_folders),
                getString(R.string.settings_preset_folders_summary, StorageLocations.presetFolderName(StorageLocations.VIDEO),
                    StorageLocations.presetFolderName(StorageLocations.IMAGE)), navigation = true) {
                if (baseReady) {
                    presetImageFolderPicker.launch(StorageLocations.presetFolderPickerStart(StorageLocations.IMAGE))
                } else {
                    presetBaseFolderPicker.launch(StorageLocations.presetFolderPickerStart(StorageLocations.VIDEO))
                }
            }, LinearLayout.LayoutParams(-1, -2))
        }
        for (category in DownloadKind.entries) {
            val kind = category.key
            val label = "${category.label}保存目录"
            panel.addView(settingAction(label, StorageLocations.description(requireContext(), kind), navigation = true) {
                    MaterialAlertDialogBuilder(requireContext()).setTitle(label)
                        .setItems(arrayOf("选择文件夹", "恢复默认目录")) { _, which ->
                            if (which == 0) {
                                val picker = when (category) {
                                    DownloadKind.VIDEO -> videoFolderPicker
                                    DownloadKind.IMAGE -> imageFolderPicker
                                    DownloadKind.AUDIO -> audioFolderPicker
                                    DownloadKind.OTHER -> otherFolderPicker
                                }
                                picker.launch(StorageLocations.tree(requireContext(), kind)
                                    ?: StorageLocations.presetFolderPickerStart(kind))
                            } else {
                                StorageLocations.select(requireContext(), kind, null)
                                showStorageSettings()
                            }
                        }.show()
            }, LinearLayout.LayoutParams(-1, -2))
        }
        panel.addView(settingNote("四类文件可选同一个目录，也可分别保存。更改目录后，新任务使用新位置。音频未单独选择时沿用视频目录。"))
    }

    private fun showPartialCleanup() {
        viewLifecycleOwner.lifecycleScope.launch {
            val eligible = mainActivity.progressViewModel.maintenanceTasks().filter { !com.myAllVideoBrowser.util.DownloadCancellation.contains(requireContext(), it.id) && it.downloadStatus in setOf(
                com.myAllVideoBrowser.util.downloaders.generic_downloader.models.VideoTaskState.PAUSE,
                com.myAllVideoBrowser.util.downloaders.generic_downloader.models.VideoTaskState.ERROR,
                com.myAllVideoBrowser.util.downloaders.generic_downloader.models.VideoTaskState.ENOSPC) }
            if (!isAdded) return@launch
            if (eligible.isEmpty()) {
                Toast.makeText(context, "没有可清理断点的暂停或失败任务", Toast.LENGTH_SHORT).show(); return@launch
            }
            val selected = BooleanArray(eligible.size)
            MaterialAlertDialogBuilder(requireContext()).setTitle("选择暂停或失败任务")
                .setMultiChoiceItems(eligible.map { it.title }.toTypedArray(), selected) { _, index, checked -> selected[index] = checked }
                .setPositiveButton("下一步") { _, _ ->
                    val ids = eligible.filterIndexed { index, _ -> selected[index] }.map { it.id }.toSet()
                    if (ids.isNotEmpty()) MaterialAlertDialogBuilder(requireContext()).setTitle("清理 ${ids.size} 个任务的断点？")
                        .setMessage("任务记录保留，但已下载的分段会删除。之后需要从头下载；已完成的视频、图片不受影响。")
                        .setPositiveButton("清理断点") { _, _ ->
                            mainActivity.progressViewModel.discardPartialTasks(ids) { bytes ->
                                Toast.makeText(context, "已释放 ${FileUtil.getFileSizeReadable(bytes.toDouble())}", Toast.LENGTH_LONG).show()
                            }
                        }.setNegativeButton("取消", null).show()
                }.setNegativeButton("取消", null).show()
        }
    }

    private val pickHistoryFileLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            result.data?.data?.let { uri ->
                try {
                    val jsonString = context?.contentResolver?.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    if (jsonString != null) {
                        val type = object : TypeToken<List<HistoryItem>>() {}.type
                        val items: List<HistoryItem> = Gson().fromJson(jsonString, type)
                        settingsViewModel.importHistory(items)
                    } else {
                        Toast.makeText(context, R.string.history_imported_error, Toast.LENGTH_SHORT).show()
                    }
                } catch (e: Throwable) {
                    com.myAllVideoBrowser.util.AppLogger.stackTrace(e)
                    Toast.makeText(context, R.string.history_imported_error, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private val pickBookmarksFileLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val uri = result.data?.data
            if (uri != null) {
                settingsViewModel.importBookmarks(uri, requireContext().applicationContext.contentResolver)
            } else {
                Toast.makeText(context, R.string.bookmarks_imported_error, Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        settingsViewModel = mainActivity.settingsViewModel
        dataBinding = FragmentSettingsBinding.inflate(inflater, container, false)
        dataBinding.viewModel = settingsViewModel
        dataBinding.lifecycleOwner = viewLifecycleOwner

        ViewCompat.setOnApplyWindowInsetsListener(dataBinding.root) { v, insets ->
            // MainActivity already insets the overlay container and bottom controls.
            v.setPadding(0, 0, 0, 0)
            dataBinding.bottomBar.setPadding(0, 0, 0, 0)
            insets
        }

        return dataBinding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        organizeSettings()
        showStorageSettings()
        setupHelpButtons()
        handleUIEvents()

        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner) {
            settingsBack()
        }

        dataBinding.toolbar.setNavigationOnClickListener {
            settingsBack()
        }

        settingsViewModel.start()

        if (savedInstanceState?.containsKey(STATE_PAGE) == true) {
            settingsPage = savedInstanceState.getString(STATE_PAGE)
            mainScroll = savedInstanceState.getInt(STATE_MAIN_SCROLL)
        }
        // The scroll view restores its own position after the saved panel is visible.
        showSettingsPage(settingsPage)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(STATE_PAGE, settingsPage)
        outState.putInt(STATE_MAIN_SCROLL, mainScroll)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroyView() {
        settingObservers.forEach { (state, observer) -> state.removeOnPropertyChangedCallback(observer) }
        settingObservers.clear()
        settingsViewModel.stop()

        valueDialog?.dismiss(); valueDialog = null
        valueObservers.forEach { (state, observer) -> state.removeOnPropertyChangedCallback(observer) }
        valueObservers.clear(); valueRefreshers.clear(); settingPages.clear()
        super.onDestroyView()
    }

    private fun openImportPicker(launcher: androidx.activity.result.ActivityResultLauncher<Intent>, error: Int) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/json", "text/plain", "application/octet-stream", "*/*"))
        }
        try { launcher.launch(intent) } catch (_: Exception) {
            try { launcher.launch(Intent(Intent.ACTION_GET_CONTENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"
            }) } catch (_: Exception) { Toast.makeText(context, error, Toast.LENGTH_SHORT).show() }
        }
    }

    private fun handleUIEvents() {
        settingsViewModel.clearCookiesEvent.observe(viewLifecycleOwner) {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.settings_clear_browser_cookies)
                .setMessage("清除 Cookie 后，已登录的网站可能需要重新登录。")
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok) { _, _ -> systemUtil.clearCookies(context) }
                .show()
        }
        settingsViewModel.exportHistoryEvent.observe(viewLifecycleOwner) {
            openExportPicker(historyExportPicker, SettingsViewModel.ExportKind.HISTORY)
        }
        settingsViewModel.exportResultEvent.observe(viewLifecycleOwner) { result ->
            val message = if (result.error == null) "${result.kind.label}已导出" +
                result.fileName.takeIf { it.isNotBlank() }?.let { "：$it" }.orEmpty()
                else "${result.kind.label}导出失败：${result.error}"
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        }
        settingsViewModel.openImportHistoryEvent.observe(viewLifecycleOwner) {
            openImportPicker(pickHistoryFileLauncher, R.string.history_imported_error)
        }
        settingsViewModel.importHistoryEvent.observe(viewLifecycleOwner) { success ->
            val msg = if (success == true) {
                mainActivity.historyViewModel.loadHistory()
                R.string.history_imported_success
            } else {
                R.string.history_imported_error
            }
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        }
        settingsViewModel.exportBookmarksEvent.observe(viewLifecycleOwner) {
            openExportPicker(bookmarksExportPicker, SettingsViewModel.ExportKind.BOOKMARKS)
        }
        settingsViewModel.openImportBookmarksEvent.observe(viewLifecycleOwner) {
            openImportPicker(pickBookmarksFileLauncher, R.string.bookmarks_imported_error)
        }
        settingsViewModel.importBookmarksEvent.observe(viewLifecycleOwner) { result ->
            val count = result.count
            val msg = when {
                result.error != null -> getString(result.error)
                count == 0 -> getString(R.string.bookmarks_import_no_new)
                count != null -> {
                    mainActivity.mainViewModel.loadBookmarks()
                    getString(R.string.bookmarks_import_count, count)
                }
                else -> getString(R.string.bookmarks_imported_error)
            }
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        }
        settingsViewModel.openVideoFolderEvent.observe(viewLifecycleOwner) {
            intentUtil.openVideoFolder(context, fileUtil.folderDir.path)
        }
        settingsViewModel.openAdBlockSettingsEvent.observe(viewLifecycleOwner) {
            parentFragmentManager.beginTransaction()
                .replace(R.id.fragment_container_view, AdBlockSettingsFragment.newInstance())
                .addToBackStack(null)
                .commit()
        }
    }

    private fun showDownloadWarningDialog(context: Context) {
        MaterialAlertDialogBuilder(context)
            .setTitle("多线程下载提示")
            .setMessage("部分服务器不支持可靠的分段请求。如果出现下载失败、文件损坏或无法播放，可将常规线程数调回 1 后重试。")
            .setPositiveButton(R.string.ok) { dialog, _ ->
                dialog.dismiss()
            }
            .show()
    }

    private fun showExplanationDialog(titleResId: Int, messageResId: Int) {
        showExplanationDialog(getString(titleResId), getString(messageResId))
    }

    private fun showExplanationDialog(title: CharSequence, explanation: CharSequence) {
        context?.let { ctx ->
            MaterialAlertDialogBuilder(ctx)
                .setTitle(title)
                .setMessage(explanation)
                .setPositiveButton(R.string.ok) { dialog, _ ->
                    dialog.dismiss()
                }
                .show()
        }
    }

    private fun setupHelpButtons() {
        dataBinding.btnHelpInterruptIntercepted.setOnClickListener {
            showExplanationDialog(R.string.is_interrupt_intrecepted_resources, R.string.setting_explanation_interrupt_intercepted)
        }
        dataBinding.btnHelpFindVideosByUrl.setOnClickListener {
            showExplanationDialog(R.string.find_videos_by_url, R.string.setting_explanation_find_videos_by_url)
        }
        dataBinding.btnHelpForceStreamDetection.setOnClickListener {
            showExplanationDialog(R.string.force_stream_detection, R.string.setting_explanation_force_stream_detection)
        }
        dataBinding.btnHelpUseLegacyM3u8Detection.setOnClickListener {
            showExplanationDialog(R.string.use_legacy_m3u8_detection, R.string.setting_explanation_use_legacy_m3u8_detection)
        }
        dataBinding.btnHelpDownloadSubtitles.setOnClickListener {
            showExplanationDialog(R.string.download_subtitles, R.string.setting_explanation_download_subtitles)
        }
        dataBinding.btnHelpForceStreamDownloading.setOnClickListener {
            showExplanationDialog(R.string.force_stream_downloading, R.string.setting_explanation_force_stream_downloading)
        }
        dataBinding.btnHelpAlwaysRemuxRegular.setOnClickListener {
            showExplanationDialog(R.string.is_always_remux_regular_downloads, R.string.setting_explanation_always_remux_regular)
        }
        dataBinding.btnHelpRemuxOnlyLive.setOnClickListener {
            showExplanationDialog(R.string.is_remux_only_live_regular_downloads, R.string.setting_explanation_remux_only_live)
        }
        dataBinding.btnHelpRegularThreads.setOnClickListener {
            showExplanationDialog(R.string.regular_threads_count, R.string.setting_explanation_regular_threads)
        }
        dataBinding.btnHelpM3u8Threads.setOnClickListener {
            showExplanationDialog(R.string.m3u8_threads_count, R.string.setting_explanation_m3u8_threads)
        }
        dataBinding.btnHelpDownloadsLocation.setOnClickListener {
            showExplanationDialog(R.string.downloads_location, R.string.setting_explanation_downloads_location)
        }
    }
}
