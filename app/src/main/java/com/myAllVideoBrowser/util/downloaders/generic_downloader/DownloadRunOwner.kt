package com.myAllVideoBrowser.util.downloaders.generic_downloader

/** Prevent a replaced worker from finalizing the queue slot now owned by its successor. */
object DownloadRunOwner {
    private val owners = mutableMapOf<String, String>()
    @Synchronized fun reserve(task: String, run: String) { owners[task] = run }
    @Synchronized fun enter(task: String, run: String): Boolean {
        if (task !in owners) owners[task] = run
        return owners[task] == run
    }
    @Synchronized fun owns(task: String, run: String) = owners[task] == run
    @Synchronized fun update(task: String, run: String, action: () -> Unit) {
        if (owners[task] == run) action()
    }
    @Synchronized fun finish(task: String, run: String, action: () -> Unit) {
        if (owners[task] != run) return
        action()
        owners.remove(task, run)
    }
}
