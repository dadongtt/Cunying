package com.myAllVideoBrowser.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.content.edit
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap

/** Independently chosen directories may refer to the same persisted Android grant. */
object StorageLocations {
    const val VIDEO = "video"
    const val IMAGE = "image"
    const val AUDIO = "audio"
    const val OTHER = "other"
    private const val PRESET_AUTHORITY = "com.android.externalstorage.documents"
    private const val PRESET_BASE = "primary:002"
    private const val PRESET_IMAGES = "$PRESET_BASE/图片"
    private val saving = ConcurrentHashMap.newKeySet<Pair<Uri, String>>()
    private fun prefs(context: Context) = context.getSharedPreferences("media_destinations", 0)
    fun selectedTree(context: Context, kind: String): Uri? = prefs(context).getString(kind, null)?.let(Uri::parse)
    fun tree(context: Context, kind: String): Uri? =
        selectedTree(context, kind) ?: if (kind == AUDIO) selectedTree(context, VIDEO) else null
    fun select(context: Context, kind: String, uri: Uri?) = select(context, uri, listOf(kind))

    internal fun presetFolderPickerStart(kind: String): Uri =
        DocumentsContract.buildDocumentUri(PRESET_AUTHORITY, presetDocumentId(kind))

    internal fun presetFolderName(kind: String): String = presetDocumentId(kind).substringAfter(':')

    internal fun isPresetApplied(context: Context, kind: String): Boolean {
        val tree = DocumentsContract.buildTreeDocumentUri(PRESET_AUTHORITY, presetDocumentId(kind))
        return presetKinds(kind).all { selectedTree(context, it) == tree } &&
            context.contentResolver.persistedUriPermissions.any {
                it.uri == tree && it.isReadPermission && it.isWritePermission
            }
    }

    internal fun selectPreset(context: Context, kind: String, uri: Uri): Boolean {
        if (uri.authority != PRESET_AUTHORITY || DocumentsContract.getTreeDocumentId(uri) != presetDocumentId(kind)) {
            return false
        }
        select(context, uri, presetKinds(kind))
        return true
    }

    private fun presetDocumentId(kind: String): String = if (kind == IMAGE) PRESET_IMAGES else PRESET_BASE
    private fun presetKinds(kind: String): List<String> = if (kind == IMAGE) listOf(IMAGE) else listOf(VIDEO, AUDIO, OTHER)

