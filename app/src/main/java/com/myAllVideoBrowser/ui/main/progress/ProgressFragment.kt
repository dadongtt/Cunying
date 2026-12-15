package com.myAllVideoBrowser.ui.main.progress

import android.content.Context
import android.os.Bundle
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.widget.PopupMenu
import androidx.databinding.Observable
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.RecyclerView.Recycler
import com.google.android.material.slider.Slider
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.myAllVideoBrowser.R
import com.myAllVideoBrowser.databinding.FragmentProgressBinding
import com.myAllVideoBrowser.ui.component.adapter.ProgressAdapter
import com.myAllVideoBrowser.ui.component.adapter.ProgressListener
import com.myAllVideoBrowser.ui.main.base.BaseFragment
import com.myAllVideoBrowser.ui.main.home.MainActivity
import com.myAllVideoBrowser.ui.main.home.MainViewModel
import com.myAllVideoBrowser.ui.main.settings.SettingsViewModel
import com.myAllVideoBrowser.ui.main.home.browser.webTab.WebTabFactory
import com.myAllVideoBrowser.util.AppLogger
import javax.inject.Inject

class ProgressFragment : BaseFragment() {

    companion object {
        fun newInstance() = ProgressFragment()
    }

    @Inject
    lateinit var viewModelFactory: ViewModelProvider.Factory

    @Inject
    lateinit var mainActivity: MainActivity

    private lateinit var progressViewModel: ProgressViewModel

    private lateinit var mainViewModel: MainViewModel

    private lateinit var settingsViewModel: SettingsViewModel

    private lateinit var dataBinding: FragmentProgressBinding

