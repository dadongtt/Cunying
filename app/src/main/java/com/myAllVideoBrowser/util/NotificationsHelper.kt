package com.myAllVideoBrowser.util

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.myAllVideoBrowser.R
import com.myAllVideoBrowser.ui.main.home.MainActivity
import com.myAllVideoBrowser.util.downloaders.NotificationReceiver
import com.myAllVideoBrowser.util.downloaders.generic_downloader.models.VideoTaskItem
import com.myAllVideoBrowser.util.downloaders.generic_downloader.models.VideoTaskState
import com.myAllVideoBrowser.util.downloaders.youtubedl_downloader.YoutubeDlDownloaderWorker
import java.io.File
import javax.inject.Singleton

@Singleton
class NotificationsHelper(private val context: Context) {
    companion object {
        const val NOTIFICATION_CHANNEL_ID = "NOTIFICATION_CHANNEL_ID_ALL_DOWNLOADER"
    }

    private val notificationManager =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    init {
        createChannel(context)
    }

    fun createNotificationBuilder(task: VideoTaskItem): Pair<Int, NotificationCompat.Builder> {
        val state = task.taskState
        val detail = if (state == VideoTaskState.ERROR || state == VideoTaskState.ENOSPC) task.errorMessage else task.lineInfo
        val progress = DownloadProgressDisplay(state, task.downloadSize, task.totalSize, task.isLive, detail)

        val builder = NotificationCompat.Builder(
            context, NOTIFICATION_CHANNEL_ID
        ).setOnlyAlertOnce(true)
        val openDownloads = notificationActionOpen()

        builder.setContentTitle(File(task.fileName).name).setContentText(progress.text(context))
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentIntent(openDownloads.actionIntent).addAction(openDownloads)
        progress.percent?.let { builder.setProgress(100, it, false) }

        when (state) {
            VideoTaskState.PREPARE, VideoTaskState.PENDING -> {
                builder.setSmallIcon(android.R.drawable.stat_sys_download_done)
                builder.addAction(createCancelBroadcastMessage(task.mId))
            }

            VideoTaskState.DOWNLOADING -> {
                if (task.isLive) {
                    builder.addAction(createStopAndSaveBroadcastMessage(task.mId))
                } else if (!task.lineInfo.contains("merging", true) && !task.lineInfo.contains("合并")) {
                    builder.addAction(createPauseBroadcastMessage(task.mId))
                }
                builder.addAction(createCancelBroadcastMessage(task.mId))
            }

            VideoTaskState.PAUSE -> {
                builder.addAction(createResumeBroadcastMessage(task.mId))
                builder.addAction(createCancelBroadcastMessage(task.mId))
            }

            VideoTaskState.SUCCESS -> {
                builder.clearActions()
                val actionWatch = notificationActionWatch(task.fileName, task.mId)

                builder.setContentIntent(actionWatch.actionIntent)
                builder.setSmallIcon(android.R.drawable.stat_sys_download_done)
                builder.addAction(openDownloads).addAction(actionWatch)
            }

            VideoTaskState.ERROR, VideoTaskState.ENOSPC -> {
                builder.clearActions()
                builder.setSmallIcon(android.R.drawable.stat_sys_download_done)
                builder.addAction(openDownloads)
                builder.addAction(createResumeBroadcastMessage(task.mId))
            }

            VideoTaskState.CANCEL_CLEANUP -> {
                builder.clearActions()
                    .addAction(createCancelBroadcastMessage(task.mId))
            }

            else -> {}
        }

        return Pair(task.mId.hashCode(), builder)
    }

    fun showNotification(builderPair: Pair<Int, NotificationCompat.Builder>) {
        notificationManager.notify(builderPair.first, builderPair.second.build())
    }

    fun showCleanupPending(id: String, message: String) {
        val openDownloads = notificationActionOpen()
        val builder = NotificationCompat.Builder(context, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_warning).setContentTitle("已取消，待清理")
            .setContentText(message).setOnlyAlertOnce(true).setAutoCancel(true)
            .setContentIntent(openDownloads.actionIntent)
            .addAction(openDownloads).addAction(createCancelBroadcastMessage(id))
        showNotification(Pair(id.hashCode(), builder))
    }

    fun hideNotification(id: Int) {
        notificationManager.cancel(id)
    }


