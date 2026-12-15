package com.myAllVideoBrowser.util

import android.content.*
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File

object FileLocations {
    data class Location(val display: String, val folder: Uri?, val grantable: Boolean = false)
    internal fun parentDocumentId(id: String): String? {
        if (!id.contains(':')) return null
        val volume = id.substringBefore(':')
        val path = id.substringAfter(':').trim('/')
        return "$volume:" + path.substringBeforeLast('/', "")
    }
    internal fun readableDocumentId(id: String): String? {
        if (!id.contains(':')) return null
        val volume = id.substringBefore(':')
        if (volume != "primary" && !volume.matches(Regex("[a-zA-Z0-9-]+"))) return null
        val root = if (volume == "primary") "/storage/emulated/0" else "/storage/$volume"
        return root + id.substringAfter(':').trim('/').takeIf(String::isNotBlank)?.let { "/$it" }.orEmpty()
    }
    private fun publicFolder(path: String): Location {
        val clean = File(path).canonicalPath
        val primary = "/storage/emulated/0"
        val id = when {
            clean == primary || clean.startsWith("$primary/") -> "primary:" + clean.removePrefix(primary).trimStart('/')
            clean.startsWith("/storage/") -> clean.removePrefix("/storage/").substringBefore('/') + ":" +
                clean.removePrefix("/storage/").substringAfter('/', "")
            else -> null
        }
        val protected = clean.contains("/Android/data/") || clean.contains("/Android/obb/")
        return Location(clean, id?.takeUnless { protected }?.let {
            DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", it)
        })
    }
    fun resolve(context: Context, uri: Uri): Location {
        if (uri.scheme == "file") return publicFolder(File(uri.path.orEmpty()).parent.orEmpty())
        if (uri.authority == "com.android.externalstorage.documents") {
            val id = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull()
            val parent = id?.let(::parentDocumentId)
            if (parent != null) return Location(readableDocumentId(parent) ?: parent,
                if (DocumentsContract.isTreeUri(uri)) DocumentsContract.buildDocumentUriUsingTree(uri, parent)
                else DocumentsContract.buildDocumentUri(uri.authority!!, parent), DocumentsContract.isTreeUri(uri))
        }
        if (uri.authority == "media" && android.os.Build.VERSION.SDK_INT >= 29) {
            runCatching { context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.RELATIVE_PATH,
                MediaStore.MediaColumns.VOLUME_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val path = cursor.getString(0).orEmpty()
                    val volume = cursor.getString(1).orEmpty()
                    val id = (if (volume == "external_primary") "primary" else volume) + ":" + path.trim('/')
                    if (volume.isNotBlank() && path.isNotBlank()) return Location(readableDocumentId(id) ?: id,
                        DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", id))
                }
            } }
        }
        return Location("由系统文件提供者管理\n$uri", null)
    }
    fun open(context: Context, location: Location) {
        val packages = listOf("com.android.fileexplorer", "com.mi.android.globalFileexplorer")
        if (location.folder != null) {
            val intent = Intent(Intent.ACTION_VIEW).setDataAndType(location.folder, DocumentsContract.Document.MIME_TYPE_DIR)
            if (location.grantable) intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            for (pkg in packages + listOf<String?>(null)) {
                try { context.startActivity(Intent(intent).setPackage(pkg)); return } catch (_: Exception) { }
            }
        }
        val launcher = packages.firstNotNullOfOrNull { context.packageManager.getLaunchIntentForPackage(it) }
        val builder = MaterialAlertDialogBuilder(context).setTitle("文件位置")
            .setMessage("文件管理器未提供直接定位此目录的方式。\n\n${location.display}")
            .setPositiveButton("复制位置") { _, _ ->
                (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                    .setPrimaryClip(ClipData.newPlainText("文件位置", location.display))
                Toast.makeText(context, "位置已复制", Toast.LENGTH_SHORT).show()
            }.setNegativeButton("关闭", null)
        if (launcher != null) builder.setNeutralButton("打开文件管理器") { _, _ -> context.startActivity(launcher) }
        builder.show()
    }
}
