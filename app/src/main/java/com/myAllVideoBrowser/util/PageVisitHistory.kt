package com.myAllVideoBrowser.util

/** Lightweight visit records survive renderer eviction; native history supplies the fast path. */
class PageVisitHistory(saved: List<Saved> = emptyList(), selected: Int = 0) {
    data class Saved(val url: String, val title: String = "", val x: Int = 0, val y: Int = 0,
        val addressBarExpanded: Boolean? = null, val entryUrl: String? = null, val startsAtHome: Boolean = false)
    data class Target(val url: String, val nativeIndex: Int)
    private data class Visit(var saved: Saved, var nativeIndex: Int = -1)
    private val visits = saved.filter { valid(it.url) }.take(100).map { Visit(it) }.toMutableList()
    var currentIndex = selected.coerceIn(0, (visits.size - 1).coerceAtLeast(0)); private set
    private var lastNativeIndex = -1
    private var pending: Int? = null
    private var restoring = visits.isNotEmpty()
    private var newVisitExpected = false
    private var homeBookmarkUrl: String? = null
    private var reloading = false
    val isMoving get() = pending != null
    val canBack get() = (pending ?: currentIndex) > 0 && !startsAtHome
    val canForward get() = (pending ?: currentIndex) + 1 < visits.size
    val current get() = visits.getOrNull(pending ?: currentIndex)?.saved
    val startsAtHome get() = current?.startsAtHome == true
    val hasPageBeforeHome get() = startsAtHome && (pending ?: currentIndex) > 0
    val hasHomeBeforeForwardPage get() = visits.getOrNull((pending ?: currentIndex) + 1)?.saved?.startsAtHome == true
    val size get() = visits.size

    fun detachNative() {
        pending?.let { currentIndex = it }; pending = null
        newVisitExpected = false
        homeBookmarkUrl = null
        reloading = false
        visits.forEach { it.nativeIndex = -1 }
        lastNativeIndex = -1
        restoring = visits.isNotEmpty()
    }
    fun bindNativeHistory(size: Int, selected: Int, urlAt: (Int) -> String?) {
        if (lastNativeIndex >= 0) return
        val offset = currentIndex - selected
        visits.forEachIndexed { index, visit ->
            val nativeIndex = index - offset
            if (nativeIndex in 0 until size && visit.saved.url == urlAt(nativeIndex)) {
                visit.nativeIndex = nativeIndex
            }
        }
    }

    fun observe(nativeIndex: Int, url: String, title: String?, originalUrl: String? = url, isReload: Boolean = false) {
        if (nativeIndex < 0 || !valid(url)) return
        val moving = pending
        val currentVisit = visits.getOrNull(currentIndex)?.saved
        val bookmark = homeBookmarkUrl
        if (moving != null) {
            // An older request may commit after a second quick back/forward tap.
            val destination = visits[moving]
            val requestedNativeSlot = destination.nativeIndex >= 0 && destination.nativeIndex == nativeIndex
            if (destination.saved.url != url && destination.saved.url != originalUrl && !requestedNativeSlot) return
            if (destination.nativeIndex >= 0 && !requestedNativeSlot && destination.saved.url == url &&
                visits.any { it.nativeIndex == nativeIndex && it.saved.url == url }) return
            currentIndex = moving
            pending = null
            val old = destination.saved
            destination.saved = old.copy(url = url, title = title.orEmpty(),
                entryUrl = old.entryUrl ?: old.url.takeIf { it != url })
        } else if (currentVisit != null && (reloading || isReload && !newVisitExpected)) {
            visits[currentIndex].saved = currentVisit.copy(url = url, title = title.orEmpty(),
                entryUrl = currentVisit.entryUrl ?: currentVisit.url.takeIf { it != url })
            restoring = true
        } else if (bookmark != null && currentVisit != null &&
            (currentVisit.url == url || currentVisit.url == originalUrl || currentVisit.url == bookmark ||
                currentVisit.entryUrl == bookmark)) {
            // Reopening the current page from home may add a native slot even after a redirect.
            val equivalentUrls = setOf(url, originalUrl, bookmark, currentVisit.url, currentVisit.entryUrl)
            while (currentIndex > 0 && visits[currentIndex - 1].saved.let {
                    it.url in equivalentUrls || it.entryUrl == bookmark
                }) {
                visits.removeAt(--currentIndex)
            }
            visits[currentIndex].saved = currentVisit.copy(url = url, title = title.orEmpty(),
                entryUrl = bookmark, startsAtHome = true)
            restoring = true
        } else if (visits.isNotEmpty() && lastNativeIndex == -1 && !newVisitExpected) {
            // The first commit after cold restoration attaches the saved current visit.
            val old = visits[currentIndex].saved
            visits[currentIndex].saved = old.copy(url = url, title = title.orEmpty(),
                entryUrl = old.entryUrl ?: old.url.takeIf { it != url })
        } else if (visits.isNotEmpty() && nativeIndex == lastNativeIndex &&
            (!newVisitExpected || visits[currentIndex].saved.url == url)) {
            val old = visits[currentIndex].saved
            visits[currentIndex].saved = if (old.url == url) old.copy(title = title.orEmpty())
                else Saved(url, title.orEmpty(), entryUrl = old.entryUrl, startsAtHome = old.startsAtHome)
        } else {
            val known = if (newVisitExpected) -1 else visits.indexOfLast { it.nativeIndex == nativeIndex && it.saved.url == url }
            if (known >= 0) {
                if (currentIndex != known) restoring = true
                currentIndex = known
            } else {
                while (visits.size > currentIndex + 1) visits.removeAt(visits.lastIndex)
                visits.add(Visit(Saved(url, title.orEmpty(), entryUrl = bookmark ?: originalUrl?.takeIf { it != url },
                    startsAtHome = bookmark != null)))
                currentIndex = visits.lastIndex
                restoring = false
                if (visits.size > 100) { visits.removeAt(0); currentIndex-- }
            }
        }
        // Branching/reloading may reuse a native slot. An older logical visit must reload instead.
        visits.forEachIndexed { index, visit ->
            if (index != currentIndex && visit.nativeIndex == nativeIndex) visit.nativeIndex = -1
        }
        visits[currentIndex].nativeIndex = nativeIndex
        lastNativeIndex = nativeIndex
        newVisitExpected = false
        homeBookmarkUrl = null
        reloading = false
    }

