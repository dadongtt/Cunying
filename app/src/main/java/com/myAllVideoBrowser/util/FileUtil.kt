package com.myAllVideoBrowser.util

//import com.allVideoDownloaderXmaster.OpenForTesting
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.Intent.ACTION_MEDIA_SCANNER_SCAN_FILE
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.annotation.RequiresApi
import androidx.core.net.toFile
import androidx.core.net.toUri
import com.myAllVideoBrowser.R
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.file.Files
import java.text.DecimalFormat
import java.util.Arrays
import javax.inject.Inject

//@OpenForTesting
class FileUtil @Inject constructor() {

    companion object {
        var INITIIALIZED = false

        // For downloads and tmp data
        var IS_EXTERNAL_STORAGE_USE = true

        // For downloads
        var IS_APP_DATA_DIR_USE = false

        const val FOLDER_NAME = "SuperX"
        const val TMP_DATA_FOLDER_NAME = "superx_tmp_data"

        internal fun downloadTemporaryRoot(cacheRoot: File) = File(cacheRoot, TMP_DATA_FOLDER_NAME)

        private const val KB = 1024
        private const val MB = 1024 * 1024
        private const val GB = 1024 * 1024 * 1024

        // 10MB
        private const val FREE_SPACE_TRESHOLD = 10 * 1024 * 1024

        fun getFileSizeReadable(length: Double): String {

            val decimalFormat = DecimalFormat("#.##")
            return when {
                length > GB -> decimalFormat.format(length / GB) + " GB"
                length > MB -> decimalFormat.format(length / MB) + " MB"
                length > KB -> decimalFormat.format(length / KB) + " KB"
                else -> decimalFormat.format(length) + " B"
            }
        }

        internal fun getFreeDiskSpace(
            path: File,
            volumeFor: (File) -> Any?,
            availableBytes: (File) -> Long? = ::readDirectorySpace
        ): Long? {
            return try {
                val target = path.canonicalFile
                val volume = volumeFor(target) ?: return null
                var directory: File? = target
                while (directory != null) {
                    if (directory != target && volumeFor(directory) != volume) return null
                    availableBytes(directory)?.let { return it }
                    directory = directory.parentFile
                }
                null
            } catch (_: Exception) {
                null
            }
        }

        private fun readDirectorySpace(path: File): Long? {
            val mode = try {
                Os.stat(path.path).st_mode
            } catch (error: ErrnoException) {
                if (error.errno == OsConstants.ENOENT) return null
                throw error
            }
            if (!OsConstants.S_ISDIR(mode)) throw IOException("Not a directory")
            return StatFs(path.path).availableBytes
        }

        fun calculateFolderSize(directory: File): Long {
            var length = 0L
            if (directory.isDirectory) {
                for (file in directory.listFiles() ?: emptyArray()) {
                    length += calculateFolderSize(file)
                }
            } else {
                length += directory.length()
            }
            return length
        }

        fun defaultFolder(context: Context): File = when {
            IS_EXTERNAL_STORAGE_USE && !IS_APP_DATA_DIR_USE ->
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            IS_EXTERNAL_STORAGE_USE -> File(context.getExternalFilesDir(null) ?: context.filesDir, FOLDER_NAME)
            else -> File(context.filesDir, FOLDER_NAME)
        }

        fun isExternalStorageWritable(): Boolean {
            return Environment.getExternalStorageState() == Environment.MEDIA_MOUNTED
        }
    }

    val folderDir: File
        get() {
            if (!INITIIALIZED) {
                throw Error("File Util Not Initialized")
            }

            return defaultFolder(ContextUtils.getApplicationContext())
        }

    fun isDefaultDownloadNameTaken(context: Context, name: String): Boolean {
        val target = folderDir.resolve(name)
        return target.exists() || (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q &&
            !isFileApiSupportedByUri(context, Uri.fromFile(target)) &&
            isDownloadExists(context.contentResolver, name))
    }

    val tmpDir: File
        get() {
            if (!INITIIALIZED) {
                throw Error("File Util Not Initialized")
            }

            val context = ContextUtils.getApplicationContext()

            return getTmpDataDir(context, IS_EXTERNAL_STORAGE_USE)
        }

