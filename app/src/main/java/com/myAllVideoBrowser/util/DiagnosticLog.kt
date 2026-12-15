package com.myAllVideoBrowser.util

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

object DiagnosticLog {
    internal const val LIMIT = 5 * 1024 * 1024L
    private var lastPrunedAt = 0L
    private val lock = Any()
    private val droppedEntries = AtomicLong()
    private val writeFailures = AtomicLong()
    private val writer = ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, ArrayBlockingQueue(128),
        { task -> Thread(task, "Cunying-diagnostics").apply { isDaemon = true } },
        { task, executor ->
            if (executor.queue.poll() != null) droppedEntries.incrementAndGet()
            if (!executor.queue.offer(task)) droppedEntries.incrementAndGet()
        })
    fun directory() = File(ContextUtils.getApplicationContext().filesDir, "diagnostics/logs")
    fun append(level: String, message: String, detailedOnly: Boolean = false) {
        if (!DiagnosticSettings.enabled || detailedOnly && !DiagnosticSettings.detailed) return
        writer.execute {
            if (!DiagnosticSettings.enabled || detailedOnly && !DiagnosticSettings.detailed) return@execute
            runCatching { synchronized(lock) {
                val dir = directory().apply { mkdirs() }
                val now = System.currentTimeMillis()
                if (now - lastPrunedAt >= 3600000L) { prune(now); lastPrunedAt = now }
                val line = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT).format(Date()) +
                    " [$level] " + DiagnosticRedactor.redact(message) + "\n"
                appendTo(dir, line)
            } }.onFailure { writeFailures.incrementAndGet() }
        }
    }
    internal fun appendTo(dir: File, line: String) {
        require(line.toByteArray(Charsets.UTF_8).size <= LIMIT)
        val current = File(dir, "current.log")
        if (current.length() + line.toByteArray(Charsets.UTF_8).size > LIMIT) {
            val previous = File(dir, "previous.log")
            check(!previous.exists() || previous.delete()) { "Cannot rotate old diagnostics" }
            check(current.renameTo(previous)) { "Cannot rotate current diagnostics" }
        }
        current.appendText(line, Charsets.UTF_8)
    }
    fun snapshot(): String {
        val flushed = runCatching { writer.submit {}.get(3, TimeUnit.SECONDS) }.isSuccess
        prune()
        return synchronized(lock) {
            "[日志导出] writerFlushed=$flushed queued=${writer.queue.size} droppedEntries=${droppedEntries.get()} writeFailures=${writeFailures.get()} countersSinceProcessStart=true\n" +
                retainedText(directory())
        }
    }
    internal fun retainedText(directory: File): String {
        val text = listOf("previous.log", "current.log").joinToString("\n") { name ->
            val file = File(directory, name)
            if (!file.isFile) "" else java.io.RandomAccessFile(file, "r").use { input ->
                val offset = (input.length() - LIMIT).coerceAtLeast(0)
                input.seek(offset)
                val bytes = ByteArray((input.length() - offset).toInt())
                input.readFully(bytes)
                val body = String(bytes, Charsets.UTF_8)
                if (offset > 0) body.substringAfter('\n', "") else body
            }
        }
        val timestamp = Regex("^\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}\\.\\d{3}")
        val times = text.lineSequence().filter { timestamp.containsMatchIn(it) }.map { it.take(23) }.toList()
        return "[诊断范围] first=${times.firstOrNull().orEmpty()} last=${times.lastOrNull().orEmpty()} records=${times.size}\n$text"
    }
    fun prune(now: Long = System.currentTimeMillis()) = synchronized(lock) {
        val cutoff = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT).format(Date(now - 7L * 86400000))
        directory().listFiles().orEmpty().forEach { file ->
            val before = file.readText(Charsets.UTF_8)
            val after = recentEntries(before, cutoff)
            if (after.isBlank()) file.delete() else if (before != after) file.writeText(after, Charsets.UTF_8)
        }
    }
    internal fun recentEntries(text: String, cutoff: String): String {
        var keep = false
        return text.lineSequence().filter { line ->
            if (line.length >= 23 && line.take(23).matches(Regex("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}\\.\\d{3}")))
                keep = line.take(23) >= cutoff
            keep
        }.joinToString("\n")
    }
    fun clear() {
        writer.submit { synchronized(lock) {
            directory().listFiles().orEmpty().forEach { check(!it.exists() || it.delete()) { "诊断日志未清除" } }
        } }.get(5, TimeUnit.SECONDS)
    }
}