    private lateinit var progressAdapter: ProgressAdapter
    private var scrollTopPending = false
    private fun requestProgressTop() {
        scrollTopPending = true
        dataBinding.rvProgress.post {
            if (!isAdded || view == null || mainViewModel.currentItem.get() != 1) return@post
            dataBinding.rvProgress.stopScroll()
            (dataBinding.rvProgress.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(0, 0)
            dataBinding.appbar.setExpanded(true, false)
            if (progressAdapter.itemCount > 0) scrollTopPending = false
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        mainViewModel = mainActivity.mainViewModel
        progressViewModel = mainActivity.progressViewModel
        settingsViewModel = mainActivity.settingsViewModel
        progressAdapter = ProgressAdapter(emptyList(), progressListener)
        progressAdapter.onDataChanged = { if (scrollTopPending) requestProgressTop() }

        dataBinding = FragmentProgressBinding.inflate(inflater, container, false).apply {
            val managerL =
                WrapContentLinearLayoutManager(context, LinearLayoutManager.VERTICAL, false)
            this.mainViewModel = mainActivity.mainViewModel
            this.viewModel = progressViewModel
            this.settingsViewModel = mainActivity.settingsViewModel
            this.rvProgress.layoutManager = managerL
            this.rvProgress.adapter = progressAdapter
            this.rvProgress.isSaveEnabled = false
            this.progressStartAll.setOnClickListener { progressViewModel.resumeAll() }
            this.progressPauseAll.setOnClickListener { progressViewModel.pauseAll() }
            this.progressEdit.setOnClickListener { setEditing(!progressAdapter.isSelectionMode) }
            this.progressSelectAll.setOnClickListener { progressAdapter.selectAll() }
            this.progressDeleteSelected.setOnClickListener {
                val ids = progressAdapter.selectedIds.toList()
                if (ids.isNotEmpty()) MaterialAlertDialogBuilder(requireContext())
                    .setTitle("删除下载任务")
                    .setMessage("删除选中的 ${ids.size} 个任务及其未完成的临时文件？已下载完成的视频不受影响。")
                    .setPositiveButton("删除") { _, _ ->
                        ids.forEach { progressViewModel.cancelDownload(it, true) }
                        setEditing(false)
                    }.setNegativeButton(android.R.string.cancel, null).show()
            }

        }

        return dataBinding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        handleDownloadVideoEvent()
        mainViewModel.progressListTopEvent.observe(viewLifecycleOwner) { requestProgressTop() }
    }

    override fun onResume() { super.onResume(); requestProgressTop() }
    override fun onDestroyView() { progressAdapter.onDataChanged = null; super.onDestroyView() }

    private fun handleDownloadVideoEvent() {
        mainViewModel.downloadVideoEvent.observe(viewLifecycleOwner) { videoInfo ->
            val currentOriginal = videoInfo.originalUrl
            mainViewModel.currentOriginal.set(currentOriginal)
            progressViewModel.downloadVideo(this.context, videoInfo)
        }
    }

    private fun setEditing(editing: Boolean) {
        progressAdapter.isSelectionMode = editing
        dataBinding.progressEdit.text = if (editing) "完成" else getString(R.string.download_edit)
        dataBinding.progressStartAll.visibility = if (editing) View.GONE else View.VISIBLE
        dataBinding.progressPauseAll.visibility = if (editing) View.GONE else View.VISIBLE
        dataBinding.progressSelectAll.visibility = if (editing) View.VISIBLE else View.GONE
        dataBinding.progressDeleteSelected.visibility = if (editing) View.VISIBLE else View.GONE
    }

    private val progressListener = object : ProgressListener {
        override fun onSelectionChanged(count: Int) {
            dataBinding.progressDeleteSelected.text = "删除所选 ($count)"
        }
        override fun onMenuClicked(view: View, downloadId: Long) {
            showProgressMenu(view, downloadId, mainActivity)
        }
    }

}

internal fun showProgressMenu(view: View, downloadId: Long, mainActivity: MainActivity) {
    val progressViewModel = mainActivity.progressViewModel
    val menuCandidate =
        progressViewModel.progressInfos.get()?.find { it.downloadId == downloadId }

    val popupMenu = PopupMenu(view.context, view)
    popupMenu.menuInflater.inflate(R.menu.menu_progress, popupMenu.menu)
    popupMenu.menu.findItem(R.id.item_refresh_inspect)?.isVisible = progressViewModel.canInspectRefresh(downloadId)

    popupMenu.menu.findItem(R.id.item_stop_save)?.isVisible = menuCandidate?.isLive == true
    popupMenu.menu.findItem(R.id.item_pause)?.isVisible = menuCandidate?.downloadStatus !in setOf(
        com.myAllVideoBrowser.util.downloaders.generic_downloader.models.VideoTaskState.PAUSE,
        com.myAllVideoBrowser.util.downloaders.generic_downloader.models.VideoTaskState.ERROR,
        com.myAllVideoBrowser.util.downloaders.generic_downloader.models.VideoTaskState.ENOSPC)
    popupMenu.menu.findItem(R.id.item_restart)?.isVisible = menuCandidate != null && !menuCandidate.isLive
    popupMenu.menu.findItem(R.id.item_restart)?.isEnabled = !progressViewModel.isRefreshingDownload(downloadId)
    popupMenu.menu.findItem(R.id.item_source_page)?.isEnabled = progressViewModel.sourcePage(downloadId) != null
    popupMenu.menu.findItem(R.id.item_resume)?.isVisible = menuCandidate?.downloadStatus in setOf(
        com.myAllVideoBrowser.util.downloaders.generic_downloader.models.VideoTaskState.PAUSE,
        com.myAllVideoBrowser.util.downloaders.generic_downloader.models.VideoTaskState.ERROR,
        com.myAllVideoBrowser.util.downloaders.generic_downloader.models.VideoTaskState.ENOSPC
    )

    if (menuCandidate != null && com.myAllVideoBrowser.util.DownloadCancellation.contains(view.context, menuCandidate.id)) {
        listOf(R.id.item_pause, R.id.item_resume, R.id.item_restart, R.id.item_stop_save, R.id.item_refresh_inspect).forEach {
            popupMenu.menu.findItem(it)?.isVisible = false
        }
        popupMenu.menu.findItem(R.id.item_cancel)?.title = "重试清理"
    }

    popupMenu.setForceShowIcon(true)
    popupMenu.show()

    popupMenu.setOnMenuItemClickListener { arg0 ->
        when (arg0.itemId) {
            R.id.item_refresh_inspect -> { progressViewModel.inspectRefresh(downloadId); true }
            R.id.item_restart -> {
                MaterialAlertDialogBuilder(view.context).setTitle("重新下载")
                    .setMessage("清理这个任务的旧请求和临时分段，后台重新打开原网页、重新检测并全新下载。保留首次下载时间和列表位置。当前浏览页面保持原位。")
                    .setPositiveButton("重新检测并下载") { _, _ -> progressViewModel.requestFreshDownload(downloadId, true) }
                    .setNegativeButton(android.R.string.cancel, null).show()
                true
            }
            R.id.item_source_page -> {
                progressViewModel.sourcePage(downloadId)?.let { url ->
                    mainActivity.mainViewModel.browserServicesProvider?.getOpenTabEvent()?.value = WebTabFactory.createWebTabFromInput(url)
                    mainActivity.mainViewModel.currentItem.set(0)
                }
                true
            }
            R.id.item_cancel -> {
                progressViewModel.cancelDownload(downloadId, true)
                true
            }

            R.id.item_pause -> {
                progressViewModel.pauseDownload(downloadId)
                true
            }

            R.id.item_resume -> {
                progressViewModel.resumeDownload(downloadId)
                true
            }

            R.id.item_stop_save -> {
                progressViewModel.stopAndSaveDownload(downloadId)
                true
            }

            else -> false
        }
    }
}

class WrapContentLinearLayoutManager : LinearLayoutManager {
    constructor(context: Context?) : super(context) {}
    constructor(context: Context?, orientation: Int, reverseLayout: Boolean) : super(
        context, orientation, reverseLayout
    ) {
    }

    constructor(
        context: Context?, attrs: AttributeSet?, defStyleAttr: Int, defStyleRes: Int
    ) : super(context, attrs, defStyleAttr, defStyleRes) {
    }

    override fun onLayoutChildren(recycler: Recycler, state: RecyclerView.State) {
        try {
            super.onLayoutChildren(recycler, state)
        } catch (e: IndexOutOfBoundsException) {
            AppLogger.e("meet a IOOBE in RecyclerView")
        }
    }
}
