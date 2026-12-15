package com.myAllVideoBrowser.ui.main.bookmarks

import android.content.DialogInterface
import android.os.Bundle
import android.os.Parcelable
import android.text.InputType
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.addCallback
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.databinding.Observable
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.myAllVideoBrowser.R
import com.myAllVideoBrowser.data.local.room.entity.PageInfo
import com.myAllVideoBrowser.databinding.FragmentBookmarksBinding
import com.myAllVideoBrowser.ui.component.adapter.BookmarkRow
import com.myAllVideoBrowser.ui.component.adapter.BookmarksAdapter
import com.myAllVideoBrowser.ui.component.adapter.bookmarkFolderPaths
import com.myAllVideoBrowser.ui.component.adapter.bookmarkPathLabel
import com.myAllVideoBrowser.ui.component.adapter.bookmarkRows
import com.myAllVideoBrowser.ui.component.adapter.searchBookmarks
import com.myAllVideoBrowser.ui.component.dialog.showBookmarkEditor
import com.myAllVideoBrowser.ui.main.base.BaseFragment
import com.myAllVideoBrowser.ui.main.home.MainActivity
import com.myAllVideoBrowser.ui.main.home.MainViewModel.BookmarkChangeResult
import com.myAllVideoBrowser.ui.main.home.browser.webTab.WebTabFactory
import javax.inject.Inject

class BookmarksFragment : BaseFragment() {
    @Inject lateinit var mainActivity: MainActivity
    private val model get() = mainActivity.mainViewModel

    private var binding: FragmentBookmarksBinding? = null
    private lateinit var adapter: BookmarksAdapter
    private lateinit var touchHelper: ItemTouchHelper
    private lateinit var search: MenuItem
    private lateinit var selectAll: MenuItem
    private lateinit var addToHome: MenuItem
    private lateinit var deleteSelection: MenuItem
    private lateinit var moveSelection: MenuItem
    private var path = emptyList<String>()
    private var searchOpen = false
    private var query = ""
    private var folderScrollState: Parcelable? = null
    private val selected = linkedSetOf<String>()
    private var moved = false
    private var busy = false

    private val bookmarksObserver = object : Observable.OnPropertyChangedCallback() {
        override fun onPropertyChanged(sender: Observable?, propertyId: Int) {
            if (!moved) render()
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?,
    ): View = FragmentBookmarksBinding.inflate(inflater, container, false).also { binding = it }.root

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val views = checkNotNull(binding)
        path = savedInstanceState?.getStringArrayList("bookmark_folder") ?: path
        searchOpen = savedInstanceState?.getBoolean("bookmark_search_open") ?: searchOpen
        query = savedInstanceState?.getString("bookmark_query") ?: query
        adapter = BookmarksAdapter(::openRow, ::toggleSelection, ::editBookmark) { touchHelper.startDrag(it) }
        touchHelper = ItemTouchHelper(createTouchCallback())
        views.bookmarksContainer.setBackgroundColor(getThemeBackgroundColor())
        views.bookmarksList.layoutManager = LinearLayoutManager(requireContext())
        views.bookmarksList.adapter = adapter
        touchHelper.attachToRecyclerView(views.bookmarksList)
        views.toolbar.setNavigationOnClickListener { goBack() }
        search = views.toolbar.menu.add(R.string.bookmark_search).apply {
            setIcon(R.drawable.search_24px)
            setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
            setOnMenuItemClickListener { setSearchOpen(!searchOpen); true }
        }
        selectAll = views.toolbar.menu.add(R.string.select_all).apply {
            setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
            setOnMenuItemClickListener { toggleSelectAll(); true }
        }
        addToHome = views.toolbar.menu.add(R.string.bookmark_add_to_home).apply {
            setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
            setOnMenuItemClickListener { addSelectedToHome(); true }
        }
        deleteSelection = views.toolbar.menu.add(R.string.delete).apply {
            setIcon(R.drawable.delete_forever_24px)
            setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
            setOnMenuItemClickListener { confirmDelete(selectedPages()); true }
        }
        moveSelection = views.toolbar.menu.add(R.string.bookmark_move).apply {
            setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
            setOnMenuItemClickListener { chooseMoveDestination(); true }
        }
        views.bookmarkSearchInput.setText(query)
        views.bookmarkSearchInput.doAfterTextChanged {
            query = it?.toString().orEmpty()
            if (searchOpen) {
                render()
                views.bookmarksList.scrollToPosition(0)
            }
        }
        views.bookmarkSearchInput.setOnEditorActionListener { _, action, _ ->
            if (action != EditorInfo.IME_ACTION_SEARCH) return@setOnEditorActionListener false
            hideSearchKeyboard()
            true
        }
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner) { goBack() }
        ViewCompat.setOnApplyWindowInsetsListener(views.root) { root, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            root.setPadding(bars.left, bars.top, bars.right, 0)
            val keyboard = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            views.bookmarksList.setPadding(8, 8, 8, maxOf(bars.bottom, keyboard))
            insets
        }
        model.bookmarksList.addOnPropertyChangedCallback(bookmarksObserver)
        render()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putStringArrayList("bookmark_folder", ArrayList(path))
        outState.putBoolean("bookmark_search_open", searchOpen)
        outState.putString("bookmark_query", query)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroyView() {
        model.bookmarksList.removeOnPropertyChangedCallback(bookmarksObserver)
        val views = binding
        binding = null
        touchHelper.attachToRecyclerView(null)
        views?.bookmarksList?.adapter = null
        selected.clear()
        super.onDestroyView()
    }

