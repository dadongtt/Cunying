package com.myAllVideoBrowser.ui.main.video

import android.app.usage.StorageStatsManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.os.Environment
import android.os.storage.StorageManager
import android.text.format.Formatter
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.widget.PopupMenu
import androidx.core.content.FileProvider
import androidx.core.net.toFile
import androidx.core.net.toUri
import androidx.core.view.isVisible
import androidx.databinding.Observable
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.Chip
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.myAllVideoBrowser.R
import com.myAllVideoBrowser.data.local.model.LocalVideo
import com.myAllVideoBrowser.databinding.FragmentVideoBinding
import com.myAllVideoBrowser.ui.component.adapter.ProgressAdapter
import com.myAllVideoBrowser.ui.component.DownloadListTop
import com.myAllVideoBrowser.ui.component.adapter.ProgressListener
import com.myAllVideoBrowser.ui.component.adapter.VideoAdapter
import com.myAllVideoBrowser.ui.component.adapter.VideoListener
import com.myAllVideoBrowser.ui.component.dialog.showRenameVideoDialog
import com.myAllVideoBrowser.ui.main.base.BaseFragment
import com.myAllVideoBrowser.ui.main.home.MainActivity
import com.myAllVideoBrowser.ui.main.home.browser.webTab.WebTabFactory
import com.myAllVideoBrowser.ui.main.player.VideoPlayerActivity
import com.myAllVideoBrowser.ui.main.player.VideoPlayerFragment
import com.myAllVideoBrowser.ui.main.progress.WrapContentLinearLayoutManager
import com.myAllVideoBrowser.ui.main.progress.showProgressMenu
import com.myAllVideoBrowser.ui.main.video.VideoViewModel.Companion.FILE_EXIST_ERROR_CODE
import com.myAllVideoBrowser.util.AppUtil
import com.myAllVideoBrowser.util.FileUtil
import com.myAllVideoBrowser.util.IntentUtil
import com.myAllVideoBrowser.util.downloaders.DownloadKind
import io.reactivex.rxjava3.disposables.Disposable
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers
import io.reactivex.rxjava3.schedulers.Schedulers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import kotlin.math.roundToInt
import kotlin.math.roundToLong

class VideoFragment : BaseFragment() {
    companion object {
        private const val BYTES_PER_GB = 1_000_000_000L

        fun newInstance() = VideoFragment()
    }

    @Inject lateinit var viewModelFactory: ViewModelProvider.Factory
    @Inject lateinit var intentUtil: IntentUtil
    @Inject lateinit var fileUtil: FileUtil
    @Inject lateinit var appUtil: AppUtil
    @Inject lateinit var mainActivity: MainActivity

    private lateinit var dataBinding: FragmentVideoBinding
    private lateinit var videoViewModel: VideoViewModel
    private lateinit var videoAdapter: VideoAdapter
    private lateinit var progressAdapter: ProgressAdapter
    private val progressViewModel get() = mainActivity.progressViewModel
    private val mainViewModel get() = mainActivity.mainViewModel

    private val progressHeader = SectionHeader("下载中")
    private val finishedHeader = SectionHeader("下载完成")
    private var filter: DownloadKind? = null
    private val filterChips = mutableMapOf<DownloadKind?, Chip>()
    private var completedByKind = emptyMap<DownloadKind, List<LocalVideo>>()
    private var completedBytes = 0L
    private var completedTaskIds = emptySet<String>()
    private var disposable: Disposable? = null
    private var spaceJob: Job? = null
    private var observingProgress = false
    private lateinit var listTop: DownloadListTop
    private lateinit var selectionBack: OnBackPressedCallback

