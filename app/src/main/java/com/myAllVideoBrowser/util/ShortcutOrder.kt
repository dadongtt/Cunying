package com.myAllVideoBrowser.util

import com.myAllVideoBrowser.R

/** Stable keys are independent of translated captions and of a shortcut's current enabled state. */
enum class QuickAction(val title: String, val icon: Int) {
    BOOKMARKS("收藏", R.drawable.bookmarks_24px),
    HISTORY("历史", R.drawable.history_menu_icon_24dp),
    VIDEOS("视频", R.drawable.video_library_24px),
    CLEAN("清理", R.drawable.delete_forever_24px),
    BOOKMARK("收藏网址", R.drawable.bookmark_add_24px),
    REFRESH("刷新", R.drawable.refresh_24px),
    DARK("深色模式", R.drawable.dark_mode_24px),
    BROWSER_MUTE("浏览器静音", R.drawable.player_volume_on),
    ADBLOCK("广告拦截", R.drawable.shield_24px),
    EXIT("退出", R.drawable.exit_browser_24px),
    COPY("复制网址", R.drawable.content_copy_24px),
    SHARE("分享网址", R.drawable.share_24px),
    TABS("窗口", R.drawable.tab_group_24px),
    SITE_ADBLOCK("暂停本站拦截", R.drawable.shield_24px),
    AD_RULES("广告规则", R.drawable.verified_user_24px),
    DESKTOP("桌面模式", R.drawable.desktop_windows_24px),
    PAGE_CLEAN("网页广告清理", R.drawable.delete_forever_24px),
    PREROLL("跳过片头广告", R.drawable.resume_24px),
    PROXY("代理设置", R.drawable.wifi_proxy_icon24),
    DETECTION("视频检测记录", R.drawable.history_menu_icon_24dp),
    EXPORT("导出诊断包", R.drawable.downloading_24px),
    LOGS("日志级别", R.drawable.history_menu_icon_24dp),
    LOCK_PORTRAIT("竖屏锁定", R.drawable.lock_portrait_24px),
    HELP("帮助", R.drawable.help_24px),
    ABOUT("关于", R.drawable.help_24px),
    HOME("主页", R.drawable.home_48px),
    BACK("后退", R.drawable.arrow_back24px),
    FORWARD("前进", R.drawable.arrow_forward24px),
    DOWNLOADS("下载", R.drawable.downloading_24px),
    ARRANGE("排列", R.drawable.sort_grid_24px)
}

