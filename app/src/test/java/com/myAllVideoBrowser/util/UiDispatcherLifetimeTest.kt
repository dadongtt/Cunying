package com.myAllVideoBrowser.util

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.myAllVideoBrowser.data.repository.ProgressRepository
import com.myAllVideoBrowser.data.repository.TopPagesRepository
import com.myAllVideoBrowser.ui.main.base.BaseViewModel
import com.myAllVideoBrowser.ui.main.home.MainViewModel
import com.myAllVideoBrowser.ui.main.progress.ProgressViewModel
import com.myAllVideoBrowser.util.downloaders.SystemDownloadManager
import com.myAllVideoBrowser.data.repository.VideoRepository
import com.myAllVideoBrowser.ui.main.home.browser.detectedVideos.VideoDetectionTabViewModel
import com.myAllVideoBrowser.ui.main.home.browser.detectedVideos.GlobalVideoDetectionModel
import com.myAllVideoBrowser.util.proxy_utils.OkHttpProxyClient
import com.myAllVideoBrowser.util.scheduler.BaseSchedulers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

class UiDispatcherLifetimeTest {
    @Test fun mainInterfaceExecutorsTerminateWhenTheOwnerIsCleared() {
        verifyLifetime(MainViewModel(mock(TopPagesRepository::class.java)))
    }

    @Test fun downloadInterfaceExecutorsTerminateWhenTheOwnerIsCleared() {
        verifyLifetime(ProgressViewModel(
            mock(ProgressRepository::class.java),
            mock(SystemDownloadManager::class.java),
            mock(FileUtil::class.java)
        ))
    }

    @Test fun pageDetectionExecutorSurvivesStopAndTerminatesWithItsOwner() {
        verifyLifetime(VideoDetectionTabViewModel(mock(VideoRepository::class.java),
            mock(BaseSchedulers::class.java), mock(OkHttpProxyClient::class.java)), 1)
    }

    @Test fun globalDetectionAlsoReleasesTheInheritedExecutor() {
        verifyLifetime(GlobalVideoDetectionModel(mock(VideoRepository::class.java),
            mock(BaseSchedulers::class.java), mock(OkHttpProxyClient::class.java)), 1)
    }

    private fun verifyLifetime(model: BaseViewModel, expectedCount: Int = 2) {
        val store = ViewModelStore()
        val provider = ViewModelProvider(store, object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T = modelClass.cast(model)!!
        })
        val ownedModel = provider[model.javaClass]
        val executors = generateSequence<Class<*>>(model.javaClass) { it.superclass }.flatMap { it.declaredFields.asSequence() }
            .filter { ExecutorCoroutineDispatcher::class.java.isAssignableFrom(it.type) }
            .map {
                it.isAccessible = true
                (it.get(ownedModel) as ExecutorCoroutineDispatcher).executor as ExecutorService
            }.toList()
        try {
            assertEquals(expectedCount, executors.size)
            executors.forEach { it.submit { }.get(3, TimeUnit.SECONDS) }
            ownedModel.stop()
            // A stop event does not end the resource ownership of the ViewModel.
            executors.forEach { it.submit { }.get(3, TimeUnit.SECONDS) }

            store.clear()
            executors.forEach { assertTrue(it.awaitTermination(3, TimeUnit.SECONDS)) }
        } finally {
            store.clear()
            executors.forEach { it.shutdownNow() }
        }
    }
}
