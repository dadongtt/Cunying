package com.myAllVideoBrowser.util

/** One summary survives even when earlier detailed events have rotated out of the log. */
class DownloadStageTimes(private val clock: () -> Long = DownloadClock::millis) {
    private val durations = linkedMapOf<String, Long>()
    private var stage = "starting"
    private var stageAt = clock()
    private val started = stageAt
    private val wallStarted = System.currentTimeMillis()
    @Synchronized fun enter(next: String) {
        if (next == stage) return
        val now = clock()
        durations[stage] = (durations[stage] ?: 0) + (now - stageAt).coerceAtLeast(0)
        stage = next
        stageAt = now
    }
    @Synchronized fun summary(): String {
        val now = clock()
        val current = durations + (stage to ((durations[stage] ?: 0) + (now-stageAt).coerceAtLeast(0)))
        return "startedWallMs=$wallStarted endedWallMs=${System.currentTimeMillis()} elapsedMs=${now-started} " +
            current.entries.joinToString(" ") { "${it.key}Ms=${it.value}" }
    }
}
