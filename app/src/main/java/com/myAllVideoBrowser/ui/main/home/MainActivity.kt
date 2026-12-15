package com.myAllVideoBrowser.ui.main.home

import android.Manifest
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.Window
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.databinding.DataBindingUtil
import androidx.databinding.Observable
import androidx.lifecycle.ViewModelProvider
import androidx.viewpager2.widget.ViewPager2
import com.myAllVideoBrowser.DLApplication
import com.myAllVideoBrowser.R
import com.myAllVideoBrowser.databinding.ActivityMainBinding
import com.myAllVideoBrowser.ui.component.adapter.MainAdapter
import com.myAllVideoBrowser.ui.main.base.BaseActivity
import com.myAllVideoBrowser.ui.main.home.browser.BrowserListener
import com.myAllVideoBrowser.ui.main.history.HistoryViewModel
import com.myAllVideoBrowser.ui.main.progress.ProgressViewModel
import com.myAllVideoBrowser.ui.main.proxies.ProxiesViewModel
import com.myAllVideoBrowser.ui.main.settings.SettingsViewModel
import com.myAllVideoBrowser.util.AppLogger
import com.myAllVideoBrowser.util.SharedPrefHelper
import com.myAllVideoBrowser.util.QuickAction
import com.myAllVideoBrowser.util.WebViewAudio
import com.myAllVideoBrowser.ui.component.ShortcutMenuSheet
import com.myAllVideoBrowser.ui.main.settings.SettingsTools
import com.myAllVideoBrowser.util.downloaders.generic_downloader.models.VideoTaskState
import com.myAllVideoBrowser.util.downloaders.youtubedl_downloader.YoutubeDlDownloaderWorker
import com.myAllVideoBrowser.util.fragment.FragmentFactory
import javax.inject.Inject

//@OpenForTesting
class MainActivity : BaseActivity() {

    @Inject
    lateinit var fragmentFactory: FragmentFactory

    @Inject
    lateinit var viewModelFactory: ViewModelProvider.Factory

    @Inject
    lateinit var sharedPrefHelper: SharedPrefHelper

    lateinit var mainViewModel: MainViewModel

    lateinit var progressViewModel: ProgressViewModel

    lateinit var proxiesViewModel: ProxiesViewModel

    lateinit var settingsViewModel: SettingsViewModel

    lateinit var historyViewModel: HistoryViewModel

    private lateinit var dataBinding: ActivityMainBinding

    private lateinit var mainAdapter: MainAdapter

    private var browserNavigationListener: BrowserListener? = null
    private var exitDialog: androidx.appcompat.app.AlertDialog? = null
    private var shortcutMenu: ShortcutMenuSheet? = null
    lateinit var settingsTools: SettingsTools
        private set

    /** Remove the settings entry together with any settings subpages, keeping the live browser. */
    fun openSettings() {
        if (supportFragmentManager.isStateSaved) return
        dismissSettings()
        supportFragmentManager.beginTransaction()
            .add(R.id.fragment_container_view,
                com.myAllVideoBrowser.ui.main.settings.SettingsFragment.newInstance(), "settings")
            .addToBackStack("settings").commit()
    }

    fun showShortcutMenu(startEditing: Boolean = false) {
        if (isFinishing || isDestroyed || supportFragmentManager.isStateSaved || shortcutMenu?.isShowing == true) return
        shortcutMenu = ShortcutMenuSheet(this, sharedPrefHelper, ::shortcutState,
            { openSettings() }, ::performShortcut, ::applyToolLayout, startEditing).also { menu ->
            menu.setOnDismissListener { if (shortcutMenu === menu) shortcutMenu = null }
            menu.show()
        }
    }

    private fun currentPage() = mainViewModel.browserServicesProvider?.let { browser ->
        browser.getTabsListChangeEvent().get()?.getOrNull(browser.getCurrentTabIndex().get())
    }

