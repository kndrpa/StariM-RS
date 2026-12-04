package io.stari.monitor.next.root

import io.stari.monitor.next.diagnostics.CommandCapture
import io.stari.monitor.next.diagnostics.CommandCompletion
import io.stari.monitor.next.diagnostics.DiagnosticLog
import java.io.IOException

/** Fixed, user-requested Root actions. */
internal object RootActions {
    @JvmStatic
    @Throws(IOException::class)
    fun restartSystemUi(): Boolean {
        val result = CommandCapture.capture(
            listOf("/system/bin/toybox", "killall", "-s", "9", SystemUiIdentity.PACKAGE), 2048, 5000,
        )
        if (result.exitCode == 0) {
            DiagnosticLog.event("systemui-restart", "request_sent elapsed_ms=${result.durationMs}")
            return true
        }
        val failure = when (result.completion) {
            CommandCompletion.START_FAILED -> "无法执行 SystemUI 重启命令"
            CommandCompletion.INTERRUPTED -> "重启 SystemUI 已取消"
            CommandCompletion.TIMED_OUT -> "重启 SystemUI 超时"
            CommandCompletion.EXITED -> "找不到 SystemUI 进程或重启失败"
        }
        val detail = result.stderr.text.trim().ifEmpty { result.stdout.text.trim() }
            .ifEmpty { result.startError.orEmpty() }
        DiagnosticLog.event("systemui-restart", "failed elapsed_ms=${result.durationMs} $failure")
        throw IOException(if (detail.isEmpty()) failure else "$failure · $detail")
    }
}
