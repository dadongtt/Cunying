package com.myAllVideoBrowser.data.repository

import com.myAllVideoBrowser.data.local.room.entity.ProgressInfo
import com.myAllVideoBrowser.di.qualifier.LocalData
import io.reactivex.rxjava3.core.Flowable
import javax.inject.Inject
import javax.inject.Singleton

interface ProgressRepository {

    fun getProgressInfos(): Flowable<List<ProgressInfo>>

    fun saveProgressInfo(progressInfo: ProgressInfo)

    fun deleteProgressInfo(progressInfo: ProgressInfo)

    fun trimCompleted(keep: Int)
}

@Singleton
class ProgressRepositoryImpl @Inject constructor(
    @param:LocalData private val localDataSource: ProgressRepository
) : ProgressRepository {
    override fun getProgressInfos(): Flowable<List<ProgressInfo>> {
        return localDataSource.getProgressInfos()
    }

    override fun saveProgressInfo(progressInfo: ProgressInfo) {
        val cancellation = com.myAllVideoBrowser.util.RemovedDownloads.isCleanupPending(progressInfo.id)
        if (!cancellation && progressInfo.downloadStatus == com.myAllVideoBrowser.util.downloaders.generic_downloader.models.VideoTaskState.CANCEL_CLEANUP) return
        if ((cancellation || com.myAllVideoBrowser.util.RemovedDownloads.contains(progressInfo.id)) &&
            progressInfo.downloadStatus != com.myAllVideoBrowser.util.downloaders.generic_downloader.models.VideoTaskState.CANCEL_CLEANUP) return
        // Callers mutate progress entities in place. Caching that same instance can
        // suppress the final SUCCESS write and leave a completed task on screen.
        localDataSource.saveProgressInfo(progressInfo.copy())
    }

    override fun deleteProgressInfo(progressInfo: ProgressInfo) {
        localDataSource.deleteProgressInfo(progressInfo)
    }

    override fun trimCompleted(keep: Int) {
        localDataSource.trimCompleted(keep)
    }
}