    private val libraryCallback = object : Observable.OnPropertyChangedCallback() {
        override fun onPropertyChanged(sender: Observable?, propertyId: Int) = updateLibrary()
    }
    private val progressCallback = object : Observable.OnPropertyChangedCallback() {
        override fun onPropertyChanged(sender: Observable?, propertyId: Int) {
            val list = dataBinding.rvVideo
            list.post {
                if (view != null && list === dataBinding.rvVideo) updateProgress()
            }
        }
    }
    private val navCallback = object : Observable.OnPropertyChangedCallback() {
        override fun onPropertyChanged(sender: Observable?, propertyId: Int) {
            if (mainViewModel.currentItem.get() != 1) {
                setEditing(false)
                listTop.cancel()
            }
            updateLibraryActivity()
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        videoViewModel = ViewModelProvider(this, viewModelFactory)[VideoViewModel::class.java]
        videoAdapter = VideoAdapter(emptyList(), videoListener, fileUtil)
        progressAdapter = ProgressAdapter(emptyList(), object : ProgressListener {
            override fun onSelectionChanged(count: Int) = updateSelectionState()
            override fun onMenuClicked(view: View, downloadId: Long) = showProgressMenu(view, downloadId, mainActivity)
        })
        dataBinding = FragmentVideoBinding.inflate(inflater, container, false).apply {
            viewModel = videoViewModel
            mainViewModel = mainActivity.mainViewModel
            rvVideo.layoutManager = WrapContentLinearLayoutManager(context, RecyclerView.VERTICAL, false)
            rvVideo.adapter = ConcatAdapter(progressHeader, progressAdapter, finishedHeader, videoAdapter)
            rvVideo.setHasFixedSize(true)
            rvVideo.isSaveEnabled = false
            rvVideo.itemAnimator = null
            videoScrollHandle.bindVideoList(rvVideo)
        }
        listTop = DownloadListTop(dataBinding.rvVideo,
            active = { view != null && mainViewModel.currentItem.get() == 1 && observingProgress &&
                lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) },
            expandHeader = { dataBinding.appbar.setExpanded(true, false) })
        dataBinding.videoScrollHandle.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) listTop.cancel()
            false
        }
        videoAdapter.onListCommitted = {
            updateSelectionState()
            dataBinding.videoScrollHandle.invalidate()
            listTop.dataChanged()
        }
        return dataBinding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        setUpFilters()
        mainViewModel.downloadFilterEvent.observe(viewLifecycleOwner) { kind ->
            dataBinding.downloadFilters.check(filterChips.getValue(kind).id)
        }
        setUpControls()
        videoViewModel.localVideos.addOnPropertyChangedCallback(libraryCallback)
        mainViewModel.currentItem.addOnPropertyChangedCallback(navCallback)
        mainViewModel.progressListTopEvent.observe(viewLifecycleOwner) { scrollTop() }
        mainViewModel.videoListTopEvent.observe(viewLifecycleOwner) { scrollTop() }
        mainViewModel.openNavDrawerEvent.observe(viewLifecycleOwner) { setEditing(false) }
        videoViewModel.renameErrorEvent.observe(viewLifecycleOwner) { code ->
            Toast.makeText(requireContext(), if (code == FILE_EXIST_ERROR_CODE) R.string.video_rename_exist
                else R.string.video_rename_invalid, Toast.LENGTH_SHORT).show()
        }
        mainViewModel.openDownloadedVideoEvent.observe(viewLifecycleOwner) { file ->
            setEditing(false)
            disposable?.dispose()
            disposable = videoViewModel.findDownloadedFile(file.taskId, file.filename).subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread()).subscribe(::openFile) {
                    Toast.makeText(context, "无法打开下载文件", Toast.LENGTH_SHORT).show()
                }
        }
        updateLibrary()
    }

    private fun setUpFilters() {
        for (kind in listOf(null) + DownloadKind.entries) {
            val chip = Chip(requireContext()).apply {
                id = View.generateViewId()
                text = kind?.label ?: getString(R.string.download_filter_all_count, 0)
                isCheckable = true
                isCheckedIconVisible = false
            }
            filterChips[kind] = chip
            dataBinding.downloadFilters.addView(chip)
        }
        dataBinding.downloadFilters.check(filterChips.getValue(filter).id)
        dataBinding.downloadFilters.setOnCheckedStateChangeListener { _, checkedIds ->
            val selected = filterChips.entries.firstOrNull { it.value.id in checkedIds } ?: return@setOnCheckedStateChangeListener
            if (filter == selected.key) return@setOnCheckedStateChangeListener
            filter = selected.key
            setEditing(false)
            showCompleted()
            updateProgress()
            scrollTop()
        }
    }

    private fun setUpControls() {
        selectionBack = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() = setEditing(false)
        }
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, selectionBack)
        dataBinding.downloadEdit.setOnClickListener { setEditing(!videoAdapter.isSelectionMode) }
        dataBinding.downloadStartAll.setOnClickListener { progressViewModel.resumeAll() }
        dataBinding.downloadPauseAll.setOnClickListener { progressViewModel.pauseAll() }
        dataBinding.cbSelectAll.setOnClickListener {
            if (dataBinding.cbSelectAll.isChecked) {
                videoAdapter.selectAll()
                progressAdapter.selectAll()
            } else {
                videoAdapter.deselectAll()
                progressAdapter.deselectAll()
            }
            updateSelectionState()
        }
        dataBinding.btnDeleteSelected.setOnClickListener {
            val files = videoAdapter.selectedVideos()
            val tasks = progressAdapter.selectedIds.toList()
            if (files.isEmpty() && tasks.isEmpty()) return@setOnClickListener
            showDeleteConfirmation {
                val context = requireContext().applicationContext
                videoViewModel.deleteVideos(context, files)
                tasks.forEach { progressViewModel.cancelDownload(it, true) }
                setEditing(false)
            }
        }
    }

    private fun setEditing(editing: Boolean) {
        if (videoAdapter.isSelectionMode == editing) return
        videoAdapter.isSelectionMode = editing
        progressAdapter.isSelectionMode = editing
        selectionBack.isEnabled = editing
        dataBinding.isSelectionMode = editing
        dataBinding.downloadEdit.text = if (editing) "完成" else getString(R.string.download_edit)
        updateSelectionState()
    }

    private fun updateSelectionState() {
        val total = videoAdapter.itemCount + progressAdapter.itemCount
        val selected = videoAdapter.selectedCount + progressAdapter.selectedIds.size
        dataBinding.isAllSelected = total > 0 && selected == total
        dataBinding.selectedVideoCount.text = getString(R.string.selected_video_count, selected)
        dataBinding.btnDeleteSelected.isEnabled = selected > 0
        val showQueue = !videoAdapter.isSelectionMode && progressViewModel.progressInfos.get().orEmpty().isNotEmpty()
        dataBinding.downloadStartAll.isVisible = showQueue
        dataBinding.downloadPauseAll.isVisible = showQueue
    }

    private fun updateLibrary() {
        val completed = videoViewModel.localVideos.get().orEmpty()
        val bytes = completed.sumOf { it.sizeBytes.coerceAtLeast(0L) }
        val spaceMayHaveChanged = completed.size != completedByKind.values.sumOf { it.size } || bytes != completedBytes
        completedByKind = completed.groupBy { it.kind }
        completedBytes = bytes
        completedTaskIds = completed.mapNotNullTo(HashSet()) { it.taskId.takeIf(String::isNotBlank) }
        showCompleted()
        updateProgress()
        if (observingProgress && spaceMayHaveChanged) updateSpace()
    }

    private fun visibleCompleted(): List<LocalVideo> =
        filter?.let { completedByKind[it].orEmpty() } ?: videoViewModel.localVideos.get().orEmpty()

    private fun showCompleted() {
        val visible = visibleCompleted()
        videoAdapter.setData(visible)
        finishedHeader.show(visible.isNotEmpty())
    }

    private fun updateProgress() {
        if (!observingProgress) return
        val tasks = progressViewModel.progressInfos.get().orEmpty().filter { it.id !in completedTaskIds }
        val byKind = tasks.groupBy { progressViewModel.kindOfTask(it.id) }
        val visible = filter?.let { byKind[it].orEmpty() } ?: tasks
        progressAdapter.setData(visible)
        progressHeader.show(visible.isNotEmpty())
        dataBinding.hasDownloads = visible.isNotEmpty() || visibleCompleted().isNotEmpty()
        val allChip = filterChips.getValue(null)
        val allCount = completedByKind.values.sumOf { it.size } + tasks.size
        val allTitle = getString(R.string.download_filter_all_count, allCount)
        if (allChip.text != allTitle) allChip.text = allTitle
        for (kind in DownloadKind.entries) {
            val total = completedByKind[kind].orEmpty().size + byKind[kind].orEmpty().size
            val title = "${kind.label} $total"
            val chip = filterChips.getValue(kind)
            if (chip.text != title) chip.text = title
        }
        updateSelectionState()
        dataBinding.videoScrollHandle.invalidate()
    }

    private fun scrollTop() {
        listTop.request()
    }

    private fun updateSpace() {
        spaceJob?.cancel()
        val context = requireContext()
        val app = context.applicationContext
        spaceJob = viewLifecycleOwner.lifecycleScope.launch {
            val space = withContext(Dispatchers.IO) {
                runCatching {
                    val stats = app.getSystemService(StorageStatsManager::class.java) ?: return@runCatching null
                    val total = stats.getTotalBytes(StorageManager.UUID_DEFAULT)
                    val free = stats.getFreeBytes(StorageManager.UUID_DEFAULT)
                    (free to total).takeIf { total > 0 && free in 0L..total }
                }.getOrNull()
            }
            dataBinding.downloadSpace.text = space?.let { (free, total) ->
                getString(R.string.download_phone_storage, formatStorageSize(context, free), formatStorageSize(context, total))
            } ?: getString(R.string.download_phone_storage_unavailable)
            dataBinding.downloadSpaceBar.apply {
                space?.let { (free, total) ->
                    progress = ((total - free).toDouble() / total * max).roundToInt()
                }
                isVisible = space != null
            }
        }
    }

    private fun formatStorageSize(context: Context, bytes: Long): String =
        if (bytes >= BYTES_PER_GB) "${(bytes.toDouble() / BYTES_PER_GB).roundToLong()}GB"
        else Formatter.formatShortFileSize(context, bytes).filterNot(Char::isWhitespace)

    override fun onResume() {
        super.onResume()
        updateLibraryActivity(resuming = true)
        listTop.dataChanged()
    }

    private fun updateLibraryActivity(resuming: Boolean = false) {
        if (mainViewModel.currentItem.get() != 1 ||
            (!resuming && !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))) {
            observeProgress(false)
            videoViewModel.stop()
            spaceJob?.cancel()
            return
        }
        if (!observingProgress) updateSpace()
        observeProgress(true)
        videoViewModel.start()
        dataBinding.rvVideo.post {
            if (view == null || mainViewModel.currentItem.get() != 1) return@post
            val list = dataBinding.rvVideo
            for (index in 0 until list.childCount) {
                val holder = list.getChildViewHolder(list.getChildAt(index)) as? VideoAdapter.VideoViewHolder
                holder?.boundVideo?.let(videoViewModel::ensureMetadata)
            }
        }
    }

    private fun observeProgress(active: Boolean) {
        if (observingProgress == active) return
        observingProgress = active
        if (active) {
            progressViewModel.progressInfos.addOnPropertyChangedCallback(progressCallback)
            updateProgress()
        } else {
            progressViewModel.progressInfos.removeOnPropertyChangedCallback(progressCallback)
        }
    }

    override fun onPause() {
        listTop.cancel()
        spaceJob?.cancel()
        observeProgress(false)
        videoViewModel.stop()
        super.onPause()
    }

    override fun onDestroyView() {
        listTop.close()
        dataBinding.videoScrollHandle.setOnTouchListener(null)
        observeProgress(false)
        videoViewModel.localVideos.removeOnPropertyChangedCallback(libraryCallback)
        mainViewModel.currentItem.removeOnPropertyChangedCallback(navCallback)
        videoAdapter.onListCommitted = null
        dataBinding.videoScrollHandle.bindVideoList(null)
        dataBinding.rvVideo.adapter = null
        filterChips.clear()
        videoViewModel.stop()
        disposable?.dispose()
        disposable = null
        super.onDestroyView()
    }

    private val videoListener = object : VideoListener {
        override fun onMetadataNeeded(localVideo: LocalVideo) {
            if (mainViewModel.currentItem.get() == 1 && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
                videoViewModel.ensureMetadata(localVideo)
        }
        override fun onMetadataNotNeeded(localVideo: LocalVideo) = videoViewModel.releaseMetadata(localVideo)
        override fun onItemClicked(localVideo: LocalVideo) {
            if (videoAdapter.isSelectionMode) toggle(localVideo) else openFile(localVideo)
        }
        override fun onMenuClicked(view: View, localVideo: LocalVideo) = showSavedMenu(view, localVideo)
        override fun onItemLongClicked(localVideo: LocalVideo) {
            if (videoAdapter.isSelectionMode) return
            setEditing(true)
            toggle(localVideo)
        }
        override fun onItemSelected(localVideo: LocalVideo, isSelected: Boolean) = toggle(localVideo)
        private fun toggle(video: LocalVideo) {
            videoAdapter.toggleSelection(video.uri)
            updateSelectionState()
        }
    }

    private fun showDeleteConfirmation(onConfirm: () -> Unit) {
        MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.delete)
            .setMessage("删除手机中的所选文件，或取消所选下载任务并清除断点？")
            .setPositiveButton(R.string.delete) { _, _ -> onConfirm() }
            .setNegativeButton(R.string.all_text_cancel, null).show()
    }

    private fun showSavedMenu(anchor: View, video: LocalVideo) {
        val videoActions = video.kind == DownloadKind.VIDEO
        val popup = PopupMenu(anchor.context, anchor, Gravity.END)
        popup.menuInflater.inflate(R.menu.menu_video, popup.menu)
        popup.menu.setGroupDividerEnabled(true)
        val iconTint = ColorStateList.valueOf(
            MaterialColors.getColor(anchor, com.google.android.material.R.attr.colorOnSurfaceVariant)
        )
        for (index in 0 until popup.menu.size()) {
            popup.menu.getItem(index).iconTintList = iconTint
        }
        popup.menu.findItem(R.id.item_video_details).isVisible = true
        popup.menu.findItem(R.id.item_open_in_folder).apply { isVisible = true; title = "打开文件位置" }
        popup.menu.findItem(R.id.item_open_with).isVisible = video.isLocalFile || videoActions || video.kind == DownloadKind.IMAGE
        popup.menu.findItem(R.id.item_share).isVisible = videoActions || video.isLocalFile
        for (id in listOf(R.id.item_video_source_page, R.id.item_video_copy_link, R.id.item_video_redownload)) {
            popup.menu.findItem(id).isVisible = videoActions && !video.isLocalFile
        }
        popup.menu.findItem(R.id.item_move_to_downloads).isVisible = !video.isLocalFile && videoActions &&
            video.uri.scheme == "file" && video.uri.toFile().parentFile != downloadsFolder()
        popup.menu.findItem(R.id.item_video_source_page).isEnabled = video.originalUrl.startsWith("http")
        popup.menu.findItem(R.id.item_video_copy_link).isEnabled = video.downloadUrl.startsWith("http")
        popup.menu.findItem(R.id.item_video_redownload).isEnabled = progressViewModel.canRedownload(video)
        popup.setForceShowIcon(true)
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.item_video_source_page -> {
                    val browser = mainViewModel.browserServicesProvider
                    if (browser != null) browser.getOpenTabEvent().value = WebTabFactory.createWebTabFromInput(video.originalUrl)
                    else mainViewModel.openedUrl.set(video.originalUrl)
                    mainViewModel.currentItem.set(0)
                }
                R.id.item_video_copy_link -> {
                    val clipboard = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("下载链接", video.downloadUrl))
                }
                R.id.item_video_redownload -> MaterialAlertDialogBuilder(requireContext()).setTitle("重新下载")
                    .setMessage("先删除手机里的原文件，再创建下载任务。")
                    .setPositiveButton("删除并重新下载") { _, _ -> progressViewModel.redownloadSaved(video) }
                    .setNegativeButton(android.R.string.cancel, null).show()
                R.id.item_video_details -> showFileDetails(video)
                R.id.item_open_in_folder -> {
                    val app = requireContext().applicationContext
                    viewLifecycleOwner.lifecycleScope.launch {
                        val result = withContext(Dispatchers.IO) { runCatching { com.myAllVideoBrowser.util.FileLocations.resolve(app, video.uri) } }
                        if (isAdded) result.fold({ com.myAllVideoBrowser.util.FileLocations.open(requireContext(), it) },
                            { Toast.makeText(app, "无法读取保存位置：${it.message}", Toast.LENGTH_LONG).show() })
                    }
                }
                R.id.item_rename -> showRenameVideoDialog(anchor.context, appUtil, video.name) { edit ->
                    val extension = video.name.substringAfterLast('.', "")
                    val entered = (edit as EditText).text.toString().trim()
                    val base = if (extension.isNotEmpty() && entered.endsWith(".$extension", true))
                        entered.dropLast(extension.length + 1) else entered
                    videoViewModel.renameVideo(edit.context.applicationContext, video, base)
                }
                R.id.item_open_with -> openExternal(video)
                R.id.item_delete -> showDeleteConfirmation {
                    videoViewModel.deleteVideos(requireContext().applicationContext, listOf(video))
                }
                R.id.item_share -> intentUtil.shareFile(requireContext(), video.uri, fileMime(video))
                R.id.item_move_to_downloads -> moveToDownloads(video)
                else -> return@setOnMenuItemClickListener false
            }
            true
        }
        popup.show()
    }

    private fun showFileDetails(video: LocalVideo) {
        val app = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            val location = withContext(Dispatchers.IO) {
                runCatching { com.myAllVideoBrowser.util.FileLocations.resolve(app, video.uri).display }.getOrDefault(video.uri.toString())
            }
            if (!isAdded) return@launch
            val details = listOf("文件名：${video.name}", "格式：${video.formatText}", "大小：${video.size}",
                video.durationText.takeIf { it.isNotBlank() }?.let { "时长：$it" }.orEmpty(),
                video.datesText, "保存位置：$location",
                video.originalUrl.takeIf { it.isNotBlank() }?.let { "原网页：$it" }.orEmpty(),
                video.downloadUrl.takeIf { it.isNotBlank() }?.let { "下载链接：$it" }.orEmpty(),
                "文件 URI：${video.uri}").filter(String::isNotBlank).joinToString("\n\n")
            val text = android.widget.TextView(requireContext()).apply {
                this.text = details; setTextIsSelectable(true); textSize = 14f
                val padding = (20 * resources.displayMetrics.density).toInt(); setPadding(padding, padding, padding, padding)
            }
            MaterialAlertDialogBuilder(requireContext()).setTitle("详情")
                .setView(android.widget.ScrollView(requireContext()).apply { addView(text) })
                .setPositiveButton("复制全部") { _, _ ->
                    (app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                        .setPrimaryClip(ClipData.newPlainText("文件详情", details))
                    Toast.makeText(app, "详情已复制", Toast.LENGTH_SHORT).show()
                }.setNegativeButton("关闭", null).show()
        }
    }

    private fun downloadsFolder() = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)

    internal fun completedImages(): List<LocalVideo> = completedByKind[DownloadKind.IMAGE].orEmpty()

    private fun moveToDownloads(video: LocalVideo) {
        val context = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            val success = withContext(Dispatchers.IO) {
                runCatching { fileUtil.moveMedia(context, video.uri, File(downloadsFolder(), video.name).toUri()) }
                    .getOrDefault(false)
            }
            Toast.makeText(context, if (success) R.string.media_move_success else R.string.media_move_error,
                Toast.LENGTH_SHORT).show()
        }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun openFile(video: LocalVideo) {
        if (video.kind == DownloadKind.IMAGE) {
            ImagePreviewDialog.show(childFragmentManager, video)
            return
        }
        if (video.kind == DownloadKind.VIDEO) {
            VideoPlayerActivity.openDownload(requireContext(), video, completedByKind[DownloadKind.VIDEO].orEmpty())
            return
        }
        if (video.kind != DownloadKind.AUDIO) {
            openExternal(video)
            return
        }
        startActivity(Intent(requireContext(), VideoPlayerActivity::class.java).apply {
            putExtra(VideoPlayerFragment.VIDEO_NAME, video.name)
            putExtra(VideoPlayerFragment.VIDEO_URL, video.uri.toString())
        })
    }

    private fun openExternal(video: LocalVideo) {
        val context = requireContext()
        try {
            val uri = if (video.uri.scheme == "file") FileProvider.getUriForFile(context,
                context.packageName + ".provider", video.uri.toFile()) else video.uri
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, fileMime(video))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (_: Exception) {
            Toast.makeText(context, "没有可打开此文件的应用", Toast.LENGTH_SHORT).show()
        }
    }

    private fun fileMime(video: LocalVideo): String = video.mimeType.ifBlank {
        android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(video.name.substringAfterLast('.', "").lowercase())
            ?: if (video.kind == DownloadKind.VIDEO) "video/*" else "application/octet-stream"
    }

    private class SectionHeader(private val title: String) : RecyclerView.Adapter<SectionHeader.Holder>() {
        private var shown = false
        fun show(value: Boolean) {
            if (value == shown) return
            shown = value
            if (value) notifyItemInserted(0) else notifyItemRemoved(0)
        }
        override fun getItemCount(): Int = if (shown) 1 else 0
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder = Holder(TextView(parent.context).apply {
            val padding = (16 * resources.displayMetrics.density).toInt()
            setPadding(padding, padding / 2, padding, padding / 2)
            setTextColor(MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary))
            textSize = 15f
            layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        })
        override fun onBindViewHolder(holder: Holder, position: Int) { holder.label.text = title }
        class Holder(val label: TextView) : RecyclerView.ViewHolder(label)
    }
}
