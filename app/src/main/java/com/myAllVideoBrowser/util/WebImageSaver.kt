package com.myAllVideoBrowser.util

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.webkit.MimeTypeMap
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.util.UUID
import java.net.URLDecoder

object WebImageSaver {
    fun save(context: Context, client: OkHttpClient, url: String, title: String, headers: Map<String, String>) {
        if (url.startsWith("data:image/", true)) {
            val mime = url.substringAfter("data:").substringBefore(';').substringBefore(',')
            val bytes = if (url.substringBefore(',').endsWith(";base64", true))
                Base64.decode(url.substringAfter(','), Base64.DEFAULT)
            else URLDecoder.decode(url.substringAfter(',').replace("+", "%2B"), "UTF-8").toByteArray(Charsets.UTF_8)
            ByteArrayInputStream(bytes).use {
                store(context, it, mime, title)
            }
            return
        }
        require(url.startsWith("https://") || url.startsWith("http://")) { "Unsupported image URL" }
        val request = Request.Builder().url(url).apply { headers.forEach { (key, value) -> header(key, value) } }.build()
        client.newCall(request).execute().use { response ->
            check(response.isSuccessful) { "HTTP ${response.code}" }
            val mime = response.body.contentType()?.let { "${it.type}/${it.subtype}" }
                ?.takeIf { it.startsWith("image/") }
                ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(url.substringBefore('?').substringAfterLast('.').lowercase())
            require(mime?.startsWith("image/") == true) { "Response is not an image" }
            response.body.byteStream().use { store(context, it, mime, title) }
        }
    }

    private fun store(context: Context, input: InputStream, mime: String, title: String) {
        val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "jpg"
        val name = FileNameCleaner.cleanFileName(title).take(45) + "_" + UUID.randomUUID().toString().take(8) + ".$extension"
        val selected = StorageLocations.tree(context, StorageLocations.IMAGE)
        if (selected != null) {
            StorageLocations.saveDownload(context, selected, name, mime, input)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, mime)
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Cunying")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
            try {
                checkNotNull(resolver.openOutputStream(uri)).use { input.copyTo(it) }
                check(resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null) > 0)
                MediaLibrary.register(name, uri, mime)
            } catch (error: Throwable) {
                resolver.delete(uri, null, null)
                throw error
            }
        } else {
            val directory = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "Cunying")
            check(directory.isDirectory || directory.mkdirs())
            val file = File(directory, name)
            try {
                file.outputStream().use { input.copyTo(it) }
                MediaScannerConnection.scanFile(context, arrayOf(file.path), arrayOf(mime), null)
                MediaLibrary.register(name, android.net.Uri.fromFile(file), mime)
            } catch (error: Throwable) {
                file.delete()
                throw error
            }
        }
    }
}