    private fun render() {
        val views = binding ?: return
        val pages = model.bookmarksList.get().orEmpty()
        val searching = searchOpen && query.isNotBlank()
        val rows = if (searching) {
            searchBookmarks(pages, query).map { BookmarkRow.Link(it) }
        } else {
            var folderRows = bookmarkRows(pages, path)
            while (folderRows.isEmpty() && path.isNotEmpty() && pages.isNotEmpty()) {
                path = path.dropLast(1)
                folderRows = bookmarkRows(pages, path)
            }
            folderRows
        }
        val visibleLinks = rows.filterIsInstance<BookmarkRow.Link>().map { it.page.link }.toSet()
        selected.retainAll(visibleLinks)
        adapter.setRows(rows, selected, showFolder = searching)
        val selecting = selected.isNotEmpty()
        views.toolbar.title = when {
            selecting -> getString(R.string.bookmark_selection_count, selected.size)
            searchOpen -> getString(R.string.bookmark_search)
            else -> path.lastOrNull() ?: getString(R.string.bookmarks_list)
        }
        views.bookmarkSearchBox.isVisible = searchOpen
        views.bookmarkSearchBox.isEnabled = !selecting && !busy
        views.bookmarkSearchEmpty.isVisible = searching && rows.isEmpty()
        search.isVisible = !selecting
        search.isEnabled = !busy
        selectAll.isVisible = selecting
        selectAll.setTitle(if (selected.size == visibleLinks.size) R.string.bookmark_deselect_all else R.string.select_all)
        selectAll.isEnabled = !busy
        addToHome.isVisible = selecting
        deleteSelection.isVisible = selecting
        moveSelection.isVisible = selecting
        addToHome.isEnabled = !busy
        deleteSelection.isEnabled = !busy
        moveSelection.isEnabled = !busy
    }

    private fun setSearchOpen(open: Boolean) {
        val views = binding ?: return
        searchOpen = open
        if (open) {
            folderScrollState = views.bookmarksList.layoutManager?.onSaveInstanceState()
            render()
            views.bookmarkSearchInput.requestFocus()
            views.bookmarkSearchInput.post {
                if (binding === views && searchOpen) {
                    WindowCompat.getInsetsController(mainActivity.window, views.root).show(WindowInsetsCompat.Type.ime())
                }
            }
        } else {
            hideSearchKeyboard()
            views.bookmarkSearchInput.text?.clear()
            render()
            folderScrollState?.let { views.bookmarksList.layoutManager?.onRestoreInstanceState(it) }
            folderScrollState = null
        }
    }

