package com.myAllVideoBrowser.util

//import com.allVideoDownloaderXmaster.OpenForTesting

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.core.net.toFile
import com.myAllVideoBrowser.R
import java.io.File
import javax.inject.Inject

//@OpenForTesting
class IntentUtil @Inject constructor(private val fileUtil: FileUtil) {

    @Deprecated("This old method is deprecated")
    fun openVideoFolder(context: Context?, path: String) {
        context?.let {
            val intent = Intent(Intent.ACTION_VIEW)
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val photoURI = FileProvider.getUriForFile(
                context,
                context.applicationContext.packageName + ".provider",
                File("${context.filesDir.path}/${FileUtil.FOLDER_NAME}")
            )

            intent.setDataAndType(photoURI, DocumentsContract.Document.MIME_TYPE_DIR)

            if (intent.resolveActivity(it.packageManager) != null) {
                it.startActivity(intent)
            } else {
                Toast.makeText(
                    it,
                    it.getString(R.string.settings_message_open_folder),
                    Toast.LENGTH_SHORT
                )
                    .show()
            }
        }
    }

    fun shareFile(context: Context, uri: Uri, mime: String) {
        try {
            val shared = if (fileUtil.isFileApiSupportedByUri(context, uri)) {
                FileProvider.getUriForFile(context, context.applicationContext.packageName + ".provider", uri.toFile())
            } else uri
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mime
                clipData = ClipData.newRawUri("", shared)
                putExtra(Intent.EXTRA_STREAM, shared)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, null))
        } catch (_: Exception) {
            Toast.makeText(context, R.string.video_share_message, Toast.LENGTH_SHORT).show()
        }
    }
}
