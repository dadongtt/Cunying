package com.myAllVideoBrowser.ui.component.adapter

import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.Lifecycle
import androidx.viewpager2.adapter.FragmentStateAdapter
import com.myAllVideoBrowser.util.fragment.FragmentFactory

class MainAdapter(
    fm: FragmentManager,
    lifecycle: Lifecycle,
    private val fragmentFactory: FragmentFactory
) : FragmentStateAdapter(fm, lifecycle) {

    override fun createFragment(position: Int): Fragment {
        return when (position) {
            0 -> fragmentFactory.createBrowserFragment()
            else -> fragmentFactory.createVideoFragment()
        }
    }

    // Keep the previous library's stable ID so saved state cannot restore the old progress fragment.
    override fun getItemId(position: Int): Long = if (position == 0) 0L else 2L
    override fun containsItem(itemId: Long): Boolean = itemId == 0L || itemId == 2L

    override fun getItemCount(): Int {
        return 2
    }
}