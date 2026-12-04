package io.stari.monitor.next.root

import android.os.Process
import android.os.SystemClock
import io.stari.monitor.next.diagnostics.CommandCapture
import io.stari.monitor.next.diagnostics.DiagnosticBundle
import io.stari.monitor.next.diagnostics.DiagnosticLog
import java.io.IOException
import java.io.PrintWriter

/** Headers and logs remain available without an initialized telemetry backend. */
internal object RootDiagnostics {
    private const val EVENT_LIMIT = 64 * 1024
    private const val COLLECTION_MS = 13_500L
    private const val COMMAND_MS = 4_000L

    fun collect(out: PrintWriter, fd: Int, initialization: String, ownerUid: Int, systemUiUid: Int) {
        val started = SystemClock.elapsedRealtime()
        out.println("Stari Root diagnostics")
        out.println("uid=${Process.myUid()} pid=${Process.myPid()} uptime_ms=$started")
        out.println("owner_uid=$ownerUid")
        out.println("systemui_uid=$systemUiUid")
        out.println("initialization=$initialization")
        flush(out)

        try {
            RustBackend.load()
            if (!RustBackend.nativeDiagnosticNodes(fd, started + COLLECTION_MS)) {
                out.println("kernel_nodes_status=incomplete")
            }
        } catch (error: LinkageError) {
            out.println("kernel_nodes_error $error")
        }

        out.println("\n=== Root events (this process) ===")
        out.print(DiagnosticLog.snapshot(EVENT_LIMIT))
        flush(out)
        out.println("\n=== Logcat (StariM RS and related framework messages) ===")
        flush(out)
        val available = minOf(COMMAND_MS, COLLECTION_MS - (SystemClock.elapsedRealtime() - started) - 250)
        val logcat = if (available > 0) CommandCapture.rootLogcatResult(available) else null
        out.print(logcat?.renderLog() ?: "status=skipped limit=deadline\n")
        out.println("\nlogcat_status=${logcat?.status ?: "skipped"}")
        out.println("collection_elapsed_ms=${SystemClock.elapsedRealtime() - started}")
        out.println(DiagnosticBundle.ROOT_COMPLETE)
        flush(out)
    }

    private fun flush(out: PrintWriter) {
        if (out.checkError()) throw IOException("Root diagnostic output closed")
    }
}
