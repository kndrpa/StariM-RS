package io.stari.monitor.next.diagnostics

import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import kotlinx.coroutines.CancellationException
import java.io.ByteArrayOutputStream
import java.io.IOException

internal object DiagnosticPipe {
    private const val MAX_LINE_BYTES = 256 * 1024

    data class Read(val bytes: Long, val issue: String = "", val skippedLine: Boolean = false) {
        val complete get() = issue.isEmpty() && !skippedLine
    }

    fun lines(fd: ParcelFileDescriptor, limitBytes: Int?, maxLineBytes: Int = MAX_LINE_BYTES,
        requireNewline: Boolean = false, consume: (String) -> Unit): Read {
        val line = ByteArrayOutputStream()
        var oversized = false
        var skipped = false
        fun append(chunk: ByteArray, start: Int, end: Int) {
            if (line.size() + end - start > maxLineBytes) oversized = true
            if (!oversized) line.write(chunk, start, end - start)
        }
        fun finishLine() {
            if (oversized) skipped = true
            else consume(line.toString(Charsets.UTF_8.name()))
            line.reset()
            oversized = false
        }
        val result = read(fd, 15_000, limitBytes, idleTimeout = limitBytes == null) { chunk, count ->
            var start = 0
            for (index in 0 until count) {
                if (chunk[index] == '\n'.code.toByte()) {
                    append(chunk, start, index)
                    finishLine()
                    start = index + 1
                }
            }
            append(chunk, start, count)
        }
        if (line.size() > 0 || oversized) {
            if (requireNewline) skipped = true else finishLine()
        }
        return result.copy(skippedLine = skipped)
    }

    fun read(fd: ParcelFileDescriptor, timeoutMs: Long, limitBytes: Int?, idleTimeout: Boolean = false,
        consume: (ByteArray, Int) -> Unit): Read {
        var deadline = SystemClock.elapsedRealtime() + timeoutMs
        var bytes = 0L
        val chunk = ByteArray(8 * 1024)
        ParcelFileDescriptor.AutoCloseInputStream(fd).use { input ->
            val poll = StructPollfd().apply {
                this.fd = fd.fileDescriptor
                events = (OsConstants.POLLIN or OsConstants.POLLHUP or OsConstants.POLLERR).toShort()
            }
            val descriptors = arrayOf(poll)
            while (limitBytes == null || bytes < limitBytes) {
                if (Thread.currentThread().isInterrupted) throw CancellationException("Diagnostic export cancelled")
                val remaining = deadline - SystemClock.elapsedRealtime()
                if (remaining <= 0) return Read(bytes, "[Root collection timed out]")
                val count = try {
                    // The native poll is not interrupted reliably by Thread.interrupt().
                    if (Os.poll(descriptors, remaining.coerceAtMost(250).toInt()) == 0) continue
                    if (poll.revents.toInt() and OsConstants.POLLNVAL != 0) throw IOException("Invalid Root diagnostic FD")
                    val size = if (limitBytes == null) chunk.size else minOf(chunk.size.toLong(), limitBytes - bytes).toInt()
                    input.read(chunk, 0, size)
                } catch (error: Exception) {
                    if (Thread.currentThread().isInterrupted) throw CancellationException("Diagnostic export cancelled", error)
                    return Read(bytes, "[Root stream incomplete: $error]")
                }
                if (count < 0) return Read(bytes)
                consume(chunk, count)
                bytes += count
                if (idleTimeout) deadline = SystemClock.elapsedRealtime() + timeoutMs
            }
        }
        return Read(bytes, "[Root collection truncated at $limitBytes bytes]")
    }
}
