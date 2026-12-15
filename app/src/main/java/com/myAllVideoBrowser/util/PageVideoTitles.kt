package com.myAllVideoBrowser.util

/** Default download names for the distinct videos detected in one browser page. */
class PageVideoTitles {
    private val videoOrder = mutableListOf<String>()
    private var defaults = emptyMap<String, String>()

    fun clear() {
        videoOrder.clear()
        defaults = emptyMap()
    }

    fun update(
        pageTitle: String?,
        videos: List<Pair<String, String>>,
        editedTitles: Map<String, String>,
    ): Map<String, String> {
        val sourceTitles = videos.toMap()
        videoOrder.retainAll(sourceTitles.keys)
        videos.forEach { (id, _) -> if (id !in videoOrder) videoOrder.add(id) }

        val nextDefaults = videoOrder.mapIndexed { index, id ->
            val title = pageTitle?.takeIf { it.isNotBlank() } ?: sourceTitles.getValue(id)
            val base = FileNameCleaner.cleanFileName(title.trim())
            val prefix = if (videoOrder.size > 1) "${index + 1}-" else ""
            id to (prefix + base.take(100 - prefix.length))
        }.toMap()

        val result = nextDefaults.mapValues { (id, defaultTitle) ->
            val edited = editedTitles[id]
            if (edited != null && edited != defaults[id]) edited else defaultTitle
        }
        defaults = nextDefaults
        return result
    }
}