    private fun shortcutState(action: QuickAction): ShortcutMenuSheet.State {
        val page = currentPage()
        val pageActive = mainViewModel.currentItem.get() == 0 && page != null && !page.isHome() && !page.isStartPage()
        val settings = settingsViewModel
        val host = if (pageActive) settings.adBlockHost(page?.getWebView()?.url ?: page?.getUrl()) else ""
        return when (action) {
            QuickAction.BOOKMARK, QuickAction.REFRESH, QuickAction.COPY, QuickAction.SHARE -> ShortcutMenuSheet.State(pageActive && host.isNotEmpty())
            QuickAction.DARK -> ShortcutMenuSheet.State(!settings.isAutoDarkMode.get(), settings.isDarkMode.get(),
                if (settings.isAutoDarkMode.get()) "深色·跟随系统" else null)
            QuickAction.BROWSER_MUTE -> {
                val muted = sharedPrefHelper.browserMuted.value
                val title = when {
                    WebViewAudio.supported && muted -> R.string.browser_audio_unmute
                    WebViewAudio.supported -> R.string.browser_audio_mute
                    muted -> R.string.browser_internal_player_unmute
                    else -> R.string.browser_internal_player_mute
                }
                ShortcutMenuSheet.State(checked = muted, title = getString(title),
                    icon = if (muted) R.drawable.player_volume_off else R.drawable.player_volume_on)
            }
            QuickAction.LOCK_PORTRAIT -> ShortcutMenuSheet.State(checked = settings.isLockPortrait.get())
            QuickAction.ADBLOCK -> ShortcutMenuSheet.State(checked = settings.isAdBlockOn.get())
            QuickAction.SITE_ADBLOCK -> ShortcutMenuSheet.State(pageActive && host.isNotEmpty() && settings.isAdBlockOn.get(),
                settings.isAdBlockPausedForHost(host), if (settings.isAdBlockPausedForHost(host)) "恢复本站拦截" else null)
            QuickAction.DESKTOP -> ShortcutMenuSheet.State(pageActive, settings.isDesktopMode.get())
            QuickAction.PAGE_CLEAN -> ShortcutMenuSheet.State(settings.isAdBlockOn.get(), settings.isPageAdCleanupEnabled.get())
            QuickAction.PREROLL -> ShortcutMenuSheet.State(settings.isAdBlockOn.get(), settings.isPrerollSkipEnabled.get())
            QuickAction.PROXY -> ShortcutMenuSheet.State(com.myAllVideoBrowser.util.proxy_utils.proxy_manager.ProxyManager.isProxySupported())
            QuickAction.TABS -> ShortcutMenuSheet.State(mainViewModel.isWebViewAvailable.get())
            QuickAction.HOME -> ShortcutMenuSheet.State(mainViewModel.isWebViewAvailable.get())
            QuickAction.BACK -> ShortcutMenuSheet.State(mainViewModel.currentItem.get() == 0 && mainViewModel.browserServicesProvider?.canNavigateBack() == true)
            QuickAction.FORWARD -> ShortcutMenuSheet.State(mainViewModel.currentItem.get() == 0 && mainViewModel.browserServicesProvider?.canNavigateForward() == true)
            else -> ShortcutMenuSheet.State()
        }
    }

    private fun showBrowser() {
        dismissOverlayScreens()
        if (mainViewModel.isWebViewAvailable.get()) mainViewModel.currentItem.set(0)
    }

    private fun dismissOverlayScreens() {
        val manager = supportFragmentManager
        if (manager.isStateSaved) return
        manager.executePendingTransactions()
        if (manager.backStackEntryCount > 0) manager.popBackStackImmediate(null, androidx.fragment.app.FragmentManager.POP_BACK_STACK_INCLUSIVE)
    }

    private fun showWindows() {
        // From another screen the window's last frame still shows that screen.
        val capturePreview = mainViewModel.currentItem.get() == 0 && supportFragmentManager.backStackEntryCount == 0
        showBrowser()
        mainViewModel.openNavDrawerEvent.postValue(capturePreview)
    }

    private fun showHomePage() { showBrowser(); mainViewModel.browserServicesProvider?.showHome() }

    private fun toggleDownloadsPage() {
        if (mainViewModel.currentItem.get() == 1 && mainViewModel.isWebViewAvailable.get()) showBrowser()
        else {
            dismissOverlayScreens()
            mainViewModel.currentItem.set(1)
            mainViewModel.requestVideoListTop()
        }
    }

