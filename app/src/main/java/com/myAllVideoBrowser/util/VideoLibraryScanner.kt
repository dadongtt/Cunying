package com.myAllVideoBrowser.util

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.content.edit
import com.myAllVideoBrowser.data.local.model.LocalVideo
import com.myAllVideoBrowser.util.downloaders.DownloadKind
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

/** Read each authorized tree once, reconciling indexed downloads and listing its own direct files. */
object VideoLibraryScanner {
    data class Result(
        val files: List<MediaLibrary.Entry>,
        val missing: Set<String>,
        val localFiles: List<LocalVideo>,
        val complete: Boolean,
    )

    private data class Child(val id: String, val name: String?, val size: Long, val modifiedAt: Long,
        val mimeType: String, val flags: Int)

    fun selectedTrees(context: Context): Map<Uri, Set<DownloadKind>> =
        DownloadKind.entries.mapNotNull { kind ->
            StorageLocations.tree(context, kind.key)?.let { it to kind }
        }.groupBy({ it.first }, { it.second }).mapValues { it.value.toSet() }

    fun fileKey(uri: Uri): String = when {
        uri.scheme == "file" -> "file:${uri.path}"
        uri.scheme == "content" && (uri.pathSegments.firstOrNull() == "document" && uri.pathSegments.size == 2 ||
            uri.pathSegments.firstOrNull() == "tree" && uri.pathSegments.size == 4 && uri.pathSegments[2] == "document") -> {
            LocalFolderFiles.documentKey(uri.authority.orEmpty(), DocumentsContract.getDocumentId(uri))
        }
        else -> uri.toString()
    }

    suspend fun scan(context: Context, known: List<MediaLibrary.Entry>, selected: Map<Uri, Set<DownloadKind>>): Result {
        var complete = true
        val found = mutableListOf<MediaLibrary.Entry>()
        val missing = mutableSetOf<String>()
        val files = mutableMapOf<File, MutableList<Pair<File, MediaLibrary.Entry>>>()
        val trees = mutableMapOf<Uri, MutableList<MediaLibrary.Entry>>()
        for (entry in known) {
            currentCoroutineContext().ensureActive()
            val uri = Uri.parse(entry.uri)
            when {
                uri.scheme == "file" -> {
                    val file = File(uri.path ?: continue)
                    val parent = file.parentFile ?: continue
                    files.getOrPut(parent, ::mutableListOf).add(file to entry)
                }
                DocumentsContract.isTreeUri(uri) -> {
                    val tree = DocumentsContract.buildTreeDocumentUri(uri.authority, DocumentsContract.getTreeDocumentId(uri))
                    trees.getOrPut(tree, ::mutableListOf).add(entry)
                }
                uri.scheme == "content" -> try {
                    val cursor = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                        null, null, null)
                    if (cursor == null) complete = false
                    cursor?.use {
                        if (!cursor.moveToFirst()) missing += entry.uri
                        else found += entry.copy(name = cursor.getString(0) ?: entry.name,
                            sizeBytes = if (cursor.isNull(1)) entry.sizeBytes else cursor.getLong(1))
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { complete = false }
            }
        }
        for ((folder, entries) in files) {
            currentCoroutineContext().ensureActive()
            val names = folder.list()?.toHashSet()
            if (names == null) {
                complete = false
                continue
            }
            for ((file, entry) in entries) {
                if (file.name !in names) missing += entry.uri
                else found += entry.copy(sizeBytes = file.length(), modifiedAt = file.lastModified())
            }
        }

        val localByTree = mutableMapOf<Uri, Map<DownloadKind, List<Child>>>()
        for (root in trees.keys + selected.keys) {
            currentCoroutineContext().ensureActive()
            val kinds = selected[root].orEmpty()
            val savingBefore = if (kinds.isEmpty()) emptySet() else StorageLocations.savingNames(root)
            val children = readChildren(context, root)
            if (children == null) {
                complete = false
                continue
            }
            trees[root]?.let { entries ->
                val byId = children.associateBy { it.id }
                for (entry in entries) {
                    val child = byId[DocumentsContract.getDocumentId(Uri.parse(entry.uri))]
                    if (child == null) missing += entry.uri
                    else found += entry.copy(name = child.name ?: entry.name,
                        sizeBytes = child.size.takeIf { it >= 0 } ?: entry.sizeBytes,
                        modifiedAt = child.modifiedAt.takeIf { it > 0 } ?: entry.modifiedAt)
                }
            }
            if (kinds.isEmpty()) continue
            val savingNames = savingBefore + StorageLocations.savingNames(root)
            localByTree[root] = children.mapNotNull { child ->
                val name = child.name ?: return@mapNotNull null
                if (name in savingNames || child.mimeType == Document.MIME_TYPE_DIR ||
                    child.flags and Document.FLAG_VIRTUAL_DOCUMENT != 0) return@mapNotNull null
                LocalFolderFiles.kind(name, child.mimeType, kinds)?.let { it to child }
            }.groupBy({ it.first }, { it.second })
        }

        val localFiles = listLocalFiles(context, localByTree, selected, known.filterNot { it.uri in missing })
        return Result(found, missing, localFiles, complete)
    }

    private suspend fun readChildren(context: Context, root: Uri): List<Child>? = try {
        val query = DocumentsContract.buildChildDocumentsUriUsingTree(root, DocumentsContract.getTreeDocumentId(root))
        val authority = root.authority
        context.contentResolver.query(query, arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_MIME_TYPE, Document.COLUMN_FLAGS),
            null, null, null)?.use { cursor ->
            if (cursor.extras.getBoolean(DocumentsContract.EXTRA_LOADING)) return null
            buildList {
                while (cursor.moveToNext()) {
                    currentCoroutineContext().ensureActive()
                    val id = cursor.getString(0) ?: continue
                    // The provider can return the original display name for a trashed file.
                    if (LocalFolderFiles.isTrashedDocument(authority, id)) continue
                    add(Child(id, cursor.getString(1), if (cursor.isNull(2)) -1 else cursor.getLong(2),
                        cursor.getLong(3), cursor.getString(4).orEmpty(), cursor.getInt(5)))
                }
            }
        }
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) { null }

