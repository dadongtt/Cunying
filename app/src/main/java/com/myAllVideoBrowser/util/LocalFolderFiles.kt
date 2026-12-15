package com.myAllVideoBrowser.util

import com.myAllVideoBrowser.util.downloaders.DownloadKind
import java.util.Locale

internal object LocalFolderFiles {
    private val temporarySuffixes = listOf(".part", ".part.validator", ".part.replacement", ".tmp",
        ".temp", ".download", ".crdownload", ".partial", ".opdownload")
    private val trashedFileName = Regex("""\.trashed-\d+-[^/]+""", RegexOption.IGNORE_CASE)

    fun kind(name: String, mimeType: String, allowed: Set<DownloadKind>): DownloadKind? {
        if (name.isBlank() || name.startsWith('.')) return null
        val lower = name.lowercase(Locale.ROOT)
        if (temporarySuffixes.any { lower.endsWith(it) }) return null
        return DownloadKind.fromFile(name, mimeType).takeIf { it in allowed }
    }

    fun listedTimes(previous: Map<String, Long>?, modifiedTimes: Map<String, Long>, now: Long): Map<String, Long> =
        modifiedTimes.mapValues { (id, modifiedAt) ->
            if (previous == null) modifiedAt else previous[id] ?: now
        }

    fun isTrashedDocument(authority: String?, id: String): Boolean =
        authority == "com.android.externalstorage.documents" &&
            trashedFileName.matches(id.substringAfter(':').substringAfterLast('/'))

    fun documentKey(authority: String, id: String): String {
        if (authority == "com.android.externalstorage.documents") {
            FileLocations.readableDocumentId(id)?.let { return "file:$it" }
        }
        return "document:$authority:$id"
    }
}