    private fun performShortcut(action: QuickAction) {
        if (!shortcutState(action).enabled) return
        val browser = mainViewModel.browserServicesProvider
        when (action) {
            QuickAction.BOOKMARKS -> browser?.performMenuAction(R.id.bookmarks_list)
            QuickAction.HISTORY -> browser?.performMenuAction(R.id.history_screen_menu_item)
            QuickAction.VIDEOS -> {
                dismissOverlayScreens(); mainViewModel.currentItem.set(1)
                mainViewModel.downloadFilterEvent.value = com.myAllVideoBrowser.util.downloaders.DownloadKind.VIDEO
            }
            QuickAction.CLEAN -> settingsTools.showCacheManagement()
            QuickAction.BOOKMARK -> browser?.performMenuAction(R.id.bookmark)
            QuickAction.REFRESH -> browserNavigationListener?.onBrowserReloadClicked()
                ?: currentPage()?.getWebView()?.reload()
            QuickAction.DARK -> settingsViewModel.setIsDarkMode(!settingsViewModel.isDarkMode.get())
            QuickAction.BROWSER_MUTE -> {
                val muted = !sharedPrefHelper.browserMuted.value
                sharedPrefHelper.setBrowserMuted(muted)
                updateBrowserNavigationButtons()
            }
            QuickAction.ADBLOCK -> {
                settingsViewModel.setIsAdBlockOn(!settingsViewModel.isAdBlockOn.get()); adReloadHint()
            }
            QuickAction.EXIT -> requestBrowserExit()
            QuickAction.COPY -> browser?.performMenuAction(R.id.copy_url)
            QuickAction.SHARE -> browser?.performMenuAction(R.id.share_link)
            QuickAction.TABS -> showWindows()
            QuickAction.SITE_ADBLOCK -> browser?.performMenuAction(R.id.site_adblock_pause)
            QuickAction.AD_RULES -> browser?.performMenuAction(R.id.adblock_settings)
            QuickAction.DESKTOP -> {
                settingsViewModel.setIsDesktopMode(!settingsViewModel.isDesktopMode.get())
                browser?.performMenuAction(R.id.desktop_mode)
            }
            QuickAction.PAGE_CLEAN -> {
                settingsViewModel.setPageAdCleanupEnabled(!settingsViewModel.isPageAdCleanupEnabled.get()); adReloadHint()
            }
            QuickAction.PREROLL -> {
                settingsViewModel.setPrerollSkipEnabled(!settingsViewModel.isPrerollSkipEnabled.get()); adReloadHint()
            }
            QuickAction.PROXY -> browser?.performMenuAction(R.id.proxies)
            QuickAction.DETECTION -> browser?.performMenuAction(R.id.detection_logs)
            QuickAction.EXPORT -> settingsTools.exportDiagnostics(capturePage = true)
            QuickAction.LOGS -> settingsTools.showLogMode()
            QuickAction.HELP -> browser?.performMenuAction(R.id.help)
            QuickAction.ABOUT -> browser?.performMenuAction(R.id.about)
            QuickAction.HOME -> showHomePage()
            QuickAction.BACK -> browser?.navigateBack()
            QuickAction.FORWARD -> browser?.navigateForward()
            QuickAction.DOWNLOADS -> toggleDownloadsPage()
            QuickAction.ARRANGE -> showShortcutMenu(startEditing = true)
            QuickAction.LOCK_PORTRAIT -> settingsViewModel.setIsLockPortrait(!settingsViewModel.isLockPortrait.get())
        }
    }

    private fun adReloadHint() { Toast.makeText(this, "刷新网页后生效", Toast.LENGTH_SHORT).show() }

    private fun androidx.fragment.app.FragmentManager.hasSettingsOnBackStack(): Boolean =
        (0 until backStackEntryCount).any { getBackStackEntryAt(it).name == "settings" }

    private fun dismissSettings(): Boolean {
        val manager = supportFragmentManager
        if (manager.isStateSaved) return false
        manager.executePendingTransactions()
        if (!manager.hasSettingsOnBackStack()) return false
        return manager.popBackStackImmediate("settings", androidx.fragment.app.FragmentManager.POP_BACK_STACK_INCLUSIVE)
    }

    internal fun requestBrowserExit() {
        if (exitDialog?.isShowing == true) return
        if (!sharedPrefHelper.isConfirmExitEnabled()) {
            finish()
            return
        }
        exitDialog = com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(R.string.exit_browser)
            .setMessage(R.string.exit_browser_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.exit_browser_confirm) { _, _ -> finish() }
            .setOnDismissListener { exitDialog = null }
            .show()
    }

    fun setBrowserNavigationListener(listener: BrowserListener) {
        browserNavigationListener = listener
        updateBrowserNavigationButtons()
    }