    fun remember(nativeIndex: Int, url: String?, x: Int, y: Int, addressBarExpanded: Boolean? = null) {
        if (isMoving || restoring) return
        val visit = visits.getOrNull(currentIndex) ?: return
        if (visit.saved.url != url) return
        visit.saved = visit.saved.copy(x = x.coerceAtLeast(0), y = y.coerceAtLeast(0),
            addressBarExpanded = addressBarExpanded ?: visit.saved.addressBarExpanded)
        if (nativeIndex >= 0) visit.nativeIndex = nativeIndex
    }

    internal fun requestNativeNeighbor(offset: Int, nativeIndex: Int, url: String?, neighborUrl: String?): Target? {
        if (isMoving || newVisitExpected || reloading || nativeIndex != lastNativeIndex || current?.url != url) return null
        val neighbor = visits.getOrNull(currentIndex + offset) ?: return null
        if (neighbor.nativeIndex != nativeIndex + offset || neighbor.saved.url != neighborUrl) return null
        return request(offset)
    }

    fun request(offset: Int, fromHome: Boolean = false): Target? {
        val origin = pending ?: currentIndex
        val index = origin + offset
        val visit = visits.getOrNull(index) ?: return null
        if (!fromHome && (offset < 0 && startsAtHome || offset > 0 && visit.saved.startsAtHome)) return null
        reloading = false
        currentIndex = origin
        pending = index
        restoring = true
        return Target(visit.saved.url, visit.nativeIndex)
    }

    internal fun loadingSavedVisit() { pending?.let { visits[it].nativeIndex = -1 } }

    fun replaceForwardFromHome(url: String) {
        val forward = current ?: return
        if (forward.url == url || forward.entryUrl == url) return
        val index = pending ?: currentIndex
        visits.subList(index, visits.size).clear()
        pending = null
        currentIndex = (index - 1).coerceAtLeast(0)
    }

    fun newNavigation(homeBookmarkUrl: String? = null) {
        pending?.let { currentIndex = it }; pending = null
        restoring = false
        newVisitExpected = true
        this.homeBookmarkUrl = homeBookmarkUrl
        reloading = false
        while (visits.size > currentIndex + 1) visits.removeAt(visits.lastIndex)
    }

    private fun nativeBackPrefix(urls: List<String>, selected: Int, originalUrl: String?): List<String> {
        // A fallback load of a logical back target can place it after a logical forward entry.
        val end = visits.asSequence().drop(currentIndex + 1)
            .filter { it.nativeIndex in 0 until selected && urls[it.nativeIndex] == it.saved.url }
            .minOfOrNull { it.nativeIndex } ?: selected
        return urls.take(end).dropLastWhile { it == urls[selected] || it == originalUrl }
    }

    /** Recover only a demonstrably missing prefix; never replace valid logical/evicted history. */
    fun canRecoverNativeBack(urls: List<String>, selected: Int, originalUrl: String? = null): Boolean =
        !isMoving && !canBack && !startsAtHome && selected in urls.indices && selected > 0 && current?.url == urls[selected] &&
            nativeBackPrefix(urls, selected, originalUrl).any(::valid)

    fun recoverNativeBack(urls: List<String>, selected: Int,
        positionOf: (Int, String) -> VisitedPagePositions.Position? = { _, _ -> null },
        originalUrl: String? = null,
    ): Boolean {
        if (!canRecoverNativeBack(urls, selected, originalUrl)) return false
        val prefix = nativeBackPrefix(urls, selected, originalUrl).mapIndexedNotNull { index, url ->
            if (!valid(url)) null else {
                val position = positionOf(index, url)
                Visit(Saved(url, x = position?.x ?: 0, y = position?.y ?: 0,
                    addressBarExpanded = position?.addressBarExpanded), index)
            }
        }.takeLast(99)
        visits.forEach { if (it.nativeIndex <= selected) it.nativeIndex = -1 }
        visits.addAll(0, prefix)
        currentIndex += prefix.size
        visits[currentIndex].nativeIndex = selected
        lastNativeIndex = selected
        while (visits.size > 100) visits.removeAt(visits.lastIndex)
        return true
    }
    fun requestCurrentPosition() { restoring = true }
    fun reloadCurrentPosition() {
        reloading = true
        requestCurrentPosition()
    }
    fun cancelReload() { reloading = false }
    fun positionForRestore(url: String): VisitedPagePositions.Position? = current?.takeIf { restoring && !isMoving && it.url == url }
        ?.let { VisitedPagePositions.Position(it.x, it.y, it.addressBarExpanded) }
    fun restored() { restoring = false }
    fun navigationFailed() {
        pending?.let { currentIndex = it; visits[it].nativeIndex = -1 }
        pending = null
        lastNativeIndex = -1
        restoring = false
        homeBookmarkUrl = null
        reloading = false
    }
    fun snapshot(): List<Saved> = visits.map { it.saved }
    fun snapshotIndex(): Int = pending ?: currentIndex
    companion object {
        fun valid(url: String) = url.length <= 8192 && (url.startsWith("https://") || url.startsWith("http://"))
    }
}
