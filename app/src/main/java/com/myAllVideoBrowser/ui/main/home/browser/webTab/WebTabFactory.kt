package com.myAllVideoBrowser.ui.main.home.browser.webTab

import com.myAllVideoBrowser.util.BrowserInput
import com.myAllVideoBrowser.util.BrowserSearchEngine
import com.myAllVideoBrowser.util.ContextUtils

class WebTabFactory {
    companion object {
        fun createWebTabFromInput(input: String): WebTab {
            val engine = runCatching {
                ContextUtils.getApplicationContext().getSharedPreferences("settings_prefs", 0)
                    .getString("SEARCH_ENGINE", null)
            }.getOrNull().let(BrowserSearchEngine::from)
            val url = BrowserInput.resolve(input, engine) ?: return WebTab.HOME_TAB
            return WebTab(url, null, null, emptyMap())
        }
    }
}
