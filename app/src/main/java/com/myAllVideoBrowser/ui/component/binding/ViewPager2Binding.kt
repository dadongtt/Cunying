package com.myAllVideoBrowser.ui.component.binding

import androidx.annotation.OptIn
import androidx.databinding.BindingAdapter
import androidx.media3.common.util.UnstableApi
import androidx.viewpager2.widget.ViewPager2
import com.myAllVideoBrowser.ui.main.home.browser.BrowserFragment
import com.myAllVideoBrowser.ui.main.home.browser.webTab.WebTab

object ViewPager2Binding {

    @BindingAdapter("mainPage")
    @JvmStatic
    fun ViewPager2.setMainPage(position: Int?) {
        val target = (position ?: 0).coerceIn(0, 1)
        animate().cancel()
        alpha = 1f
        if (currentItem != target) setCurrentItem(target, false)
    }

    @OptIn(UnstableApi::class)
    @BindingAdapter("items")
    @JvmStatic
    fun ViewPager2.setWebItems(currentItems: List<WebTab>?) {
        with(adapter as BrowserFragment.TabsFragmentStateAdapter?) {
            this?.setRoutes(currentItems ?: emptyList())
        }
    }

    @BindingAdapter("offScreenPageLimit")
    @JvmStatic
    fun ViewPager2.setOffScreenPageLimit(pageLimit: Int) {
        offscreenPageLimit = pageLimit
    }
}
