package com.myAllVideoBrowser.util

import com.google.gson.JsonArray
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive

/** Five editable slots plus the fixed Menu. Null slots deliberately retain their width. */
data class ToolLayout(val navigation: List<QuickAction?>, val tools: List<QuickAction>) {
    data class Place(val navigation: Boolean, val index: Int)

    fun actionAt(place: Place): QuickAction? =
        if (place.navigation) navigation.getOrNull(place.index) else tools.getOrNull(place.index)

    /** A draft is immutable: dismissing an editor never changes its saved snapshot. */
    fun move(from: Place, to: Place, swapTools: Boolean = false): ToolLayout {
        val action = actionAt(from) ?: return this
        if (from == to || (to.navigation && to.index !in 0 until SLOTS) ||
            (!to.navigation && to.index !in 0..tools.size)) return this
        val nav = navigation.toMutableList()
        val grid = tools.toMutableList()
        when {
            from.navigation && to.navigation -> {
                nav[from.index] = nav[to.index]; nav[to.index] = action
            }
            !from.navigation && to.navigation -> {
                val displaced = nav[to.index]
                nav[to.index] = grid.removeAt(from.index)
                if (displaced != null) grid.add(from.index, displaced)
            }
            from.navigation -> {
                nav[from.index] = null; grid.add(to.index, action)
            }
            swapTools && to.index < grid.size -> {
                grid[from.index] = grid[to.index]; grid[to.index] = action
            }
            else -> {
                grid.removeAt(from.index); grid.add(to.index.coerceAtMost(grid.size), action)
            }
        }
        return ToolLayout(nav.toList(), grid.toList())
    }

    fun encode(): String = JsonObject().apply {
        addProperty("version", 1)
        add("navigation", JsonArray().apply { navigation.forEach { add(it?.name?.let(::JsonPrimitive) ?: JsonNull.INSTANCE) } })
        add("tools", JsonArray().apply { tools.forEach { add(it.name) } })
    }.toString()

    companion object {
        const val SLOTS = 5
        private val defaultNavigation = listOf(QuickAction.BACK, QuickAction.FORWARD, QuickAction.HOME, QuickAction.TABS, QuickAction.DOWNLOADS)
        val defaults get() = normalize(defaultNavigation.map { it.name }, emptyList())
        private val known = QuickAction.entries.associateBy { it.name }

        fun normalize(navigation: List<String?>, tools: List<String>): ToolLayout {
            val used = mutableSetOf<QuickAction>()
            val nav = List(SLOTS) { index -> known[navigation.getOrNull(index)]?.takeIf(used::add) }
            val grid = tools.mapNotNull { known[it]?.takeIf(used::add) } + QuickAction.entries.filterNot(used::contains)
            return ToolLayout(nav, grid)
        }

        fun decode(raw: String?): ToolLayout? = runCatching {
            val json = JsonParser.parseString(raw ?: return null).asJsonObject
            if (json["version"]?.asInt != 1) return null
            val nav = json.getAsJsonArray("navigation").map { if (it.isJsonNull) null else it.asString }
            val tools = json.getAsJsonArray("tools").map { it.asString }
            normalize(nav, tools)
        }.getOrNull()

        /** Only legacy migration fills absent navigation actions; new saved holes stay empty. */
        fun migrate(navigation: List<String>, tools: List<String>): ToolLayout {
            val mapping = mapOf("back" to QuickAction.BACK, "forward" to QuickAction.FORWARD,
                "home" to QuickAction.HOME, "browser" to QuickAction.TABS, "downloads" to QuickAction.DOWNLOADS)
            val oldDefault = listOf("settings", "exit", "home", "back", "forward", "browser", "downloads")
            val selected = if (navigation == oldDefault) defaultNavigation else navigation.mapNotNull(mapping::get).distinct()
            val nav = selected + defaultNavigation.filterNot(selected::contains)
            return normalize(nav.map { it.name }, tools)
        }
    }
}
