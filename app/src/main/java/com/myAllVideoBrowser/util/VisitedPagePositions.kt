package com.myAllVideoBrowser.util

/** History entries, rather than URLs, distinguish repeated visits to the same article. */
class VisitedPagePositions {
    data class Entry(val index: Int, val url: String)
    data class Position(val x: Int, val y: Int, val addressBarExpanded: Boolean? = null)
    private val positions = object : LinkedHashMap<Entry, Position>(24, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Entry, Position>?) = size > 24
    }
    private var requested: Entry? = null

    fun remember(index: Int, url: String?, x: Int, y: Int, addressBarExpanded: Boolean? = null) {
        if (index >= 0 && !url.isNullOrBlank()) {
            positions[Entry(index, url)] = Position(x, y, addressBarExpanded)
        }
    }
    fun request(index: Int, url: String) { requested = Entry(index, url) }
    fun saved(index: Int, url: String): Position? = positions[Entry(index, url)]
    fun cancel() { requested = null }
    fun peek(index: Int, url: String): Position? =
        if (requested == Entry(index, url)) requested?.let { positions[it] } else null
    fun completed(index: Int, url: String) {
        if (requested == Entry(index, url)) requested = null
    }
    fun take(index: Int, url: String): Position? {
        val target = requested ?: return null
        requested = null
        return if (target == Entry(index, url)) positions[target] else null
    }
}
