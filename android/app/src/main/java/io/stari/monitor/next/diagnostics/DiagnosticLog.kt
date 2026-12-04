package io.stari.monitor.next.diagnostics

import android.os.Process
import android.os.SystemClock
import android.util.Log
import java.time.Instant

/** Event history only. Never logs per-frame telemetry or configuration contents. */
object DiagnosticLog {
    private const val TAG = "StariNext"
    private const val EVENT_COUNT = 128
    private const val EVENT_LIMIT = 8192
    private const val MERGE_WINDOW_MS = 15_000L
    private val events = ArrayDeque<Entry>()

    @JvmStatic
    fun event(phase: String, reason: String) = record(phase, reason, null)

    @JvmStatic
    fun error(phase: String, reason: String, error: Throwable) = record(phase, reason, error)

    private fun record(phase: String, reason: String, error: Throwable?) {
        val now = SystemClock.elapsedRealtime()
        val message = "phase=$phase $reason"
        val detail = if (message.length > EVENT_LIMIT) message.take(EVENT_LIMIT) + " [truncated]" else message
        val signature = error?.let { "${it.javaClass.name}:${it.message}" }
        synchronized(events) {
            val last = events.lastOrNull()
            if (last != null && now - last.lastSeen <= MERGE_WINDOW_MS &&
                last.detail == detail && last.signature == signature) {
                last.lastSeen = now
                last.count++
                return
            }
            val stack = error?.let(Log::getStackTraceString).orEmpty()
            val line = "${Instant.now()} uptime_ms=$now pid=${Process.myPid()} uid=${Process.myUid()} $detail" +
                if (stack.isEmpty()) "" else "\n$stack"
            val bounded = if (line.length > EVENT_LIMIT) line.take(EVENT_LIMIT) + "\n[truncated]" else line
            if (events.size == EVENT_COUNT) events.removeFirst()
            events.addLast(Entry(now, detail, signature, bounded))
        }
        AppTimeline.record(System.currentTimeMillis(), now, phase, reason, error != null)
        if (error == null) Log.i(TAG, detail) else Log.e(TAG, detail, error)
    }

    @JvmStatic
    fun snapshot(): String = snapshot(Int.MAX_VALUE)

    @JvmStatic
    fun snapshot(byteLimit: Int): String = synchronized(events) {
        val lines = ArrayDeque<String>()
        var remaining = byteLimit
        for (index in events.lastIndex downTo 0) {
            val entry = events[index]
            val line = if (entry.count == 1) entry.line else
                "${entry.line}\n[repeated ${entry.count} times, last_uptime_ms=${entry.lastSeen}]"
            val bytes = line.toByteArray().size + 2
            if (bytes > remaining) {
                lines.addFirst("[older events omitted]")
                break
            }
            lines.addFirst(line)
            remaining -= bytes
        }
        lines.joinToString("\n\n", postfix = "\n")
    }

    private class Entry(
        var lastSeen: Long,
        val detail: String,
        val signature: String?,
        val line: String,
        var count: Int = 1,
    )
}
