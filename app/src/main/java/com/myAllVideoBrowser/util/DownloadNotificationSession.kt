package com.myAllVideoBrowser.util

/** A delayed callback from an old worker must never resurrect a notification. */
object DownloadNotificationSession {
    private val runs = linkedMapOf<String, String>()
    @Synchronized fun begin(task: String, run: String) {
        runs.remove(task)
        runs[task] = run
        while (runs.size > 4096) runs.remove(runs.keys.first())
    }
    @Synchronized fun isCurrent(task: String, run: String) = runs[task] == run
    @Synchronized fun retire(task: String) { runs.remove(task) }
}
