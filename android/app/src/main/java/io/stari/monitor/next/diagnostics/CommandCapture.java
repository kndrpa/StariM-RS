package io.stari.monitor.next.diagnostics;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/** Fixed-argument read-only tools, bounded by both bytes and wall time. No shell expansion. */
public final class CommandCapture {
    private CommandCapture() {}
    public static String run(List<String> command, int limit, long timeoutMs) {
        Process process = null;
        try {
            process = new ProcessBuilder(command).redirectErrorStream(true).start();
            Process child = process;
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            AtomicBoolean truncated = new AtomicBoolean();
            Thread reader = new Thread(() -> {
                try (var input = child.getInputStream()) {
                    byte[] chunk = new byte[4096];
                    for (int n; (n = input.read(chunk)) != -1;) {
                        synchronized (buffer) {
                            int accepted = Math.min(n, limit - buffer.size());
                            if (accepted > 0) buffer.write(chunk, 0, accepted);
                            if (accepted < n || buffer.size() >= limit) {
                                truncated.set(true); child.destroyForcibly(); return;
                            }
                        }
                    }
                } catch (Exception ignored) { /* Timeout/limit closes the child pipe. */ }
            }, "Stari-CommandRead");
            reader.setDaemon(true); reader.start();
            boolean finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
            if (!finished) process.destroyForcibly();
            reader.join(500);
            synchronized (buffer) {
                return "command=" + String.join(" ", command) + "\nexit=" + (finished ? process.exitValue() : "timeout")
                        + " truncated=" + truncated.get() + "\n" + new String(buffer.toByteArray(), StandardCharsets.UTF_8);
            }
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt(); return "command interrupted\n";
        } catch (Exception error) { return "command failed: " + error + "\n"; }
        finally { if (process != null) process.destroyForcibly(); }
    }
    public static String moduleLogcat() {
        return run(List.of("/system/bin/logcat", "-d", "-b", "main", "-b", "system", "-b", "crash",
                "-v", "threadtime", "-t", "1500", "-s", "StariNext:V"), 262144, 4000);
    }
    public static String frameworkLogcat() {
        String captured = run(List.of("/system/bin/logcat", "-d", "-b", "main", "-b", "system", "-b", "crash",
                "-v", "threadtime", "-t", "1500", "-s", "LSPosed-Bridge:V", "LSPosed:V", "Xposed:V", "Vector:V", "AndroidRuntime:E"), 262144, 4000);
        int header = captured.indexOf('\n', captured.indexOf('\n') + 1);
        return (header >= 0 ? captured.substring(0, header + 1) : "") + filterFrameworkLog(captured);
    }
    static String filterFrameworkLog(String captured) {
        Pattern line = Pattern.compile("^\\S+\\s+\\S+\\s+(\\d+\\s+\\d+\\s+[VDIWEFAS]\\s+[^:]+):\\s?(.*)$");
        StringBuilder selected = new StringBuilder();
        String thread = "";
        int remaining = 0;
        for (String entry : captured.split("\\n")) {
            var match = line.matcher(entry);
            if (!match.matches()) continue;
            String message = match.group(2);
            if (message.contains(io.stari.monitor.next.BuildConfig.APPLICATION_ID) || message.contains("io.stari.monitor.next") || message.contains("StariM RS")) {
                selected.append(entry).append('\n'); thread = match.group(1); remaining = 32;
            } else if (remaining > 0 && thread.equals(match.group(1)) &&
                    (message.trim().startsWith("at ") || message.startsWith("Caused by:")
                            || message.startsWith("java.") || message.startsWith("android.") || message.startsWith("... "))) {
                selected.append(entry).append('\n'); remaining--;
            } else if (thread.equals(match.group(1))) remaining = 0;
        }
        return selected.length() == 0 ? "No recent framework entries for StariM RS.\n" : selected.toString();
    }
}