    private fun hideSearchKeyboard() {
        val views = binding ?: return
        WindowCompat.getInsetsController(mainActivity.window, views.root).hide(WindowInsetsCompat.Type.ime())
        views.bookmarkSearchInput.clearFocus()
    }

    private fun openRow(row: BookmarkRow) {
        if (busy) return
        when (row) {
            is BookmarkRow.Folder -> {
                selected.clear()
                path = path + row.name
                render()
                binding?.bookmarksList?.scrollToPosition(0)
            }
            is BookmarkRow.Link -> {
                if (selected.isNotEmpty()) {
                    toggleSelection(row.page)
                } else {
                    model.browserServicesProvider?.getOpenTabEvent()?.value =
                        WebTabFactory.createWebTabFromInput(row.page.link)
                    parentFragmentManager.popBackStack()
                }
            }
        }
    }

    private fun goBack() {
        when {
            selected.isNotEmpty() -> {
                selected.clear()
                render()
            }
            searchOpen -> setSearchOpen(false)
            path.isNotEmpty() -> {
                path = path.dropLast(1)
                render()
                binding?.bookmarksList?.scrollToPosition(0)
            }
            else -> parentFragmentManager.popBackStack()
        }
    }

    private fun toggleSelection(page: PageInfo) {
        if (busy) return
        if (searchOpen && selected.isEmpty()) hideSearchKeyboard()
        if (!selected.add(page.link)) selected.remove(page.link)
        render()
    }

    private fun toggleSelectAll() {
        if (busy) return
        val links = adapter.visiblePages().map(PageInfo::link)
        if (selected.containsAll(links)) selected.clear() else selected.addAll(links)
        render()
    }

    private fun selectedPages(): List<PageInfo> = adapter.visiblePages().filter { it.link in selected }

    private fun editBookmark(page: PageInfo) {
        if (busy) return
        if (searchOpen) hideSearchKeyboard()
        showBookmarkEditor(requireContext(), R.string.bookmark_edit, page.name, page.link) { name, link, complete ->
            model.changeBookmark(page, page.copy(name = name, link = link)) { result ->
                complete(when (result) {
                    BookmarkChangeResult.SAVED -> null
                    BookmarkChangeResult.DUPLICATE -> R.string.bookmark_duplicate_address
                    BookmarkChangeResult.ERROR -> R.string.bookmark_change_failed
                })
            }
        }
    }

