package com.myAllVideoBrowser.ui.main.history

import androidx.databinding.ObservableField
import androidx.lifecycle.viewModelScope
import com.myAllVideoBrowser.data.local.room.entity.HistoryItem
import com.myAllVideoBrowser.data.repository.HistoryRepository
import com.myAllVideoBrowser.ui.main.base.BaseViewModel
import com.myAllVideoBrowser.util.scheduler.BaseSchedulers
import io.reactivex.rxjava3.disposables.CompositeDisposable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import javax.inject.Inject

class HistoryViewModel @Inject constructor(
    private val historyRepository: HistoryRepository,
) :
    BaseViewModel() {

    var historyItems = ObservableField<List<HistoryItem>>(emptyList())

    var searchHistoryItems = ObservableField<List<HistoryItem>>(emptyList())

    val searchQuery = ObservableField("")

    val isLoadingHistory = ObservableField(true)


    private val historyExecutor = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        .also { addCloseable(it) }

    override fun start() {
        fetchAllHistory()
    }

    override fun stop() {
    }

    private fun fetchAllHistory() {
        isLoadingHistory.set(true)

        viewModelScope.launch(historyExecutor) {
            val history = historyRepository.getAllHistory().blockingFirst()
            historyItems.set(history)
            isLoadingHistory.set(false)
        }
    }

    fun loadHistory() { fetchAllHistory() }

    fun saveHistory(historyItem: HistoryItem) {
        viewModelScope.launch(historyExecutor) {
            try {
                historyRepository.saveHistory(historyItem)
            } catch (e: Throwable) {
                com.myAllVideoBrowser.util.AppLogger.stackTrace(e)
            }
        }
    }

    fun updateVisitTitle(visit: HistoryItem, title: String) {
        viewModelScope.launch(historyExecutor) {
            runCatching { historyRepository.updateVisitTitle(visit.id, visit.url, title) }
                .onFailure { com.myAllVideoBrowser.util.AppLogger.e("History title update failed: ${it.message}") }
        }
    }

    fun deleteHistory(historyItem: HistoryItem) {
        viewModelScope.launch(historyExecutor) {
            try {
                val newItems = historyItems.get()?.filter { it.id != historyItem.id }
                historyItems.set(newItems)
                historyRepository.deleteHistory(historyItem)
            } catch (e: Throwable) {
                com.myAllVideoBrowser.util.AppLogger.stackTrace(e)
            }
        }
    }

    fun queryHistory(query: String) {
        if (query.isEmpty()) {
            searchHistoryItems.set(emptyList())
        }
        if (query.isNotEmpty()) {
            val filtered = historyItems.get()
                ?.filter { it.url.contains(query) || it.title?.contains(query) ?: false }
            searchHistoryItems.set(filtered ?: emptyList())
        }
    }

    suspend fun clearHistory() = withContext(historyExecutor) {
        isLoadingHistory.set(true)
        try {
            historyRepository.deleteAllHistory()
            historyItems.set(emptyList())
            searchHistoryItems.set(emptyList())
            com.myAllVideoBrowser.util.MediaLibrary.clearPageDates()
        } finally {
            isLoadingHistory.set(false)
        }
    }
}
