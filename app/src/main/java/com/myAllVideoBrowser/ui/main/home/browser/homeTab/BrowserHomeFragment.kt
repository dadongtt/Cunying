package com.myAllVideoBrowser.ui.main.home.browser.homeTab

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.databinding.Observable
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import com.myAllVideoBrowser.data.local.model.Suggestion
import com.myAllVideoBrowser.data.local.room.entity.HomeShortcut
import com.myAllVideoBrowser.databinding.FragmentBrowserHomeBinding
import com.myAllVideoBrowser.ui.component.adapter.SuggestionAdapter
import com.myAllVideoBrowser.ui.component.adapter.SuggestionListener
import com.myAllVideoBrowser.ui.component.adapter.TopPageAdapter
import com.myAllVideoBrowser.ui.component.dialog.showBookmarkEditor
import com.myAllVideoBrowser.ui.main.home.MainViewModel
import com.myAllVideoBrowser.ui.main.home.browser.BaseWebTabFragment
import com.myAllVideoBrowser.ui.main.home.browser.BrowserListener
import com.myAllVideoBrowser.ui.main.home.browser.TabManagerProvider
import com.myAllVideoBrowser.ui.main.home.browser.webTab.WebTabFactory
import com.myAllVideoBrowser.util.AppUtil
import com.myAllVideoBrowser.R
import kotlinx.coroutines.launch
import javax.inject.Inject

interface BrowserHomeListener : BrowserListener {

    override fun onBrowserReloadClicked() {
    }

    override fun onTabCloseClicked() {
    }

    override fun onBrowserStopClicked() {
    }

}

class BrowserHomeFragment : BaseWebTabFragment() {

    companion object {
        fun newInstance(tabId: String = "home") = BrowserHomeFragment().apply {
            arguments = Bundle().apply { putString("home_window_id", tabId) }
        }
    }

    @Inject
    lateinit var viewModelFactory: ViewModelProvider.Factory

    @Inject
    lateinit var appUtil: AppUtil

    lateinit var binding: FragmentBrowserHomeBinding

    private lateinit var openPageIProvider: TabManagerProvider

    private lateinit var homeViewModel: BrowserHomeViewModel

    private lateinit var mainViewModel: MainViewModel

    private lateinit var topPageAdapter: TopPageAdapter
    private lateinit var shortcutDrag: ItemTouchHelper
    private var originalShortcuts: List<HomeShortcut>? = null
    private var savingShortcuts = false
    private val shortcutsObserver = object : Observable.OnPropertyChangedCallback() {
        override fun onPropertyChanged(sender: Observable?, propertyId: Int) {
            if (originalShortcuts == null) showSavedShortcuts()
        }
    }

    private lateinit var suggestionAdapter: SuggestionAdapter

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        mainViewModel = mainActivity.mainViewModel
        homeViewModel = ViewModelProvider(this, viewModelFactory)[BrowserHomeViewModel::class.java]
        openPageIProvider = mainActivity.mainViewModel.browserServicesProvider!!

        topPageAdapter = TopPageAdapter(itemListener)
        suggestionAdapter = SuggestionAdapter(requireContext(), emptyList(), suggestionListener)

