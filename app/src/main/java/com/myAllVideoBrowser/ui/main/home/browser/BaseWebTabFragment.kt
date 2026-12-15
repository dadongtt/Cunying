package com.myAllVideoBrowser.ui.main.home.browser

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.view.Gravity
import android.view.View
import android.widget.Toast
import androidx.appcompat.widget.PopupMenu
import androidx.core.app.ShareCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePaddingRelative
import androidx.databinding.Observable
import androidx.fragment.app.FragmentContainerView
import androidx.fragment.app.FragmentTransaction
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.myAllVideoBrowser.BuildConfig
import com.myAllVideoBrowser.R
import com.myAllVideoBrowser.ui.main.base.BaseFragment
import com.myAllVideoBrowser.ui.main.bookmarks.BookmarksFragment
import com.myAllVideoBrowser.ui.main.help.HelpFragment
import com.myAllVideoBrowser.ui.main.history.HistoryFragment
import com.myAllVideoBrowser.ui.main.home.MainActivity
import com.myAllVideoBrowser.ui.main.home.browser.detectedVideos.DetectionLogsFragment
import com.myAllVideoBrowser.ui.main.proxies.ProxiesFragment
import com.myAllVideoBrowser.ui.main.settings.adblock.AdBlockSettingsFragment
import com.myAllVideoBrowser.util.AppLogger
import com.myAllVideoBrowser.util.SharedPrefHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import javax.inject.Inject
import com.myAllVideoBrowser.util.proxy_utils.CustomProxyController
import com.myAllVideoBrowser.util.proxy_utils.OkHttpProxyClient
import com.myAllVideoBrowser.util.proxy_utils.proxy_manager.ProxyManager
import androidx.core.net.toUri


abstract class BaseWebTabFragment : BaseFragment() {
    @Inject
    lateinit var customProxyController: CustomProxyController

    @Inject
    lateinit var okHttpProxyClient: OkHttpProxyClient

    @Inject
    lateinit var mainActivity: MainActivity

    @Inject
    lateinit var sharedPrefHelper: SharedPrefHelper

    abstract fun shareWebLink()
    abstract fun bookmarkCurrentUrl()

    fun buildWebTabMenu(browserMenu: View, isHomeTab: Boolean) { browserMenu.visibility = View.GONE }
    fun showPopupMenu() { mainActivity.showShortcutMenu() }

    protected fun bindBrowserMuteIndicator(field: View, indicator: View) {
        val normalPadding = field.paddingEnd
        val muteSpace = resources.getDimensionPixelSize(R.dimen.browser_mute_end_inset)
        viewLifecycleOwner.lifecycleScope.launch {
            sharedPrefHelper.browserMuted.collect { muted ->
                indicator.isVisible = muted
                field.updatePaddingRelative(end = normalPadding + if (muted) muteSpace else 0)
            }
        }
    }

    private fun currentPageWebView(): android.webkit.WebView? {
        val browser = mainActivity.mainViewModel.browserServicesProvider ?: return null
        return browser.getTabsListChangeEvent().get()
            ?.getOrNull(browser.getCurrentTabIndex().get())?.getWebView()
    }

