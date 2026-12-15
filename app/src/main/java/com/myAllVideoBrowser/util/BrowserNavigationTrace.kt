package com.myAllVideoBrowser.util

/** Diagnostic clocks only. A resume is not a new navigation; elapsed time includes sleep. */
internal class BrowserNavigationTrace(private val clock: () -> Long) {
    private var started = clock()
    private var pausedAt: Long? = null
    private var backgroundMs = 0L
    private var backgroundAtStart = 0L
    private var active = true
    private var resumes = 0L
    private var actionAt: Long? = null
    private var backgroundAtAction = 0L
    private var action = "none"
    private var actionSource: String? = null
    var phase = "attached"; private set

    @Synchronized fun begin() {
        started = clock()
        backgroundAtStart = backgroundTime(started)
        phase = "loading"
    }
    @Synchronized fun pause() {
        if (active) pausedAt = clock()
        active = false
    }
    @Synchronized fun resume(): Long? {
        val gap = pausedAt?.let { (clock() - it).coerceAtLeast(0) }
        if (gap != null) backgroundMs += gap
        pausedAt = null
        active = true
        resumes++
        return gap
    }
    @Synchronized fun finish() { phase = "finish_callback" }
    @Synchronized fun failed() { phase = "error_callback" }
    @Synchronized fun noteAction(value: String, source: String? = null) {
        action = value
        actionSource = source
        val now = clock()
        actionAt = now
        backgroundAtAction = backgroundTime(now)
    }
    @Synchronized fun isActive() = active
    @Synchronized fun resumeNumber() = resumes
    private fun backgroundTime(now: Long) = backgroundMs + (pausedAt?.let { now - it } ?: 0L)

    @Synchronized fun summary(): String {
        val now = clock()
        val totalBackground = backgroundTime(now)
        val age = (now - started).coerceAtLeast(0)
        val background = (totalBackground - backgroundAtStart).coerceIn(0, age)
        val actionTiming = actionAt?.let {
            val actionAge = (now - it).coerceAtLeast(0)
            val actionBackground = (totalBackground - backgroundAtAction).coerceIn(0, actionAge)
            "actionAgeMs=$actionAge actionInactiveMs=$actionBackground actionActiveMs=${actionAge - actionBackground}"
        } ?: "actionAgeMs=-1"
        return "resume=$resumes callbackAgeMs=$age pageInactiveMs=$background pageActiveMs=${age-background} " +
            "active=$active phase=$phase lastAction=$action $actionTiming" +
            (actionSource?.let { " lastActionSource=$it" } ?: "")
    }
}