    fun clearBrowserNavigationListener(listener: BrowserListener) {
        if (browserNavigationListener === listener) {
            browserNavigationListener = null
            updateBrowserNavigationButtons()
        }
    }

    private data class NavigationCell(
        val action: QuickAction?,
        val button: com.google.android.material.button.MaterialButton,
        var tabCount: Int = -1,
        var stateIcon: Int? = null,
    )
    private val navigationCells = mutableListOf<NavigationCell>()
    private val observedShortcutStates = mutableListOf<Observable>()
    private val shortcutStateObserver = object : Observable.OnPropertyChangedCallback() {
        override fun onPropertyChanged(sender: Observable?, propertyId: Int) {
            dataBinding.root.post { if (!isDestroyed) updateBrowserNavigationButtons() }
        }
    }

    fun updateBrowserNavigationButtons() {
        if (!::dataBinding.isInitialized || !::settingsViewModel.isInitialized) return
        val primary = com.google.android.material.color.MaterialColors.getColor(dataBinding.root, androidx.appcompat.R.attr.colorPrimary)
        val normal = com.google.android.material.color.MaterialColors.getColor(dataBinding.root, com.google.android.material.R.attr.colorOnSurface)
        val selected = com.google.android.material.color.MaterialColors.getColor(dataBinding.root, com.google.android.material.R.attr.colorSecondaryContainer)
        navigationCells.forEach { cell ->
            val state = cell.action?.let(::shortcutState) ?: ShortcutMenuSheet.State()
            val checked = state.checked == true || cell.action == QuickAction.DOWNLOADS && mainViewModel.currentItem.get() == 1
            cell.button.isEnabled = cell.action == null || state.enabled
            cell.button.alpha = if (state.enabled) 1f else .35f
            cell.button.iconTint = android.content.res.ColorStateList.valueOf(if (checked) primary else normal)
            cell.button.backgroundTintList = android.content.res.ColorStateList.valueOf(if (checked) selected else android.graphics.Color.TRANSPARENT)
            state.icon?.takeIf { it != cell.stateIcon }?.let {
                cell.button.setIconResource(it)
                cell.stateIcon = it
            }
            if (cell.action == QuickAction.TABS) {
                val count = mainViewModel.browserServicesProvider?.getTabsListChangeEvent()?.get().orEmpty().size.coerceAtLeast(1)
                if (cell.tabCount != count) {
                    cell.button.icon = com.myAllVideoBrowser.ui.component.TabCountDrawable(count)
                    cell.tabCount = count
                }
                cell.button.contentDescription = "窗口，共 $count 个"
            } else cell.button.contentDescription = state.title ?: cell.action?.title ?: "快捷菜单"
            cell.button.tooltipText = cell.button.contentDescription
        }
    }

    private fun applyToolLayout() {
        navigationCells.clear()
        dataBinding.browserActions.removeAllViews()
        val actions = sharedPrefHelper.getToolLayout().navigation
        for (index in 0..com.myAllVideoBrowser.util.ToolLayout.SLOTS) {
            val menu = index == com.myAllVideoBrowser.util.ToolLayout.SLOTS
            val action = actions.getOrNull(index)
            val button = layoutInflater.inflate(R.layout.item_bottom_action, dataBinding.browserActions, false)
                as com.google.android.material.button.MaterialButton
            if (!menu && action == null) {
                button.visibility = android.view.View.INVISIBLE
                button.isEnabled = false
                button.importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
            } else {
                button.setIconResource(action?.icon ?: R.drawable.menu_24px)
                button.setOnClickListener { if (menu) showShortcutMenu() else action?.let(::performShortcut) }
                navigationCells.add(NavigationCell(action, button))
            }
            dataBinding.browserActions.addView(button)
        }
        updateBrowserNavigationButtons()
    }