    fun copyCurrentUrl() {
        val browser = mainActivity.mainViewModel.browserServicesProvider ?: return
        val page = browser.getTabsListChangeEvent().get()?.getOrNull(browser.getCurrentTabIndex().get()) ?: return
        val url = page.getWebView()?.url ?: page.getUrl()
        if (!url.startsWith("http")) return
        (requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
            .setPrimaryClip(ClipData.newPlainText("网页地址", url))
        if (android.os.Build.VERSION.SDK_INT < 33) Toast.makeText(context, "网址已复制", Toast.LENGTH_SHORT).show()
    }

    fun performSettingsAction(action: Int) {
        when (action) {
            R.id.history_screen_menu_item -> navigateToHistory()
            R.id.bookmarks_list -> navigateToBookMarks()
            R.id.bookmark -> bookmarkCurrentUrl()
            R.id.share_link -> shareWebLink()
            R.id.copy_url -> copyCurrentUrl()
            R.id.site_adblock_pause -> {
                val webView = currentPageWebView()
                val settings = mainActivity.settingsViewModel
                val host = settings.adBlockHost(webView?.url)
                if (webView != null && host.isNotEmpty()) {
                    settings.setAdBlockPausedForHost(host, !settings.isAdBlockPausedForHost(host))
                    webView.reload()
                }
            }
            R.id.adblock_settings -> navigateToAdBlockSettings()
            R.id.desktop_mode -> setIsDesktop(mainActivity.settingsViewModel.isDesktopMode.get())
            R.id.detection_logs -> navigateToDetectionLogs()
            R.id.proxies -> navigateToProxies()
            R.id.help -> navigateToHelp()
            R.id.about -> showAboutDialog()
        }
    }

    open fun setIsDesktop(isDesktop: Boolean) {
        mainActivity.settingsViewModel.setIsDesktopMode(isDesktop)

        val text = if (isDesktop) {
            requireContext().getString(R.string.desktop_mode_on)
        } else {
            requireContext().getString(R.string.desktop_mode_off)
        }

        Toast.makeText(requireContext(), text, Toast.LENGTH_SHORT).show()
    }

    private fun showAboutDialog() {
        MaterialAlertDialogBuilder(requireContext()).setTitle("关于${getString(R.string.app_name)}")
            .setMessage("${getString(R.string.app_name)} · ${BuildConfig.VERSION_NAME}" +
                "\n本地自用版，通过安装本地 APK 覆盖升级。" +
                "\nyt-dlp 解析组件可在「设置 → 诊断与维护」单独更新。")
            .setPositiveButton(R.string.ok, null)
            .setNeutralButton("开源许可与致谢") { _, _ -> showOpenSourceNotices() }.show()
    }

    private fun showOpenSourceNotices() {
        MaterialAlertDialogBuilder(requireContext()).setTitle("开源许可与致谢")
            .setMessage("存影浏览器基于 SuperX Video Downloader 开发。\n" +
                "原项目：alexch33/super-video-downloader\n" +
                "保留原项目的 GPL 3.0 许可证及来源署名。\n\n" +
                "应用使用 Android System WebView、AndroidX、Material Components、yt-dlp、FFmpeg、" +
                "OkHttp、Glide、Rust adblock、Go 网络组件等开源软件。各组件及依赖的版权和许可证归其原作者所有；" +
                "源码中的第三方许可证和版权声明予以保留。")
            .setPositiveButton(R.string.ok, null)
            .setNeutralButton("GPL 3.0 原文") { _, _ ->
                val license = requireContext().assets.open("licenses/GPL-3.0.txt").bufferedReader().use { it.readText() }
                MaterialAlertDialogBuilder(requireContext()).setTitle("GNU GPL 3.0")
                    .setMessage(license).setPositiveButton(R.string.ok, null).show()
            }
            .setNegativeButton("上游项目源码") { _, _ ->
                startActivity(Intent(Intent.ACTION_VIEW, "https://github.com/alexch33/super-video-downloader".toUri()))
            }.show()
    }

    private fun navigateToHistory() {
        try {
            val currentFragment = this
            val activityFragmentContainer =
                currentFragment.activity?.findViewById<FragmentContainerView>(R.id.fragment_container_view)
            activityFragmentContainer?.let {
                val transaction =
                    currentFragment.requireActivity().supportFragmentManager.beginTransaction()
                transaction.add(it.id, HistoryFragment.newInstance())
                transaction.addToBackStack("history")
                transaction.setTransition(FragmentTransaction.TRANSIT_NONE)
                transaction.commit()
            }
        } catch (e: ClassCastException) {
            AppLogger.d("Can't get the fragment manager with this")
        }
    }

    fun shareLink(url: String?) {
        ShareCompat.IntentBuilder(mainActivity).setType("text/plain").setChooserTitle("Share Link")
            .setText(url).startChooser()
    }

    protected open fun navigateToDetectionLogs() {
        try {
            val currentFragment = this
            val activityFragmentContainer =
                currentFragment.activity?.findViewById<FragmentContainerView>(R.id.fragment_container_view)
            activityFragmentContainer?.let {
                val transaction =
                    currentFragment.requireActivity().supportFragmentManager.beginTransaction()
                transaction.add(it.id, DetectionLogsFragment.newInstance())
                transaction.addToBackStack("detection_logs")
                transaction.setTransition(FragmentTransaction.TRANSIT_NONE)
                transaction.commit()
            }
        } catch (_: ClassCastException) {
            AppLogger.d("Can't get the fragment manager with this")
        }
    }

    protected fun navigateToAdBlockSettings() {
        try {
            val currentFragment = this
            val activityFragmentContainer =
                currentFragment.activity?.findViewById<FragmentContainerView>(R.id.fragment_container_view)
            activityFragmentContainer?.let {
                val transaction =
                    currentFragment.requireActivity().supportFragmentManager.beginTransaction()
                transaction.add(it.id, AdBlockSettingsFragment.newInstance())
                transaction.addToBackStack("adblock_settings")
                transaction.setTransition(FragmentTransaction.TRANSIT_NONE)
                transaction.commit()
            }
        } catch (e: ClassCastException) {
            AppLogger.d("Can't get the fragment manager with this")
        }
    }

    private fun navigateToProxies() {
        try {
            val currentFragment = this
            val activityFragmentContainer =
                currentFragment.activity?.findViewById<FragmentContainerView>(R.id.fragment_container_view)
            activityFragmentContainer?.let {
                val transaction =
                    currentFragment.requireActivity().supportFragmentManager.beginTransaction()
                transaction.add(it.id, ProxiesFragment.newInstance())
                transaction.addToBackStack("proxies")
                transaction.setTransition(FragmentTransaction.TRANSIT_NONE)
                transaction.commit()
            }
        } catch (e: ClassCastException) {
            AppLogger.d("Can't get the fragment manager with this")
        }
    }

    fun navigateToHelp() {
        try {
            val currentFragment = this
            val activityFragmentContainer =
                currentFragment.activity?.findViewById<FragmentContainerView>(R.id.fragment_container_view)
            activityFragmentContainer?.let {
                val transaction =
                    currentFragment.requireActivity().supportFragmentManager.beginTransaction()
                transaction.add(it.id, HelpFragment.newInstance())
                transaction.addToBackStack("help")
                transaction.setTransition(FragmentTransaction.TRANSIT_NONE)
                transaction.commit()
            }
        } catch (e: ClassCastException) {
            AppLogger.d("Can't get the fragment manager with this")
        }
    }

    private fun navigateToBookMarks() {
        try {
            val currentFragment = this
            val activityFragmentContainer =
                currentFragment.activity?.findViewById<FragmentContainerView>(R.id.fragment_container_view)
            activityFragmentContainer?.let {
                val transaction =
                    currentFragment.requireActivity().supportFragmentManager.beginTransaction()
                transaction.add(it.id, BookmarksFragment.newInstance())
                transaction.addToBackStack("bookmarks")
                transaction.setTransition(FragmentTransaction.TRANSIT_NONE)
                transaction.commit()
            }
        } catch (e: ClassCastException) {
            AppLogger.d("Can't get the fragment manager with this")
        }
    }
}
