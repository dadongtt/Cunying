package com.myAllVideoBrowser.data.local.model

import android.net.Uri
import com.myAllVideoBrowser.util.downloaders.DownloadKind
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class LocalVideo(
    var id: Long,
    var uri: Uri,
    var name: String,
    var size: String = "",
    var downloadedAt: Long = 0,
    var publishedAt: String = "",
    var originalUrl: String = "",
    var durationMillis: Long = 0,
    var sizeBytes: Long = -1,
    var modifiedAt: Long = 0,
    var batchOrder: Int = 0,
    val mimeType: String = "",
    val downloadUrl: String = "",
    val taskId: String = "",
    val isLocalFile: Boolean = false,
    val listedAt: Long = 0,
) {
    val kind: DownloadKind = DownloadKind.fromFile(name, mimeType)
    val formatText: String get() = com.myAllVideoBrowser.util.DownloadFileFormat.label(name, mimeType)
    val durationText: String get() = com.myAllVideoBrowser.util.MediaDuration.format(durationMillis)
    val datesText: String
        get() = if (isLocalFile) {
            "本地文件\n修改：" + dateText(modifiedAt)
        } else {
            "下载：" + dateText(downloadedAt) + "\n发布：" +
                com.myAllVideoBrowser.util.PublicationDates.normalize(publishedAt).ifBlank { "未获取" }
        }

    private fun dateText(time: Long): String =
        if (time > 0) SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(time)) else "未记录"

    val thumbnailPath: Uri
        get() = uri

}