    internal fun setWebVideoFullscreen(fullscreen: Boolean) {
        dataBinding.bottomControls.visibility = if (fullscreen) View.GONE else View.VISIBLE
    }

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted: Boolean ->
        if (isGranted) {
            AppLogger.d("Notification permission granted")
        } else {
            AppLogger.d("Notification permission denied")
        }
    }

    private val screenOrientationCallback = object : Observable.OnPropertyChangedCallback() {
        override fun onPropertyChanged(sender: Observable?, propertyId: Int) {
            val isLock = settingsViewModel.isLockPortrait.get()
            requestedOrientation = if (isLock) {
                ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            } else {
                ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen().setOnExitAnimationListener { it.remove() }

        supportRequestWindowFeature(Window.FEATURE_NO_TITLE)
        super.onCreate(savedInstanceState)

        dataBinding = DataBindingUtil.setContentView(this, R.layout.activity_main)

        // The shared row owns the system navigation inset for all six actions.
        ViewCompat.setOnApplyWindowInsetsListener(dataBinding.root) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, 0)

            dataBinding.bottomControls.setPadding(0, 0, 0, systemBars.bottom)
            insets
        }

        mainViewModel = ViewModelProvider(this, viewModelFactory)[MainViewModel::class.java]
        progressViewModel = ViewModelProvider(this, viewModelFactory)[ProgressViewModel::class.java]
        progressViewModel.refreshPageEvent.observe(this) { request ->
            val browser = mainViewModel.browserServicesProvider
            if (browser != null) browser.startBackgroundRefresh(request.token, request.url)
            else progressViewModel.cancelRecovery(request.token)
        }
        progressViewModel.refreshClosedEvent.observe(this) { token -> mainViewModel.browserServicesProvider?.finishBackgroundRefresh(token) }
        progressViewModel.inspectRefreshEvent.observe(this) { request ->
            mainViewModel.currentItem.set(0)
            mainViewModel.browserServicesProvider?.inspectBackgroundRefresh(request.token, request.url)
        }
        progressViewModel.recoveryMessageEvent.observe(this) { message ->
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        }
        progressViewModel.recoveryChoiceEvent.observe(this) { choice ->
            com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle("请选择原视频，将更新旧任务")
                .setItems(choice.titles.toTypedArray()) { _, index -> progressViewModel.chooseRecovery(choice.request, index) }
                .setNegativeButton(android.R.string.cancel) { _, _ -> progressViewModel.cancelRecovery(choice.request) }
                .setOnCancelListener { progressViewModel.cancelRecovery(choice.request) }.show()
        }
        proxiesViewModel = ViewModelProvider(this, viewModelFactory)[ProxiesViewModel::class.java]
        settingsViewModel = ViewModelProvider(this, viewModelFactory)[SettingsViewModel::class.java]
        historyViewModel = ViewModelProvider(this, viewModelFactory)[HistoryViewModel::class.java]
        settingsTools = SettingsTools(this)

        val isWebViewAvailable = (application as DLApplication).isWebViewAvailable
        mainViewModel.isWebViewAvailable.set(isWebViewAvailable)
        if (!isWebViewAvailable) {
            Toast.makeText(
                this,
                "Browser feature is disabled: WebView provider not found",
                Toast.LENGTH_LONG
            ).show()
        }

        mainAdapter = MainAdapter(supportFragmentManager, lifecycle, fragmentFactory)

        dataBinding.viewPager.isUserInputEnabled = false
        dataBinding.viewPager.adapter = mainAdapter
        dataBinding.viewPager.registerOnPageChangeCallback(onPageChangeListener)
        dataBinding.viewModel = mainViewModel
        applyToolLayout()
        observedShortcutStates.addAll(listOf(settingsViewModel.isAutoDarkMode, settingsViewModel.isDarkMode,
            settingsViewModel.isAdBlockOn, settingsViewModel.isPageAdCleanupEnabled, settingsViewModel.isPrerollSkipEnabled,
            settingsViewModel.isDesktopMode, settingsViewModel.isLockPortrait, mainViewModel.isWebViewAvailable, mainViewModel.currentItem))
        observedShortcutStates.forEach { it.addOnPropertyChangedCallback(shortcutStateObserver) }
        updateBrowserNavigationButtons()

        grantPermissions()
        proxiesViewModel.start()
        settingsViewModel.start()
        mainViewModel.start()
        progressViewModel.start()
        mainViewModel.downloadVideoEvent.observe(this) { video ->
            mainViewModel.currentOriginal.set(video.originalUrl)
            progressViewModel.downloadVideo(this, video)
        }

        if (intent.action == Intent.ACTION_VIEW) {
            val videoUrl = intent.dataString
            if (videoUrl != null) {
                mainViewModel.openedUrl.set(videoUrl)
            }
        }

        if (intent.action == Intent.ACTION_SEND) {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
            if (sharedText != null) {
                mainViewModel.openedText.set(sharedText)
            }
        }

        handleScreenOrientationSettingChange()
        handleScreenOrientationSettingsInit()

        onNewIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        if (::progressViewModel.isInitialized) progressViewModel.resumeDeferredDownloads()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val downloadActionKey = YoutubeDlDownloaderWorker.IS_FINISHED_DOWNLOAD_ACTION_KEY
        if (!intent.hasExtra(downloadActionKey)) {
            mainViewModel.currentItem.set(if (mainViewModel.isWebViewAvailable.get()) 0 else 1)
            return
        }
        dismissOverlayScreens()
        mainViewModel.currentItem.set(1)
        if (intent.getBooleanExtra(downloadActionKey, false)) {
            val name = intent.getStringExtra(YoutubeDlDownloaderWorker.DOWNLOAD_FILENAME_KEY) ?: return
            val taskId = intent.getStringExtra(com.myAllVideoBrowser.util.downloaders.NotificationReceiver.TASK_ID)
            Handler(Looper.getMainLooper()).postDelayed({
                mainViewModel.openDownloadedVideoEvent.value = MainViewModel.DownloadedFile(taskId, name)
            }, 1000)
        }
    }

    private fun grantPermissions() {
        if (Build.VERSION.SDK_INT >= 33) {
            Handler(Looper.getMainLooper()).post {
                if (isFinishing || isDestroyed) {
                    return@post
                }
                if (ContextCompat.checkSelfPermission(
                        this,
                        Manifest.permission.POST_NOTIFICATIONS
                    ) != PackageManager.PERMISSION_GRANTED
                ) {
                    try {
                        requestPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } catch (e: Exception) {
                        AppLogger.e("Failed to launch notification permission request ${e.message}")
                    }
                }
            }
        }
    }

    private val onPageChangeListener = object : ViewPager2.OnPageChangeCallback() {
        override fun onPageScrollStateChanged(p0: Int) {
        }

        override fun onPageScrolled(p0: Int, p1: Float, p2: Int) {
        }

        override fun onPageSelected(position: Int) {
            if (position == 0) {
                // Если без этого, дровер отркрываетс когда не надо
                Handler(Looper.getMainLooper()).postDelayed({
                    mainViewModel.isBrowserCurrent.set(true)
                }, 1000)
            } else {
                mainViewModel.isBrowserCurrent.set(false)
            }

            val manager = supportFragmentManager
            if (!isFinishing && !isDestroyed && !manager.isStateSaved &&
                dataBinding.fragmentContainerView.childCount > 0
            ) {
                if (manager.hasSettingsOnBackStack()) {
                    manager.popBackStack("settings", androidx.fragment.app.FragmentManager.POP_BACK_STACK_INCLUSIVE)
                } else {
                    manager.popBackStack()
                }
            }
            mainViewModel.currentItem.set(position)
            updateBrowserNavigationButtons()
        }
    }

    override fun onDestroy() {
        dataBinding.viewPager.animate().cancel()
        observedShortcutStates.forEach { it.removeOnPropertyChangedCallback(shortcutStateObserver) }
        observedShortcutStates.clear()
        if (::settingsViewModel.isInitialized) settingsViewModel.isLockPortrait.removeOnPropertyChangedCallback(screenOrientationCallback)
        shortcutMenu?.dismiss()
        shortcutMenu = null
        exitDialog?.dismiss()
        exitDialog = null
        if (isFinishing) {
            mainViewModel.stop()
            // Queued and starting tasks also need the proxy after the browser UI closes.
            val isNoActiveDownloadsNow = progressViewModel.progressInfos.get()?.all {
                it.downloadStatus in setOf(VideoTaskState.SUCCESS, VideoTaskState.ERROR,
                    VideoTaskState.PAUSE, VideoTaskState.ENOSPC, VideoTaskState.CANCELED)
            } == true
            if (isNoActiveDownloadsNow) {
                AppLogger.d("No active downloads, shutdown local proxy worker...")
                proxiesViewModel.shutdownProxyWorker()
            }
            progressViewModel.stop()
        }
        super.onDestroy()
    }

    private fun handleScreenOrientationSettingsInit() {
        // INIT
        requestedOrientation = if (settingsViewModel.isLockPortrait.get()) {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        } else {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    private fun handleScreenOrientationSettingChange() {
        // CHANGES HANDLING
        settingsViewModel.isLockPortrait.addOnPropertyChangedCallback(screenOrientationCallback)
    }
}
