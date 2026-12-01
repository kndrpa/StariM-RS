package io.stari.monitor.next.diagnostics;

import android.os.Process;
import android.os.SystemClock;
import android.util.Log;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Objects;

/** Event history only. Never logs per-frame telemetry or configuration contents. */
public final class DiagnosticLog {
    private static final String TAG = "StariNext";
    private static final int EVENT_COUNT = 128;
    private static final int EVENT_LIMIT = 8192;
    private static final long MERGE_WINDOW_MS = 15_000;
    private static final ArrayDeque<Entry> EVENTS = new ArrayDeque<>();
    private DiagnosticLog() {}

    public static void event(String phase, String reason) { record(phase, reason, null); }
    public static void error(String phase, String reason, Throwable error) { record(phase, reason, error); }

    private static void record(String phase, String reason, Throwable error) {
        long now = SystemClock.elapsedRealtime();
        String detail = "phase=" + phase + " " + reason;
        if (detail.length() > EVENT_LIMIT) detail = detail.substring(0, EVENT_LIMIT) + " [truncated]";
        String signature = error == null ? null : error.getClass().getName() + ":" + error.getMessage();
        synchronized (EVENTS) {
            Entry last = EVENTS.peekLast();
            if (last != null && now - last.lastSeen <= MERGE_WINDOW_MS && last.detail.equals(detail)
                    && Objects.equals(last.signature, signature)) {
                last.lastSeen = now;
                last.count++;
                return;
            }
            String stack = error == null ? "" : Log.getStackTraceString(error);
            String line = Instant.now() + " uptime_ms=" + now + " pid=" + Process.myPid()
                    + " uid=" + Process.myUid() + " " + detail + (stack.isEmpty() ? "" : "\n" + stack);
            if (line.length() > EVENT_LIMIT) line = line.substring(0, EVENT_LIMIT) + "\n[truncated]";
            if (EVENTS.size() == EVENT_COUNT) EVENTS.removeFirst();
            EVENTS.addLast(new Entry(now, detail, signature, line));
        }
        AppTimeline.record(System.currentTimeMillis(), now, phase, reason, error != null);
        if (error == null) Log.i(TAG, detail); else Log.e(TAG, detail, error);
    }

    public static String snapshot() {
        return snapshot(Integer.MAX_VALUE);
    }

    public static String snapshot(int byteLimit) {
        var entries = new ArrayDeque<String>();
        int remaining = byteLimit;
        synchronized (EVENTS) {
            var recent = EVENTS.descendingIterator();
            while (recent.hasNext()) {
                Entry entry = recent.next();
                String line = entry.line + (entry.count == 1 ? "" :
                        "\n[repeated " + entry.count + " times, last_uptime_ms=" + entry.lastSeen + "]");
                int bytes = line.getBytes(StandardCharsets.UTF_8).length + 2;
                if (bytes > remaining) {
                    entries.addFirst("[older events omitted]");
                    break;
                }
                entries.addFirst(line);
                remaining -= bytes;
            }
        }
        return String.join("\n\n", entries) + "\n";
    }

    private static final class Entry {
        final String detail;
        final String signature;
        final String line;
        long lastSeen;
        int count = 1;

        Entry(long lastSeen, String detail, String signature, String line) {
            this.lastSeen = lastSeen;
            this.detail = detail;
            this.signature = signature;
            this.line = line;
        }
    }
}