    private fun select(context: Context, uri: Uri?, kinds: List<String>) {
        if (uri != null) context.contentResolver.takePersistableUriPermission(uri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        prefs(context).edit {
            for (kind in kinds) {
                if (uri == null) remove(kind) else putString(kind, uri.toString())
            }
        }
    }
    fun description(context: Context, kind: String): String = tree(context, kind)?.let {
        Uri.decode(DocumentsContract.getTreeDocumentId(it))
    } ?: when {
        kind == IMAGE -> "Pictures/Cunying（默认）"
        FileUtil.IS_APP_DATA_DIR_USE && FileUtil.IS_EXTERNAL_STORAGE_USE -> "外部存储中的应用目录（默认）"
        !FileUtil.IS_EXTERNAL_STORAGE_USE -> "应用内部目录（默认）"
        else -> "Download（默认）"
    }
    private fun directory(tree: Uri): Uri = DocumentsContract.buildDocumentUriUsingTree(tree,
        DocumentsContract.getTreeDocumentId(tree))
    fun find(context: Context, kind: String, name: String): Uri? =
        tree(context, kind)?.let { findInTree(context, it, name) }

    fun findInTree(context: Context, tree: Uri, name: String): Uri? {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        context.contentResolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) if (cursor.getString(1) == name) {
                return DocumentsContract.buildDocumentUriUsingTree(tree, cursor.getString(0))
            }
        }
        return null
    }
    fun savingNames(tree: Uri): Set<String> =
        saving.filter { it.first == tree }.mapTo(HashSet()) { it.second }

    internal fun savedDocumentOwner(uri: Uri, taskId: String): String =
        when (runCatching { MediaLibrary.find(uri)?.taskId }.getOrNull().orEmpty()) {
            "" -> "unknown"
            taskId -> "same_task"
            else -> "other_task"
        }

    fun saveDownload(context: Context, tree: Uri, name: String, mime: String, input: InputStream, taskId: String = "") {
        val destination = tree to name
        check(saving.add(destination)) { "保存目录中已有同名文件正在写入" }
        try {
            discardInterruptedSave(context, taskId)
            findInTree(context, tree, name)?.let { existing ->
                if (taskId.isNotBlank()) AppLogger.download {
                    val bytes = runCatching { context.contentResolver.openFileDescriptor(existing, "r")?.use { it.statSize } }
                        .getOrNull()?.takeIf { it >= 0 }
                    "task=$taskId stage=save conflict name=$name existingBytes=$bytes ownership=${savedDocumentOwner(existing, taskId)}"
                }
                error("保存目录中已存在同名文件")
            }
            val uri = checkNotNull(DocumentsContract.createDocument(context.contentResolver, directory(tree), mime, name)) {
                "无法在保存目录创建文件"
            }
            val pendingKey = "saving:$taskId"
            try {
                if (taskId.isNotBlank()) {
                    check(prefs(context).edit().putString(pendingKey, uri.toString()).commit()) {
                        "无法记录待保存文件"
                    }
                }
                checkNotNull(context.contentResolver.openOutputStream(uri, "w")) { "无法打开新文件进行写入" }
                    .use { input.copyTo(it) }
                MediaLibrary.register(name, uri, mime, taskId)
            } catch (error: Throwable) {
                val deleted = runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }.getOrDefault(false)
                if (taskId.isNotBlank()) {
                    if (deleted) prefs(context).edit { remove(pendingKey) }
                    AppLogger.download { "task=$taskId stage=save_cleanup source=write_failure deleted=$deleted" }
                }
                throw error
            }
            if (taskId.isNotBlank()) prefs(context).edit { remove(pendingKey) }
        } finally {
            saving.remove(destination)
        }
    }

    // Only a document created by this task can be discarded after an interrupted write.
    internal fun discardInterruptedSave(context: Context, taskId: String) {
        if (taskId.isBlank()) return
        val store = prefs(context)
        val key = "saving:$taskId"
        val uri = store.getString(key, null)?.let(Uri::parse) ?: return
        val resolver = context.contentResolver
        try {
            val result = if (MediaLibrary.find(uri) != null) "registered_file_kept" else {
                val exists = try {
                    checkNotNull(resolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null)) {
                        "无法检查上次保存留下的文件"
                    }.use { it.moveToFirst() }
                } catch (_: FileNotFoundException) {
                    false
                }
                check(!exists || DocumentsContract.deleteDocument(resolver, uri)) { "上次未保存完的文件删除失败" }
                if (exists) "deleted" else "already_missing"
            }
            store.edit { remove(key) }
            AppLogger.download { "task=$taskId stage=save_cleanup source=interrupted_write result=$result" }
        } catch (error: Exception) {
            AppLogger.e { "[下载诊断] task=$taskId stage=save_cleanup source=interrupted_write result=failed reason=${error.message}" }
            throw error
        }
    }
    fun remember(context: Context, id: String, kind: String) {
        val key = "task:$id"
        val store = prefs(context)
        if (!store.contains(key)) {
            val tree = tree(context, kind)
            store.edit {
                putString(key, tree?.toString().orEmpty())
                if (tree == null) putString("task_default:$id", FileUtil.defaultFolder(context).absolutePath)
            }
        }
    }

    fun taskTree(context: Context, id: String, kind: String): Uri? {
        val saved = prefs(context).getString("task:$id", null) ?: return tree(context, kind)
        return saved.takeIf(String::isNotBlank)?.let(Uri::parse)
    }

    fun taskDefaultFolder(context: Context, id: String): File? =
        if (id.isBlank()) null else prefs(context).getString("task_default:$id", null)?.let(::File)

    fun forget(context: Context, id: String) = prefs(context).edit {
        remove("task:$id")
        remove("task_default:$id")
    }

}
