package io.stari.monitor.next.diagnostics;

import android.os.Process;
import android.os.SystemClock;
import android.util.Log;
import java.time.Instant;
import java.util.ArrayDeque;

/** Event history only. Never logs per-frame telemetry or configuration contents. */
public final class DiagnosticLog {
    private static final ArrayDeque<String> EVENTS = new ArrayDeque<>();
    private DiagnosticLog() {}
    public static void event(String component, String message) { record(component, message, null); }
    public static void error(String component, String message, Throwable error) { record(component, message, error); }
    private static void record(String component, String message, Throwable error) {
        String detail = component + ": " + message;
        if (error == null) Log.i("StariNext", detail); else Log.e("StariNext", detail, error);
        String line = Instant.now() + " uptime_ms=" + SystemClock.elapsedRealtime() + " pid=" + Process.myPid()
                + " " + detail + (error == null ? "" : "\n" + Log.getStackTraceString(error));
        if (line.length() > 8192) line = line.substring(0, 8192) + "\n[truncated]";
        synchronized (EVENTS) {
            while (EVENTS.size() >= 128) EVENTS.removeFirst();
            EVENTS.addLast(line);
        }
    }
    public static String snapshot() {
        synchronized (EVENTS) { return String.join("\n\n", EVENTS) + "\n"; }
    }
}