        binding = FragmentBrowserHomeBinding.inflate(inflater, container, false).apply {
            buildWebTabMenu(this.browserHomeMenuButton, true)

            this.viewModel = homeViewModel
            this.browserMenuListener = menuListener
            this.topPagesGrid.layoutManager = GridLayoutManager(requireContext(), 4)
            this.topPagesGrid.adapter = topPageAdapter
            this.homeShortcutCancel.setOnClickListener { cancelShortcutEditing() }
            this.homeShortcutDone.setOnClickListener { saveShortcuts() }

            this.homeEtSearch.setAdapter(suggestionAdapter)
            com.myAllVideoBrowser.ui.component.BrowserSearchMenu.install(this.homeEtSearch, mainActivity.sharedPrefHelper)
            this.homeEtSearch.addTextChangedListener(onInputHomeSearchChangeListener)
            this.homeEtSearch.imeOptions = EditorInfo.IME_ACTION_DONE
            this.homeEtSearch.setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_DONE) {
                    this.homeEtSearch.clearFocus()
                    viewModel?.viewModelScope?.launch {
                        val inputText = (this@apply.homeEtSearch as EditText).text.toString()
                        this@apply.homeEtSearch.text.clear()
                        openNewTab(inputText)
                    }
                    false
                } else false
            }
            this.goButton.setOnClickListener {
                viewModel?.viewModelScope?.launch {
                    val inputText = (this@apply.homeEtSearch as EditText).text.toString()
                    this@apply.homeEtSearch.text.clear()
                    openNewTab(inputText)
                }
            }
        }

        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        bindBrowserMuteIndicator(binding.homeEtSearch, binding.browserMuteIndicator)

        shortcutDrag = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN or ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT, 0,
        ) {
            override fun isLongPressDragEnabled() = false

            override fun onMove(list: RecyclerView, from: RecyclerView.ViewHolder, to: RecyclerView.ViewHolder): Boolean =
                !savingShortcuts && originalShortcuts != null &&
                    topPageAdapter.move(from.bindingAdapterPosition, to.bindingAdapterPosition)

            override fun onSwiped(holder: RecyclerView.ViewHolder, direction: Int) = Unit
        })
        shortcutDrag.attachToRecyclerView(binding.topPagesGrid)
        mainViewModel.homeBookmarksList.addOnPropertyChangedCallback(shortcutsObserver)
        showSavedShortcuts()
        homeViewModel.start()
        val openingUrl = mainViewModel.openedUrl.get()
        val openingText = mainViewModel.openedText.get()

        if (openingUrl != null) {
            openNewTab(openingUrl)
            mainViewModel.openedUrl.set(null)
        }

        if (openingText != null) {
            openNewTab(openingText)
            mainViewModel.openedText.set(null)
        }
    }

    // Bug fix for not updating home page grid after adding new bookmark
    fun representsTab(id: String): Boolean = (arguments?.getString("home_window_id") ?: "home") == id

    override fun onResume() {
        super.onResume()
        mainActivity.updateBrowserNavigationButtons()
        com.myAllVideoBrowser.ui.component.BrowserSearchMenu.refresh(binding.homeEtSearch, mainActivity.sharedPrefHelper)
        if (originalShortcuts == null) showSavedShortcuts()
    }

    override fun onDestroyView() {
        mainViewModel.homeBookmarksList.removeOnPropertyChangedCallback(shortcutsObserver)
        shortcutDrag.attachToRecyclerView(null)
        binding.topPagesGrid.adapter = null
        originalShortcuts = null
        savingShortcuts = false
        super.onDestroyView()
    }

    private fun showSavedShortcuts() {
        topPageAdapter.setData(mainViewModel.homeBookmarksList.get().orEmpty())
    }

    fun cancelShortcutEditing(): Boolean {
        if (originalShortcuts == null) return false
        if (!savingShortcuts) finishShortcutEditing()
        return true
    }

    private fun finishShortcutEditing() {
        originalShortcuts = null
        topPageAdapter.editing = false
        binding.homeShortcutActions.isVisible = false
        showSavedShortcuts()
    }

    private fun saveShortcuts() {
        val original = originalShortcuts ?: return
        if (savingShortcuts) return
        val edited = topPageAdapter.snapshot()
        if (original == edited) {
            finishShortcutEditing()
            return
        }
        savingShortcuts = true
        binding.homeShortcutDone.isEnabled = false
        binding.homeShortcutCancel.isEnabled = false
        val editorView = view
        mainViewModel.saveHomeShortcuts(original, edited) { saved ->
            if (view !== editorView || editorView == null) return@saveHomeShortcuts
            savingShortcuts = false
            binding.homeShortcutDone.isEnabled = true
            binding.homeShortcutCancel.isEnabled = true
            if (saved) finishShortcutEditing()
            else Toast.makeText(requireContext(), R.string.home_shortcut_save_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private val suggestionListener = object : SuggestionListener {
        override fun onItemClicked(suggestion: Suggestion) {
            openNewTab(suggestion.content)
        }
    }

    private fun openNewTab(input: String) {
        if (input.isNotEmpty()) {
            openPageIProvider.getOpenTabEvent().value = WebTabFactory.createWebTabFromInput(input)
        }
    }

    private val onInputHomeSearchChangeListener = object : TextWatcher {
        override fun afterTextChanged(s: Editable) {
            val input = s.toString()
            homeViewModel.searchTextInput.set(input)
            if (!(input.startsWith("http://") || input.startsWith("https://"))) {
                homeViewModel.showSuggestions()
            }
            homeViewModel.homePublishSubject.onNext(input)
        }

        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {
        }

        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
        }
    }

    private val itemListener = object : TopPageAdapter.TopPagesListener {
        override fun onItemClicked(shortcut: HomeShortcut) {
            mainViewModel.browserServicesProvider?.openHomeBookmark(shortcut.link)
        }

        override fun onItemLongClicked(holder: TopPageAdapter.TopPageViewHolder) {
            if (savingShortcuts) return
            if (originalShortcuts == null) {
                originalShortcuts = topPageAdapter.snapshot()
                topPageAdapter.editing = true
                binding.homeShortcutActions.isVisible = true
            }
            shortcutDrag.startDrag(holder)
        }

        override fun onEditClicked(shortcut: HomeShortcut) {
            if (!savingShortcuts) editShortcut(shortcut)
        }

        override fun onRemoveClicked(shortcut: HomeShortcut) {
            if (!savingShortcuts) topPageAdapter.remove(shortcut.id)
        }
    }

    private fun editShortcut(page: HomeShortcut) {
        showBookmarkEditor(requireContext(), R.string.home_shortcut_edit, page.name, page.link) { name, url, complete ->
            if (topPageAdapter.snapshot().any { it.id != page.id && it.link == url }) {
                complete(R.string.bookmark_duplicate_address)
            } else {
                topPageAdapter.update(page.copy(
                    name = name,
                    link = url,
                    favicon = page.favicon.takeIf { url == page.link },
                ))
                complete(null)
            }
        }
    }

    private val menuListener = object : BrowserHomeListener {
        override fun onBrowserMenuClicked() {
            showPopupMenu()
        }

        override fun onShowLogsClicked() {

        }
    }

    override fun shareWebLink() {}

    override fun bookmarkCurrentUrl() {}
}
