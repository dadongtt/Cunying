package com.myAllVideoBrowser.util

/** Oldest use first. This order belongs to the previews, not the live ViewPager. */
class WindowPreviewOrder {
    private val ids = linkedSetOf<String>()
    fun reconcile(existing: List<String>) {
        ids.retainAll(existing.toSet())
        ids.addAll(existing)
    }
    fun used(id: String?, existing: List<String>) {
        reconcile(existing)
        if (id != null && id in ids) { ids.remove(id); ids.add(id) }
    }
    fun snapshot(existing: List<String>): List<String> { reconcile(existing); return ids.toList() }
    fun restore(saved: List<String>, existing: List<String>) {
        ids.clear()
        ids.addAll(saved.filter { it in existing })
        reconcile(existing)
    }
}