    private fun chooseMoveDestination() {
        val pages = selectedPages()
        if (busy || pages.isEmpty()) return
        val folders = bookmarkFolderPaths(model.bookmarksList.get().orEmpty())
        var destination = folders.indexOf(path).coerceAtLeast(0)
        val labels = folders.map(::folderLabel).toTypedArray()
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.bookmark_move)
            .setSingleChoiceItems(labels, destination) { _, which -> destination = which }
            .setNegativeButton(android.R.string.cancel, null)
            .setNeutralButton(R.string.bookmark_new_folder_here) { _, _ ->
                createMoveFolder(pages, folders[destination], folders)
            }
            .setPositiveButton(R.string.bookmark_move_here) { _, _ ->
                moveBookmarks(pages, folders[destination])
            }.show()
    }

    private fun folderLabel(folder: List<String>): String =
        folder.bookmarkPathLabel().ifEmpty { getString(R.string.bookmark_root_folder) }

    private fun createMoveFolder(pages: List<PageInfo>, parent: List<String>, folders: List<List<String>>) {
        val context = requireContext()
        val input = TextInputEditText(context).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            setSingleLine()
        }
        val field = TextInputLayout(context).apply {
            hint = getString(R.string.bookmark_folder_name)
            addView(input)
        }
        val padding = (24 * resources.displayMetrics.density).toInt()
        val content = FrameLayout(context).apply {
            setPadding(padding, padding / 2, padding, 0)
            addView(field, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.bookmark_new_folder)
            .setMessage(getString(R.string.bookmark_folder_parent, folderLabel(parent)))
            .setView(content)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.bookmark_move_here, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val name = input.text.toString().trim()
                val destination = parent + name
                val error = when {
                    name.isEmpty() -> R.string.bookmark_folder_name_required
                    destination in folders -> R.string.bookmark_folder_name_exists
                    else -> null
                }
                if (error != null) {
                    field.error = getString(error)
                } else {
                    dialog.dismiss()
                    moveBookmarks(pages, destination)
                }
            }
        }
        dialog.show()
    }

    private fun moveBookmarks(pages: List<PageInfo>, destination: List<String>) {
        busy = true
        render()
        model.moveBookmarks(pages, destination) { count ->
            finishWrite(count != null)
            if (binding != null && count != null) {
                val message = if (count == 0) getString(R.string.bookmark_move_no_changes)
                    else getString(R.string.bookmarks_moved, count)
                Toast.makeText(requireContext(), message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun addSelectedToHome() {
        val pages = selectedPages()
        if (busy || pages.isEmpty()) return
        busy = true
        render()
        model.addHomeBookmarks(pages) { added ->
            busy = false
            if (binding != null) {
                val message = when (added) {
                    null -> getString(R.string.bookmark_change_failed)
                    0 -> getString(R.string.bookmarks_already_on_home)
                    else -> getString(R.string.bookmarks_added_to_home, added)
                }
                if (added != null) selected.clear()
                render()
                Toast.makeText(requireContext(), message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun confirmDelete(pages: List<PageInfo>) {
        if (busy || pages.isEmpty()) return
        val message = if (pages.size == 1) {
            val page = pages.single()
            getString(R.string.bookmark_delete_confirm, page.name.ifBlank { page.link })
        } else {
            getString(R.string.bookmark_delete_selected_confirm, pages.size)
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.delete)
            .setMessage(message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.delete) { _, _ ->
                busy = true
                render()
                model.deleteBookmarks(pages, ::finishWrite)
            }.show()
    }

    private fun finishWrite(success: Boolean) {
        busy = false
        if (binding == null) return
        if (success) {
            selected.clear()
            if (model.bookmarksList.get().isNullOrEmpty()) path = emptyList()
        }
        render()
        if (!success) Toast.makeText(requireContext(), R.string.bookmark_change_failed, Toast.LENGTH_SHORT).show()
    }

    private fun createTouchCallback() = object : ItemTouchHelper.Callback() {
        override fun isLongPressDragEnabled() = false

        override fun getMovementFlags(recyclerView: RecyclerView, holder: RecyclerView.ViewHolder): Int =
            if (busy || selected.isNotEmpty() || adapter.pageAt(holder.bindingAdapterPosition) == null) 0
            else makeMovementFlags(
                if (searchOpen && query.isNotBlank()) 0 else ItemTouchHelper.UP or ItemTouchHelper.DOWN,
                ItemTouchHelper.START or ItemTouchHelper.END,
            )

        override fun onMove(recyclerView: RecyclerView, holder: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder): Boolean {
            val didMove = adapter.move(holder.bindingAdapterPosition, target.bindingAdapterPosition)
            if (didMove) moved = true
            return didMove
        }

        override fun clearView(recyclerView: RecyclerView, holder: RecyclerView.ViewHolder) {
            super.clearView(recyclerView, holder)
            if (!moved) return
            moved = false
            busy = true
            model.reorderBookmarks(adapter.visiblePages(), ::finishWrite)
        }

        override fun onSwiped(holder: RecyclerView.ViewHolder, direction: Int) {
            val position = holder.bindingAdapterPosition
            val page = adapter.pageAt(position) ?: return
            adapter.notifyItemChanged(position)
            if (binding != null) confirmDelete(listOf(page))
        }
    }

    companion object {
        @JvmStatic
        fun newInstance() = BookmarksFragment()
    }
}
