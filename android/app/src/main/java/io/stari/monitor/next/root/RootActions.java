package io.stari.monitor.next.root;

import io.stari.monitor.next.diagnostics.CommandCapture;
import io.stari.monitor.next.diagnostics.DiagnosticLog;
import java.io.IOException;
import java.util.List;

/** Fixed, user-requested Root actions. No caller-provided commands are accepted. */
final class RootActions {
    private RootActions() {}

    static boolean restartSystemUi() throws IOException {
        var result = CommandCapture.capture(
                List.of("/system/bin/toybox", "killall", "-s", "9", "com.android.systemui"), 2048, 5000);
        if (Integer.valueOf(0).equals(result.getExitCode())) {
            DiagnosticLog.event("systemui-restart", "request_sent elapsed_ms=" + result.getDurationMs());
            return true;
        }
        String failure = switch (result.getCompletion()) {
            case START_FAILED -> "无法执行 SystemUI 重启命令";
            case INTERRUPTED -> "重启 SystemUI 已取消";
            case TIMED_OUT -> "重启 SystemUI 超时";
            case EXITED -> "找不到 SystemUI 进程或重启失败";
        };
        String detail = result.getStderr().getText().strip();
        if (detail.isEmpty()) detail = result.getStdout().getText().strip();
        if (detail.isEmpty() && result.getStartError() != null) detail = result.getStartError();
        DiagnosticLog.event("systemui-restart", "failed elapsed_ms=" + result.getDurationMs() + " " + failure);
        throw new IOException(detail.isEmpty() ? failure : failure + " · " + detail);
    }
}
