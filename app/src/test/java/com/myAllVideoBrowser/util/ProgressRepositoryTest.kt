package com.myAllVideoBrowser.util

import com.myAllVideoBrowser.data.local.room.entity.ProgressInfo
import com.myAllVideoBrowser.data.repository.ProgressRepository
import com.myAllVideoBrowser.data.repository.ProgressRepositoryImpl
import com.myAllVideoBrowser.util.downloaders.generic_downloader.models.VideoTaskState
import io.reactivex.rxjava3.core.Flowable
import org.junit.Assert.*
import org.junit.Test

class ProgressRepositoryTest {
    @Test fun cancellationCleanupCanReportFailureButCannotResurrectAfterSuccessfulDeletion() {
        val saved = mutableListOf<ProgressInfo>()
        val storage = object : ProgressRepository {
            override fun getProgressInfos() = Flowable.just(saved.toList())
            override fun saveProgressInfo(progressInfo: ProgressInfo) { saved.add(progressInfo) }
            override fun deleteProgressInfo(progressInfo: ProgressInfo) {}
            override fun trimCompleted(keep: Int) {}
        }
        val repository = ProgressRepositoryImpl(storage)
        val id = "cancel-cleanup-late-callback"
        RemovedDownloads.markPending(id)
        repository.saveProgressInfo(ProgressInfo(id = id, downloadStatus = VideoTaskState.ERROR))
        repository.saveProgressInfo(ProgressInfo(id = id, downloadStatus = VideoTaskState.SUCCESS))
        repository.saveProgressInfo(ProgressInfo(id = id, downloadStatus = VideoTaskState.CANCEL_CLEANUP))
        assertEquals(listOf(VideoTaskState.CANCEL_CLEANUP), saved.map { it.downloadStatus })
        RemovedDownloads.finishCleanup(id)
        repository.saveProgressInfo(ProgressInfo(id = id, downloadStatus = VideoTaskState.CANCEL_CLEANUP))
        assertEquals(1, saved.size)
    }
    @Test fun removedTaskCannotBeResurrectedByALateWorkerCallback() {
        val saved = mutableListOf<ProgressInfo>()
        val storage = object : ProgressRepository {
            override fun getProgressInfos() = Flowable.just(saved.toList())
            override fun saveProgressInfo(progressInfo: ProgressInfo) { saved.add(progressInfo) }
            override fun deleteProgressInfo(progressInfo: ProgressInfo) {}
            override fun trimCompleted(keep: Int) {}
        }
        val id = "removed-task-regression"
        RemovedDownloads.mark(id)
        ProgressRepositoryImpl(storage).saveProgressInfo(ProgressInfo(id = id, downloadStatus = VideoTaskState.ERROR))
        assertTrue(saved.isEmpty())
    }
    @Test fun finalSuccessIsSavedWhenCallerReusesAMutableProgressObject() {
        val saved = mutableListOf<ProgressInfo>()
        val storage = object : ProgressRepository {
            override fun getProgressInfos() = Flowable.just(saved.toList())
            override fun saveProgressInfo(progressInfo: ProgressInfo) { saved.add(progressInfo) }
            override fun deleteProgressInfo(progressInfo: ProgressInfo) {}
            override fun trimCompleted(keep: Int) {}
        }
        val repository = ProgressRepositoryImpl(storage)
        val progress = ProgressInfo(id = "download-1", downloadStatus = VideoTaskState.DOWNLOADING)
        repository.saveProgressInfo(progress)
        progress.downloadStatus = VideoTaskState.SUCCESS
        progress.progressDownloaded = 1024
        repository.saveProgressInfo(progress)
        assertEquals(2, saved.size)
        assertEquals(VideoTaskState.DOWNLOADING, saved.first().downloadStatus)
        assertEquals(VideoTaskState.SUCCESS, saved.last().downloadStatus)
        assertNotSame(progress, saved.last())
    }
}