    private fun notificationActionOpen(): NotificationCompat.Action {
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(YoutubeDlDownloaderWorker.IS_FINISHED_DOWNLOAD_ACTION_KEY, false)
        val pendingIntent = PendingIntent.getActivity(context, 2, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Action(
            android.R.drawable.stat_sys_download_done,
            context.resources.getString(R.string.download_open_in_app),
            pendingIntent
        )
    }

    private fun notificationActionWatch(filename: String, taskId: String): NotificationCompat.Action {
        return NotificationCompat.Action(
            android.R.drawable.stat_sys_download_done,
            context.resources.getString(R.string.download_watch_in_app),
            notificationIntentWatch(filename, taskId)
        )
    }

    private fun notificationIntentWatch(filename: String, taskId: String): PendingIntent {
        val filenameFixed = File(filename).name
        val intent = Intent(
            context, MainActivity::class.java
        )
        intent.putExtra(YoutubeDlDownloaderWorker.IS_FINISHED_DOWNLOAD_ACTION_KEY, true)
            .putExtra(YoutubeDlDownloaderWorker.DOWNLOAD_FILENAME_KEY, filenameFixed)
            .putExtra(NotificationReceiver.TASK_ID, taskId)

        return PendingIntent.getActivity(context, taskId.hashCode(), intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun createCancelBroadcastMessage(taskId: String): NotificationCompat.Action {
        val intent = Intent(context, NotificationReceiver::class.java)
        intent.putExtra(NotificationReceiver.TASK_ID, taskId)
        intent.action = NotificationReceiver.ACTION_CANCEL

        return NotificationCompat.Action(
            android.R.drawable.stat_sys_download_done,
            context.resources.getString(R.string.progress_menu_cancel),
            createActionIntent(intent, taskId.hashCode())
        )
    }

    private fun createStopAndSaveBroadcastMessage(taskId: String): NotificationCompat.Action {
        val intent = Intent(context, NotificationReceiver::class.java)
        intent.putExtra(NotificationReceiver.TASK_ID, taskId)
        intent.action = NotificationReceiver.ACTION_STOP_AND_SAVE

        return NotificationCompat.Action(
            android.R.drawable.stat_sys_download_done,
            context.resources.getString(R.string.progress_menu_stop_and_save),
            createActionIntent(intent, taskId.hashCode())!!
        )
    }

    private fun createPauseBroadcastMessage(taskId: String): NotificationCompat.Action {
        val intent = Intent(context, NotificationReceiver::class.java)
        intent.putExtra(NotificationReceiver.TASK_ID, taskId)
        intent.action = NotificationReceiver.ACTION_PAUSE

        return NotificationCompat.Action(
            android.R.drawable.stat_sys_download_done,
            context.resources.getString(R.string.progress_menu_pause),
            createActionIntent(intent, taskId.hashCode())!!
        )
    }

    private fun createResumeBroadcastMessage(taskId: String): NotificationCompat.Action {
        val intent = Intent(context, NotificationReceiver::class.java)
        intent.putExtra(NotificationReceiver.TASK_ID, taskId)
        intent.action = NotificationReceiver.ACTION_RESUME

        return NotificationCompat.Action(
            android.R.drawable.stat_sys_download_done,
            context.resources.getString(R.string.progress_menu_resume),
            createActionIntent(intent, taskId.hashCode())!!
        )
    }

    private fun createActionIntent(actionIntent: Intent, requestCode: Int): PendingIntent? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.getBroadcast(
                context, requestCode, actionIntent, PendingIntent.FLAG_MUTABLE
            )
        } else {
            PendingIntent.getBroadcast(
                context, requestCode, actionIntent, PendingIntent.FLAG_UPDATE_CURRENT
            )
        }
    }

    private fun createChannel(appContext: Context) {
        // Make a channel if necessary
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            // Create the NotificationChannel, but only on API 26+ because
            // the NotificationChannel class is new and not in the support library
            val name = appContext.applicationInfo.loadLabel(appContext.packageManager)
            val importance = NotificationManager.IMPORTANCE_HIGH
            val channel = NotificationChannel(NOTIFICATION_CHANNEL_ID, name, importance)
            channel.setSound(null, null)

            channel.description =
                context.getString(R.string.app_download_channel_description)
            // Add the channel
            notificationManager.createNotificationChannel(channel)
        }
    }
}
