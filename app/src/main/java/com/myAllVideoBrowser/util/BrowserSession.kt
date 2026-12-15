package com.myAllVideoBrowser.util

import com.google.gson.Gson

data class BrowserSession(val pages: List<Page> = emptyList(), val selectedId: String = "home",
    val parents: Map<String, String> = emptyMap(), val forwards: List<TabVisitLinks.Forward> = emptyList(),
    val homeAnchor: HomePageHistory.Anchor? = null, val windowLayoutVersion: Int = 1,
    val previewOrder: List<String> = emptyList()) {
    data class Page(val id: String, val url: String, val title: String, val x: Int, val y: Int,
        val visits: List<PageVisitHistory.Saved> = emptyList(), val currentVisit: Int = 0,
        val homeVisible: Boolean = false, val homeBackEnabled: Boolean = false)
    companion object {
        const val START_URL = "cunying://start"
        fun decode(json: String): BrowserSession = runCatching {
            val fields = com.google.gson.JsonParser.parseString(json).asJsonObject
            val stored = Gson().fromJson(fields, BrowserSession::class.java) ?: return@runCatching BrowserSession()
            // Older sessions omitted their implicit home. Migrate it once; new sessions save actual windows only.
            val source = if (!fields.has("windowLayoutVersion") || stored.windowLayoutVersion == 0)
                listOf(Page("home", START_URL, "主页", 0, 0)) + stored.pages.orEmpty()
                else stored.pages.orEmpty()
            val available = source.filter { it.url == START_URL || PageVisitHistory.valid(it.url) }
                .distinctBy { it.id }
            // Keep the existing restore bound, but never discard the current window for older ones.
            // Select by recent use, then retain the real window order used by the ViewPager.
            val retained = if (available.size > 31) {
                val existing = available.map { it.id }
                val recent = WindowPreviewOrder().apply {
                    restore(stored.previewOrder.orEmpty(), existing)
                    used(stored.selectedId, existing)
                }
                val kept = recent.snapshot(existing).takeLast(31).toSet()
                available.filter { it.id in kept }
            } else available
            val pages = retained.map { page ->
                val visits = page.visits.orEmpty().filter { PageVisitHistory.valid(it.url) }.take(100)
                page.copy(title = page.title.orEmpty(), visits = visits,
                    currentVisit = page.currentVisit.coerceIn(0, (visits.size - 1).coerceAtLeast(0)))
            }
            val ids = pages.map { it.id }.toSet()
            BrowserSession(pages, stored.selectedId.takeIf { it in ids } ?: pages.firstOrNull()?.id ?: "home",
                stored.parents.orEmpty().filter { it.key in ids && it.value in ids },
                stored.forwards.orEmpty().filter { it.parent in ids && it.child in ids },
                stored.homeAnchor?.takeIf { it.tabId in ids },
                previewOrder = stored.previewOrder.orEmpty().filter { it in ids }.distinct())
        }.getOrDefault(BrowserSession())
    }
}