    val listFiles: Map<String, Pair<Long, Uri>>
        get() {
            val context = ContextUtils.getApplicationContext()
            val result = mutableMapOf<String, Pair<Long, Uri>>()

            val externalPrivateFilesObjs = getPrivateDownloadsDirFilesObj(context, true)
            val internalPrivateFilesObjs = getPrivateDownloadsDirFilesObj(context, false)
            if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q) {
                val externalPublicFilesObjs = getPublicDownloadsDirFilesObjOld(context, true)
                val internalPublicFilesObjs = getPublicDownloadsDirFilesObjOld(context, false)
                result.putAll(externalPublicFilesObjs)
                result.putAll(internalPublicFilesObjs)
            } else {
                val externalPublicFilesObjsNew = getPublicDownloadsDirFilesObjNew()
                result.putAll(externalPublicFilesObjsNew)
            }
            result.putAll(externalPrivateFilesObjs)
            result.putAll(internalPrivateFilesObjs)
            MediaLibrary.entries().forEach { entry ->
                val uri = Uri.parse(entry.uri)
                if (MediaLibrary.existsForListing(context, uri)) result[entry.name] = Pair(entry.uri.hashCode().toLong(), uri)
            }

            return result

        }

    internal fun downloadStorageError(context: Context, directory: File): String? {
        val availableBytes = getFreeDiskSpace(directory, volumeFor = { path ->
            val appData = context.dataDir.canonicalPath
            if (path.path == appData || path.path.startsWith(appData + File.separator)) {
                appData
            } else {
                context.getSystemService(StorageManager::class.java)?.getStorageVolume(path)
                    ?.takeIf { it.state == Environment.MEDIA_MOUNTED }
            }
        })
        return when {
            availableBytes == null -> context.getString(R.string.download_storage_unavailable)
            availableBytes <= FREE_SPACE_TRESHOLD -> context.getString(R.string.download_storage_low)
            else -> null
        }
    }

    fun isFileWithNameNotExists(context: Context, uri: Uri, newName: String): Boolean {
        if (uri.scheme == "content") {
            val oldName = MediaLibrary.find(uri)?.name ?: getDisplayName(context, uri)
            val extension = oldName.substringAfterLast('.', "")
            val target = FileNameCleaner.cleanFileName(newName) + if (extension.isEmpty()) "" else ".$extension"
            if (!DocumentsContract.isTreeUri(uri)) return true
            val tree = DocumentsContract.buildTreeDocumentUri(uri.authority, DocumentsContract.getTreeDocumentId(uri))
            return StorageLocations.findInTree(context, tree, target).let { it == null || it == uri }
        }
        return if (isFileApiSupportedByUri(context, uri)) {
            val file = uri.toFile()
            val extension = file.extension
            val cleaned = FileNameCleaner.cleanFileName(newName) + if (extension.isEmpty()) "" else ".$extension"
            !File(file.parentFile, cleaned).exists()
        } else {
            if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q) {
                !isDownloadedVideoContentExistsByName(context.contentResolver, uri, newName)
            } else {
                throw Exception("File api support ERROR")
            }
        }
    }

    fun moveMedia(context: Context, from: Uri, to: Uri): Boolean =
        moveMediaError(context, from, to, "") == null

    /** Shared save path for download workers. A non-null result is the task's failure reason. */
    fun saveDownloadedMedia(context: Context, from: Uri, to: Uri, taskId: String, runId: String? = null): String? {
        val name = to.toFile().name
        val bytes = from.toFile().length()
        val run = runId?.let { " run=$it" }.orEmpty()
        val started = DownloadClock.millis()
        AppLogger.download { "task=$taskId$run stage=save start name=$name bytes=$bytes" }
        val error = try {
            moveMediaError(context, from, to, taskId)
        } catch (cancelled: java.util.concurrent.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            failure.message?.takeIf(String::isNotBlank) ?: failure.javaClass.simpleName
        }
        val elapsed = DownloadClock.millis() - started
        if (error == null) AppLogger.download { "task=$taskId$run stage=save complete elapsedMs=$elapsed name=$name bytes=$bytes" }
        else AppLogger.e { "[下载诊断] task=$taskId$run stage=save failed elapsedMs=$elapsed name=$name bytes=$bytes reason=$error" }
        return error
    }

    @Synchronized
    private fun moveMediaError(context: Context, from: Uri, to: Uri, taskId: String): String? {
        if (taskId.isNotBlank() && RemovedDownloads.contains(taskId)) return "下载任务已取消"
        var fromFile = from.toFile()
        val requested = to.toFile()
        val toFile = StorageLocations.taskDefaultFolder(context, taskId)?.resolve(requested.name) ?: requested
        val target = Uri.fromFile(toFile)
        if (toFile.extension.equals("mp4", true) && MediaContainer.needsMp4Remux(fromFile)) {
            fromFile = FfmpegProcessor.getInstance().processDownload(fromFile.toUri(), false, false) { }
                ?.toFile() ?: return "视频封装失败，未能保存"
        }
        val mime = android.webkit.MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(toFile.extension.lowercase()) ?: "application/octet-stream"
        val kind = com.myAllVideoBrowser.util.downloaders.DownloadKind.fromFile(toFile.name, mime)
        val tree = taskId.takeIf(String::isNotBlank)?.let { StorageLocations.taskTree(context, it, kind.key) }
        if (tree != null) {
            fromFile.inputStream().use { StorageLocations.saveDownload(context, tree, toFile.name, mime, it, taskId) }
            fromFile.delete()
            return null
        }
        fun register(name: String, uri: Uri) {
            if (taskId.isEmpty() && MediaLibrary.find(from) != null) MediaLibrary.renamed(from, uri, name)
            else MediaLibrary.register(name, uri, mime, taskId)
        }

        if (isFileApiSupportedByUri(context, target)) {
            if (toFile.exists()) {
                if (taskId.isNotBlank()) AppLogger.download {
                    "task=$taskId stage=save conflict name=${toFile.name} existingBytes=${toFile.length()} " +
                        "ownership=${StorageLocations.savedDocumentOwner(target, taskId)}"
                }
                return "保存目录中已存在同名文件"
            }
            val parent = toFile.parentFile ?: return "保存目录不可用"
            if (!parent.isDirectory && !parent.mkdirs()) return "无法创建保存目录"
            AppLogger.d("IS_FILE_API: TRUE -- from $from to $target")

            var success = try {
                fromFile.renameTo(toFile)
            } catch (_: Throwable) {
                false
            }

            var moveError: String? = null
            if (!success) {
                AppLogger.d("renameTo failed, attempting NIO move fallback")
                success = try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        Files.move(fromFile.toPath(), toFile.toPath())
                        true
                    } else {
                        copyAndDeleteWithLock(fromFile, toFile)
                    }
                } catch (e: Throwable) {
                    moveError = e.message?.takeIf(String::isNotBlank) ?: e.javaClass.simpleName
                    AppLogger.e("Move failed: $moveError")
                    false
                }
            }

            if (success) {
                AppLogger.d("File move success, triggering media scan: ${toFile.absolutePath}")
                scanFile(context, toFile)
                register(toFile.name, Uri.fromFile(toFile))
            }
            return if (success) null else moveError ?: "无法写入保存目录"
        } else {
            AppLogger.d("IS_FILE_API: FALSE -- from $from to $to")
            return if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q) {
                val uri = moveFileToDownloadsFolder(context.contentResolver, fromFile, toFile.name, mime)
                    ?: return "无法写入系统下载目录"
                register(getDisplayName(context, uri), uri)
                null
            } else {
                throw Exception("File API support ERROR!!!")
            }
        }
    }

    private fun copyAndDeleteWithLock(sourceFile: File, targetFile: File): Boolean {
        return try {
            RandomAccessFile(sourceFile, "rw").use { raf ->
                raf.channel.lock().use {
                    sourceFile.inputStream().use { input ->
                        targetFile.outputStream().use { output ->
                            input.copyTo(output)
                        }
                    }
                }
            }
            sourceFile.delete()
        } catch (e: Throwable) {
            AppLogger.e("Manual copy/delete failed: ${e.message}")
            false
        }
    }


    fun renameMedia(context: Context, from: Uri, newName: String): Pair<String, Uri>? {
        try {
            if (from.scheme == "content") {
                val oldName = MediaLibrary.find(from)?.name ?: getDisplayName(context, from)
                val extension = oldName.substringAfterLast('.', "")
                val cleanName = FileNameCleaner.cleanFileName(newName) + if (extension.isEmpty()) "" else ".$extension"
                check(isFileWithNameNotExists(context, from, newName))
                val renamed = renameVideoContentFromDownloads(context, from, cleanName) ?: return null
                val actualName = runCatching { getDisplayName(context, renamed) }.getOrDefault(cleanName)
                MediaLibrary.renamed(from, renamed, actualName)
                return Pair(actualName, renamed)
            }
            val originExtension = from.toFile().extension
            val cleanedFileName = FileNameCleaner.cleanFileName(newName) + if (originExtension.isEmpty()) "" else ".$originExtension"
            val isNewFileNotExists = isFileWithNameNotExists(context, from, newName)

            if (cleanedFileName.isEmpty()) {
                throw Error("Empty file name")
            }

            if (!isUriExists(context, from)) {
                throw FileNotFoundException("File not found: $from")
            }

            if (!isNewFileNotExists) {
                throw Exception("File already exists")
            }
            if (isFileApiSupportedByUri(context, from)) {
                val fromFile = from.toFile()
                val toFile = File(fromFile.parentFile, cleanedFileName)
                if (toFile.exists()) {
                    throw Exception("File already exists: $toFile")
                }
                check(fromFile.renameTo(toFile))

                val newUri = Uri.fromFile(toFile)
                MediaLibrary.renamed(from, newUri, toFile.name)
                return Pair(toFile.name, newUri)
            } else {
                val newUri = renameVideoContentFromDownloads(context, from, cleanedFileName)
                if (newUri != null) MediaLibrary.renamed(from, newUri, cleanedFileName)
                return Pair(cleanedFileName, newUri ?: from)
            }
        } catch (e: Throwable) {
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                Toast.makeText(context, "文件操作未完成", Toast.LENGTH_SHORT).show()
            }
        }

        return null
    }

    fun deleteMedia(context: Context, uri: Uri, notifyFailure: Boolean = true): Boolean {
        try {
            MediaLibrary.invalidate(uri)
            if (!isUriExists(context, uri)) {
                throw FileNotFoundException("File not found: $uri")
            }
            val deleted = if (isFileApiSupportedByUri(context, uri)) {
                uri.toFile().delete()
            } else {
                deleteDownloadedVideoContent(context, uri)
            }
            if (deleted && MediaLibrary.find(uri) != null) MediaLibrary.remove(uri)
            return deleted
        } catch (e: Throwable) {
            com.myAllVideoBrowser.util.AppLogger.stackTrace(e)

            if (notifyFailure) {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    Toast.makeText(context, "文件操作未完成", Toast.LENGTH_SHORT).show()
                }
            }
        }
        return false
    }

    fun isUriExists(context: Context, uri: Uri): Boolean {
        if (uri.scheme == "content") {
            return try { context.contentResolver.openFileDescriptor(uri, "r")?.use { true } ?: false }
            catch (_: Exception) { false }
        }
        if (isFileApiSupportedByUri(context, uri)) {
            return uri.toFile().exists()
        }

        try {
            context.contentResolver.openInputStream(uri)?.close()
        } catch (e: FileNotFoundException) {
            return false
        } catch (e: Throwable) {
            // Handle other exceptions as needed
        }

        // If there were no exceptions, the URI exists
        return true
    }

    fun getContentLength(context: Context, uri: Uri): Long {
        return if (isFileApiSupportedByUri(context, uri)) {
            uri.toFile().length()
        } else {
            getContentSize(context, uri)
        }
    }

    fun isFileApiSupportedByUri(context: Context, uri: Uri): Boolean {
        if (uri.scheme == "content") return false
        val isExternalTo = isExternalUri(uri)

        val privateDir = getPrivateDownloadsDir(context, isExternalTo)
        val isAppDir = uri.toString().startsWith(Uri.fromFile(privateDir).toString())

        return !(Build.VERSION.SDK_INT == Build.VERSION_CODES.Q && !isAppDir)
    }

    private fun getContentSize(context: Context, uri: Uri): Long {
        return context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
            if (cursor.moveToFirst() && !cursor.isNull(sizeIndex)) {
                cursor.getLong(sizeIndex)
            } else {
                -1 // Return -1 if size is unknown or an error occurred
            }
        } ?: -1 // Return -1 if the query failed
    }

    private fun getDisplayName(context: Context, uri: Uri): String =
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else "video.mp4"
        } ?: "video.mp4"

    private fun renameVideoContentFromDownloads(context: Context, uri: Uri, newName: String): Uri? {
        // Check if the URI is a document URI
        if (DocumentsContract.isDocumentUri(context, uri)) {
            // Rename the document using the DocumentsContract API
            return DocumentsContract.renameDocument(context.contentResolver, uri, newName)
        } else {
            // Rename the file using the ContentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, newName)
            }

            return uri.takeIf { context.contentResolver.update(uri, values, null, null) > 0 }
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun isDownloadedVideoContentExistsByName(
        contentResolver: ContentResolver, contentOrig: Uri, fileName: String
    ): Boolean {
        val isExternal = isExternalUri(contentOrig)
        val contentUri = if (isExternal) {
            MediaStore.Downloads.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Downloads.INTERNAL_CONTENT_URI
        }
        // Query the Downloads collection for files with the given name
        val projection = arrayOf(MediaStore.Downloads._ID)
        val selection = "${MediaStore.Downloads.DISPLAY_NAME} = ?"
        val selectionArgs = arrayOf(fileName)

        val cursor = contentResolver.query(
            contentUri, projection, selection, selectionArgs, null
        )

        // Check if the cursor is not null and has at least one row
        val exists = (cursor?.count ?: 0) > 0

        // Close the cursor
        cursor?.close()

        return exists
    }

    private fun getTmpDataDir(context: Context, isExternal: Boolean): File {
        val baseDir = if (isExternal) {
            context.externalCacheDir ?: context.cacheDir
        } else {
            context.cacheDir
        }

        val file = downloadTemporaryRoot(baseDir)
        if (!file.exists()) {
            file.mkdirs()
        }

        return file
    }

    private fun getPrivateDownloadsDirFilesObj(
        context: Context, isExternal: Boolean
    ): Map<String, Pair<Long, Uri>> {
        val filesMap = mutableMapOf<String, Pair<Long, Uri>>()

        val path = getPrivateDownloadsDir(context, isExternal).absolutePath

        val file = File(path)
        if (!file.exists()) {
            file.mkdirs()
        }

        val files = file.listFiles()

        if (files != null) {
            for (f in files) {
                filesMap[f.name] = Pair(f.length(), Uri.fromFile(f))
            }
        }

        return filesMap
    }

    private fun getPrivateDownloadsDir(context: Context, isExternal: Boolean): File {
        val path = if (isExternal) {
            "${context.getExternalFilesDir(null)}/$FOLDER_NAME"
        } else {
            "${context.filesDir.absolutePath}/$FOLDER_NAME"
        }

        return File(path)
    }

    private fun getPublicDownloadsDirFilesObjNew(): Map<String, Pair<Long, Uri>> {
        val downloadsDir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).toURI()
        )
        val filesList =
            downloadsDir.listFiles()
                ?.filter { it.isFile && it.extension == "mp4" || it.isFile && it.extension == "mp3" }
                ?.toTypedArray()
                ?: emptyArray<File>()
        val filesMap = mutableMapOf<String, Pair<Long, Uri>>()

        for (file in filesList) {
            filesMap[file.name] = Pair(file.name.hashCode().toLong(), Uri.fromFile(file))
        }

        return filesMap
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun getPublicDownloadsDirFilesObjOld(
        context: Context, isExternalStorage: Boolean
    ): Map<String, Pair<Long, Uri>> {
        val filesMap = mutableMapOf<String, Pair<Long, Uri>>()
        val targetUri = if (isExternalStorage) {
            MediaStore.Downloads.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Downloads.INTERNAL_CONTENT_URI
        }

        context.contentResolver.query(
            targetUri,
            arrayOf(MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME),
            null,
            null, null
        )?.use { cursor ->
            val idColumn = cursor.getColumnIndexOrThrow(MediaStore.Downloads._ID)
            val nameColumn = cursor.getColumnIndexOrThrow(MediaStore.Downloads.DISPLAY_NAME)

            while (cursor.moveToNext()) {
                val id = cursor.getLong(idColumn)
                val name = cursor.getString(nameColumn)

                val contentUri: Uri = ContentUris.withAppendedId(
                    targetUri, id
                )

                val isUriExists = isUriExists(context, contentUri)
                if (isUriExists) {
                    filesMap[name] = Pair(id, contentUri)
                }
            }
        }

        return filesMap
    }

    private fun deleteDownloadedVideoContent(context: Context, uri: Uri): Boolean {
        return if (DocumentsContract.isDocumentUri(context, uri)) {
            DocumentsContract.deleteDocument(context.contentResolver, uri)
        } else {
            context.contentResolver.delete(uri, null, null) > 0
        }
    }

    private fun isExternalUri(uri: Uri): Boolean {
        val context = ContextUtils.getApplicationContext()

        val ext1 = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Downloads.EXTERNAL_CONTENT_URI
        } else {
            null
        }
        try {
            val ext2 = Uri.fromFile(context.getExternalFilesDir(null))
            val ext3 =
                Uri.fromFile(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS))

            val result = uri.toString().contains(ext1.toString()) || uri.toString()
                .contains(ext2.toString()) || uri.toString().contains(ext3.toString())

            return result
        } catch (_: Throwable) {
            AppLogger.e("isExternalUri ERROR")
        }

        return false
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun moveFileToDownloadsFolder(
        contentResolver: ContentResolver, sourceFile: File, fileName: String, mime: String
    ): Uri? {
        AppLogger.d(
            "moveFileToDownloadsFoldermoveFileToDownloadsFolder $sourceFile $fileName"
        )
        // Check if there is enough free space in the Downloads folder
        val downloadsDirectory = folderDir
        val isFolderExternal = isExternalUri(folderDir.toUri())
        val availableSpace = downloadsDirectory.freeSpace

        if (availableSpace < sourceFile.length()) {
            // Handle the case where there is not enough free space
            throw Error("Not available space $availableSpace, file size: ${sourceFile.length()}")
        }

        // Create a ContentValues object to specify the file details
        var name = fileName
        var counter = 1
        while (isDownloadExists(contentResolver, name)) {
            name = "$name($counter)"
            counter++
        }

        val cleaned = name
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, cleaned)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
        }

        // Insert the file into the Downloads collection
        val collectionUri = if (isFolderExternal) {
            MediaStore.Downloads.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Downloads.INTERNAL_CONTENT_URI
        }
        var fileUri = contentResolver.insert(collectionUri, values)
        if (fileUri == null) {
            values.put(
                MediaStore.MediaColumns.DISPLAY_NAME,
                cleaned.replace("mp4", "").replace("mp3", "") + "_e"
            )
            fileUri = contentResolver.insert(collectionUri, values)
        }

        // Copy the file to the Downloads folder
        val isMoved = fileUri?.let { uri ->
            try {
                // 1. Acquire a lock on the source file
                val randomAccessFile = RandomAccessFile(sourceFile, "rw")
                val fileChannel: FileChannel = randomAccessFile.channel
                val fileLock: FileLock = fileChannel.lock()

                try {
                    contentResolver.openOutputStream(uri)?.use { outputStream ->
                        val copied = sourceFile.inputStream().use { inputStream ->
                            inputStream.copyTo(outputStream)
                        }
                        if (copied > 0 && contentResolver.update(uri, ContentValues().apply {
                                put(MediaStore.MediaColumns.IS_PENDING, 0)
                            }, null, null) > 0) {
                            AppLogger.d("Source removing... $sourceFile")
                            // Delete the source file
                            sourceFile.delete()
                            true
                        } else {
                            AppLogger.d("Source move error $sourceFile")
                            false
                        }
                    }
                } finally {
                    // 3. Release the lock in the finally block
                    fileLock.release()
                    randomAccessFile.close()
                }
            } catch (e: Throwable) {
                com.myAllVideoBrowser.util.AppLogger.stackTrace(e)
                AppLogger.d("Source move error $sourceFile $e")
                false
            }
        }
        if (isMoved == true) return fileUri
        fileUri?.let { runCatching { contentResolver.delete(it, null, null) } }
        return null
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun isDownloadExists(contentResolver: ContentResolver, displayName: String): Boolean {
        val projection = arrayOf(MediaStore.MediaColumns.DISPLAY_NAME)
        val selection = "${MediaStore.Downloads.DISPLAY_NAME} = ?"
        val selectionArgs = arrayOf(displayName)

        val uri = if (isExternalUri(folderDir.toUri())) {
            MediaStore.Downloads.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Downloads.INTERNAL_CONTENT_URI
        }
        val cursor = contentResolver.query(
            uri, projection, selection, selectionArgs, null
        )

        val exists = cursor?.moveToFirst() ?: false
        cursor?.close()

        return exists
    }

    private fun scanFile(context: Context, file: File) {
        try {
            val fileUri = Uri.fromFile(file)
            val mediaScanIntent = Intent(ACTION_MEDIA_SCANNER_SCAN_FILE).apply {
                data = fileUri
            }
            context.applicationContext.sendBroadcast(mediaScanIntent)
        } catch (error: Throwable) {
            com.myAllVideoBrowser.util.AppLogger.stackTrace(error)
        }
        try {
            val mimeType =
                MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension)

            MediaScannerConnection.scanFile(
                context.applicationContext,
                arrayOf(file.absolutePath),
                arrayOf(mimeType),
                null
            )
        } catch (e: Throwable) {
            AppLogger.e("Error triggering media scan ${e.message}")
        }
    }
}