    private suspend fun listLocalFiles(context: Context, localByTree: Map<Uri, Map<DownloadKind, List<Child>>>,
        selected: Map<Uri, Set<DownloadKind>>, known: List<MediaLibrary.Entry>): List<LocalVideo> {
        if (localByTree.isEmpty()) return emptyList()
        val names = localByTree.values.asSequence().flatMap { it.values.asSequence().flatten() }
            .mapTo(HashSet()) { it.name }
        val indexed = HashSet<String>()
        for (entry in known) {
            currentCoroutineContext().ensureActive()
            val uri = Uri.parse(entry.uri)
            indexed += fileKey(uri)
            if (uri.authority == "media" && entry.name in names) mediaStoreKey(context, uri)?.let(indexed::add)
        }
        val order = context.getSharedPreferences("local_folder_order", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val rows = mutableListOf<LocalVideo>()
        val nextOrders = mutableMapOf<String, String>()
        for ((root, candidates) in localByTree) {
            for (kind in selected[root].orEmpty()) {
                currentCoroutineContext().ensureActive()
                val orderKey = "${kind.key}:$root"
                val previous = order.getString(orderKey, null)?.let { encoded ->
                    runCatching {
                        val json = JSONObject(encoded)
                        json.keys().asSequence().associateWith { json.getLong(it) }
                    }.getOrNull()
                }
                val documents = candidates[kind].orEmpty().filter {
                    LocalFolderFiles.documentKey(root.authority.orEmpty(), it.id) !in indexed
                }
                val times = LocalFolderFiles.listedTimes(previous, documents.associate { it.id to it.modifiedAt }, now)
                if (previous != times) nextOrders[orderKey] = JSONObject(times).toString()
                for (child in documents) {
                    val uri = DocumentsContract.buildDocumentUriUsingTree(root, child.id)
                    rows += LocalVideo(uri.hashCode().toLong(), uri, checkNotNull(child.name),
                        size = if (child.size < 0) "未知大小" else FileUtil.getFileSizeReadable(child.size.toDouble()),
                        sizeBytes = child.size, modifiedAt = child.modifiedAt, mimeType = child.mimeType,
                        isLocalFile = true, listedAt = times.getValue(child.id))
                }
            }
        }
        currentCoroutineContext().ensureActive()
        if (nextOrders.isNotEmpty()) order.edit { nextOrders.forEach { (key, value) -> putString(key, value) } }
        return rows.sortedWith(compareByDescending<LocalVideo> { it.listedAt }.thenByDescending { it.modifiedAt }
            .thenBy { it.name }.thenBy { it.uri.toString() }).distinctBy { fileKey(it.uri) }
    }

    private fun mediaStoreKey(context: Context, uri: Uri): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        return runCatching {
            context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.VOLUME_NAME,
                MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.DISPLAY_NAME),
                null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                val volume = cursor.getString(0)?.takeIf(String::isNotBlank) ?: return@use null
                val folder = cursor.getString(1)?.trim('/') ?: return@use null
                val name = cursor.getString(2)?.takeIf(String::isNotBlank) ?: return@use null
                val documentId = (if (volume == "external_primary") "primary" else volume) + ":" +
                    listOf(folder, name).filter(String::isNotBlank).joinToString("/")
                LocalFolderFiles.documentKey("com.android.externalstorage.documents", documentId)
            }
        }.getOrNull()
    }
}
