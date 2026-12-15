package com.myAllVideoBrowser.util

/** Sources of child windows and the forward stop created when returning to a source. */
class TabVisitLinks {
    data class Forward(val parent: String, val child: String, val index: Int, val url: String)
    private val parents = mutableMapOf<String, String>()
    private val forwards = mutableMapOf<String, Forward>()
    fun opened(child: String, parent: String) {
        if (child == "home" || child == parent) return
        var source = parent
        val seen = mutableSetOf(child)
        while (true) {
            if (!seen.add(source)) return
            source = parents[source] ?: break
        }
        parents[child] = parent
        forwards.remove(parent)
    }
    fun parent(child: String, existing: Set<String>): String = parents[child]?.takeIf { it in existing && it != child } ?: "home"
    fun returned(child: String, parent: String, index: Int, url: String) {
        if (child != parent) forwards[parent] = Forward(parent, child, index, url)
    }
    fun forward(parent: String, index: Int, url: String, existing: Set<String>): String? =
        forwards[parent]?.takeIf { it.index == index && it.url == url && it.child in existing }?.child
    fun validate(parent: String, index: Int, url: String) {
        val old = forwards[parent] ?: return
        if (index > old.index || index == old.index && url != old.url) forwards.remove(parent)
    }
    fun clearForward(parent: String) { forwards.remove(parent) }
    fun closed(id: String) {
        val source = parents.remove(id) ?: "home"
        parents.entries.filter { it.value == id }.forEach { it.setValue(source) }
        forwards.entries.removeAll { it.key == id || it.value.child == id }
    }
    fun parentSnapshot(): Map<String, String> = parents.toMap()
    fun forwardSnapshot(): List<Forward> = forwards.values.toList()
    fun restore(savedParents: Map<String, String>, savedForwards: List<Forward>, existing: Set<String>) {
        parents.clear(); forwards.clear()
        savedParents.filter { it.key in existing && it.value in existing }.forEach { (child, parent) -> opened(child, parent) }
        savedForwards.filter { it.parent in existing && it.child in existing && it.parent != it.child }
            .forEach { forwards[it.parent] = it }
    }
}
