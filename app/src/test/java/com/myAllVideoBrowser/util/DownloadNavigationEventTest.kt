package com.myAllVideoBrowser.util

import androidx.arch.core.executor.ArchTaskExecutor
import androidx.arch.core.executor.TaskExecutor
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import com.myAllVideoBrowser.data.repository.TopPagesRepository
import com.myAllVideoBrowser.ui.main.home.MainViewModel
import org.junit.Assert.*
import org.junit.Test
import org.mockito.Mockito.mock

class DownloadNavigationEventTest {
    @Test fun enteringDownloadsDeliversNonNullTopRequestsToTheSameObserverTypeAsTheScreen() {
        val executor = ArchTaskExecutor.getInstance()
        executor.setDelegate(object : TaskExecutor() {
            override fun executeOnDiskIO(runnable: Runnable) = runnable.run()
            override fun postToMainThread(runnable: Runnable) = runnable.run()
            override fun isMainThread(): Boolean = true
        })
        val store = ViewModelStore()
        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this)
            override val lifecycle: Lifecycle get() = registry
        }
        try {
            val model = MainViewModel(mock(TopPagesRepository::class.java))
            store.put("main", model)
            var delivered = 0
            model.videoListTopEvent.observe(owner) { payload: Unit ->
                assertSame(Unit, payload)
                delivered++
            }
            owner.registry.currentState = Lifecycle.State.STARTED
            repeat(3) { model.requestVideoListTop() }
            assertEquals(3, delivered)
            owner.registry.currentState = Lifecycle.State.DESTROYED
        } finally {
            store.clear()
            executor.setDelegate(null)
        }
    }
}
