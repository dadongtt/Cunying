package com.myAllVideoBrowser.ui.main.settings

import com.google.gson.Gson
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken
import com.myAllVideoBrowser.data.local.room.entity.HomeShortcut
import com.myAllVideoBrowser.data.local.room.entity.PageInfo
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Element

internal object BookmarkImport {
    data class FileContents(
        val pages: List<PageInfo>,
        val isHtml: Boolean,
        val homeShortcuts: List<HomeShortcut> = emptyList(),
    )
    class UnsupportedFormat : IllegalArgumentException()

    fun parse(content: String): FileContents {
        val text = content.trimStart { it.isWhitespace() || it == '\uFEFF' }
        if (text.startsWith("<!DOCTYPE NETSCAPE-Bookmark-file-1>", ignoreCase = true)) {
            return FileContents(parseHtml(text), isHtml = true)
        }
        if (text.startsWith("[") || text.startsWith("{")) {
            val gson = Gson()
            val json = JsonParser.parseString(text)
            val backup = if (json.isJsonObject) json.asJsonObject else null
            val bookmarkRows = backup?.get("bookmarks") ?: json
            if (!bookmarkRows.isJsonArray) throw UnsupportedFormat()
            val pages = gson.fromJson<List<PageInfo?>>(bookmarkRows, object : TypeToken<List<PageInfo?>>() {}.type)
            require(pages.all { it != null && !it.link.isNullOrBlank() })
            val bookmarks = pages.filterNotNull()
            val shortcuts = if (backup == null) {
                bookmarks.mapNotNull { page -> page.homeOrder?.let { HomeShortcut.fromBookmark(page, it) } }
            } else {
                val rows = backup.get("homeShortcuts")?.takeIf { it.isJsonArray } ?: throw UnsupportedFormat()
                val home = gson.fromJson<List<HomeShortcut?>>(rows, object : TypeToken<List<HomeShortcut?>>() {}.type)
                require(home.all { it != null && !it.link.isNullOrBlank() })
                home.filterNotNull().map { it.copy(name = it.name.orEmpty(), id = it.id.orEmpty()) }
            }
            return FileContents(bookmarks, isHtml = false, homeShortcuts = shortcuts)
        }
        throw UnsupportedFormat()
    }

    private fun parseHtml(text: String): List<PageInfo> {
        val pages = linkedMapOf<String, PageInfo>()
        var pendingFolder: String? = null

        // Netscape exports omit closing DT tags. Jsoup can put the DL
        // either inside the same DT as its heading or next to that DT.
        fun visit(element: Element, path: List<String>) {
            when (element.normalName()) {
                "h3" -> pendingFolder = element.text().ifBlank { null }
                "dl" -> {
                    val folderPath = pendingFolder?.let { path + it } ?: path
                    pendingFolder = null
                    element.children().forEach { visit(it, folderPath) }
                    pendingFolder = null
                }
                "a" -> {
                    pendingFolder = null
                    val address = element.attr("href").trim()
                    val url = address.toHttpUrlOrNull() ?: return
                    pages.putIfAbsent(address, PageInfo(
                        isSystem = false,
                        name = element.text().ifBlank { url.host },
                        link = address,
                        folderPath = path.takeIf { it.isNotEmpty() },
                    ))
                }
                else -> element.children().forEach { visit(it, path) }
            }
        }

        visit(Jsoup.parse(text).body(), emptyList())
        return pages.values.toList()
    }
}