object FileNameCleaner {
    private const val MAX_FILE_NAME_LENGTH = 100
    private val illegalChars = intArrayOf(
        34,
        60,
        62,
        124,
        0,
        1,
        2,
        3,
        4,
        5,
        6,
        7,
        8,
        9,
        10,
        11,
        12,
        13,
        14,
        15,
        16,
        17,
        18,
        19,
        20,
        21,
        22,
        23,
        24,
        25,
        26,
        27,
        28,
        29,
        30,
        31,
        58,
        42,
        63,
        92,
        47
    )

    init {
        Arrays.sort(illegalChars)
    }

    fun nextCopyTitle(title: String, isTaken: (String) -> Boolean): String {
        val base = cleanFileName(title)
        var index = 1
        while (true) {
            val suffix = "($index)"
            var prefix = base.take(MAX_FILE_NAME_LENGTH - suffix.length)
            if (prefix.lastOrNull()?.isHighSurrogate() == true) prefix = prefix.dropLast(1)
            val candidate = prefix + suffix
            if (!isTaken(candidate)) return candidate
            index++
        }
    }

    fun cleanFileName(badFileName: String): String {
        val cleanName = StringBuilder()
        for (element in badFileName) {
            val c = element.code
            if (Arrays.binarySearch(illegalChars, c) < 0) {
                cleanName.append(c.toChar())
            }
        }
        var finalName = cleanName.toString()
            .replace(".mp3", "")
            .replace(".mp4", "")
            .replace("/", "").replace("\\", "")
            .replace(":", "")
            .replace("*", "")
            .replace("?", "")
            .replace("\"", "")
            .replace("`", "")
            .replace("\'", "")
            .replace("<", "")
            .replace(">", "")
            .replace(".", "_")
            .replace("|", "")
            .replace(Regex("\\s*-\\s*"), "-")
            .replace(" ", "_").trim()
        if (finalName.isEmpty()) {
            finalName = "Untitled"
        }

        if (finalName.length > MAX_FILE_NAME_LENGTH) {
            return finalName.substring(0, MAX_FILE_NAME_LENGTH)
        }

        return finalName
    }
}
