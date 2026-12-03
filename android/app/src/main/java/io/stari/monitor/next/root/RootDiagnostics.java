package io.stari.monitor.next.root;

import android.os.Process;
import android.os.SystemClock;
import io.stari.monitor.next.diagnostics.CommandCapture;
import io.stari.monitor.next.diagnostics.CommandResult;
import io.stari.monitor.next.diagnostics.DiagnosticBundle;
import io.stari.monitor.next.diagnostics.DiagnosticLog;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.LongFunction;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/** Bounded evidence from fixed kernel paths, available before the Rust backend starts. */
final class RootDiagnostics {
    private static final int NODE_LIMIT = 4 * 1024;
    private static final int NODE_BUDGET = 240 * 1024;
    private static final int EVENT_LIMIT = 64 * 1024;
    private static final long COLLECTION_MS = 13_500;
    private static final long COMMAND_MS = 4_000;
    private static final long NODE_TIMEOUT_MS = 500;
    private static final ThreadPoolExecutor NODE_READER = new ThreadPoolExecutor(1, 1, 10, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(1), task -> {
        Thread thread = new Thread(task, "Stari-RootNodes");
        thread.setDaemon(true);
        return thread;
    });
    static { NODE_READER.allowCoreThreadTimeOut(true); }
    private static final Pattern CPU_DIRECTORY = Pattern.compile("cpu[0-9]+");
    private static final Pattern THERMAL_DIRECTORY = Pattern.compile("thermal_zone[0-9]+");

    private RootDiagnostics() {}

    static void collect(PrintWriter out, String initialization, int ownerUid, int systemUiUid) throws IOException {
        long started = SystemClock.elapsedRealtime();
        var evidence = new Evidence(out, started + COLLECTION_MS);
        out.append("Stari Root diagnostics\nuid=").append(Integer.toString(Process.myUid()))
                .append(" pid=").append(Integer.toString(Process.myPid()))
                .append(" uptime_ms=").append(Long.toString(started))
                .append("\nowner_uid=").append(Integer.toString(ownerUid))
                .append("\nsystemui_uid=").append(Integer.toString(systemUiUid))
                .append("\ninitialization=").append(initialization).append('\n');
        evidence.flush();

        evidence.nodes("Root environment", List.of("/proc/self/attr/current", "/sys/fs/selinux/enforce", "/proc/version"));
        evidence.nodes("FPSGO", List.of("/sys/kernel/fpsgo/fstb/fpsgo_status", "/sys/kernel/debug/fpsgo/fstb/fpsgo_status",
                "/proc/perfmgr/fstb/fpsgo_status", "/proc/fpsgo/fstb/fpsgo_status",
                "/sys/kernel/fpsgo_v3/fstb/fpsgo_status", "/sys/kernel/fpsgo_v8/fstb/fpsgo_status",
                "/sys/kernel/debug/fpsgo_v3/fstb/fpsgo_status", "/proc/fpsgo_v3/fstb/fpsgo_status",
                "/sys/kernel/fpsgo/fstb/fstb_info", "/proc/perfmgr/fstb/fstb_info"));

        var panel = new LinkedHashSet<>(List.of("/sys/class/drm/sde-crtc-0/measured_fps",
                "/sys/class/graphics/fb0/measured_fps", "/sys/class/drm/res_info_fps",
                "/sys/devices/platform/soc/ae00000.qcom,mdss_mdp/drm/card0/card0-DSI-1/measured_fps",
                "/sys/kernel/debug/dri/0/measured_fps", "/sys/kernel/ged/hal/fps", "/sys/kernel/debug/ged/hal/fps"));
        for (Path entry : evidence.directories("/sys/class/drm", name -> name.startsWith("card"), 24)) {
            panel.add(entry.resolve("measured_fps").toString());
            panel.add(entry.resolve("panel/measured_fps").toString());
            for (Path device : evidence.directories(entry + "/device",
                    name -> name.contains("crtc") || name.contains("DSI"), 16)) {
                panel.add(device.resolve("measured_fps").toString());
                panel.add(device.resolve("panel/measured_fps").toString());
            }
        }
        evidence.nodes("Panel FPS", panel);

        var gpu = new LinkedHashSet<>(List.of("/sys/kernel/ged/hal/current_freqency",
                "/sys/kernel/ged/hal/gpu_utilization", "/sys/module/ged/parameters/gpu_loading",
                "/sys/kernel/debug/ged/hal/gpu_utilization", "/proc/mali/utilization", "/proc/mtk_mali/utilization",
                "/sys/class/kgsl/kgsl-3d0/clock_mhz", "/sys/class/kgsl/kgsl-3d0/devfreq/cur_freq",
                "/sys/class/kgsl/kgsl-3d0/cur_gpu_clock_freq", "/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage",
                "/sys/class/kgsl/kgsl-3d0/gpu_load"));
        for (Path entry : evidence.directories("/sys/class/devfreq", name -> {
            String value = name.toLowerCase(Locale.ROOT);
            return value.contains("gpu") || value.contains("mali") || value.contains("kgsl");
        }, 16)) {
            for (String field : List.of("cur_freq", "load", "utilization", "gpu_loading")) {
                gpu.add(entry.resolve(field).toString());
            }
        }
        evidence.nodes("GPU", gpu);

        var cpu = new ArrayList<String>();
        cpu.add("/proc/stat");
        for (Path entry : evidence.directories("/sys/devices/system/cpu", name -> CPU_DIRECTORY.matcher(name).matches(), 32)) {
            cpu.add(entry.resolve("cpufreq/scaling_cur_freq").toString());
        }
        evidence.nodes("CPU", cpu);
        evidence.nodes("Memory and network", List.of("/proc/meminfo", "/proc/net/dev"));

        var temperatures = new ArrayList<String>();
        for (Path entry : evidence.directories("/sys/class/thermal", name -> THERMAL_DIRECTORY.matcher(name).matches(), 24)) {
            temperatures.add(entry.resolve("type").toString());
            temperatures.add(entry.resolve("temp").toString());
        }
        evidence.nodes("Thermal zones", temperatures);

        var battery = new ArrayList<String>();
        for (String supply : List.of("battery", "bms")) {
            for (String field : List.of("status", "temp", "voltage_now", "current_now", "capacity")) {
                battery.add("/sys/class/power_supply/" + supply + "/" + field);
            }
        }
        evidence.nodes("Battery", battery);

        out.append("\n=== Root events (this process) ===\n");
        out.append(DiagnosticLog.snapshot(EVENT_LIMIT));
        evidence.flush();
        String logcatStatus = evidence.command("Logcat (StariM RS and related framework messages)", CommandCapture::rootLogcatResult);
        out.append("\nlogcat_status=").append(logcatStatus);
        out.append("\ncollection_elapsed_ms=").append(Long.toString(SystemClock.elapsedRealtime() - started));
        out.append("\n").append(DiagnosticBundle.ROOT_COMPLETE).append('\n');
        evidence.flush();
    }

    private static final class Evidence {
        private final PrintWriter out;
        private final long deadline;
        private int nodeBytes;
        private boolean nodeReaderUnavailable;

        Evidence(PrintWriter out, long deadline) {
            this.out = out;
            this.deadline = deadline;
        }

        long remaining() {
            return deadline - SystemClock.elapsedRealtime();
        }

        void flush() throws IOException {
            if (out.checkError()) throw new IOException("Root diagnostic output closed");
        }

        void nodes(String group, java.util.Collection<String> paths) throws IOException {
            out.append("\n=== ").append(group).append(" ===\n");
            flush();
            var missing = new ArrayList<String>();
            int readable = 0;
            int failed = 0;
            int truncated = 0;
            for (String path : paths) {
                if (remaining() <= 0 || nodeBytes >= NODE_BUDGET || nodeReaderUnavailable) break;
                byte[] bytes;
                int size = Math.min(NODE_LIMIT, NODE_BUDGET - nodeBytes) + 1;
                try {
                    bytes = readFile(() -> {
                        try (var input = Files.newInputStream(Paths.get(path))) { return input.readNBytes(size); }
                    });
                } catch (NoSuchFileException error) {
                    missing.add(path);
                    continue;
                } catch (AccessDeniedException | SecurityException error) {
                    out.append("denied ").append(path).append('\n');
                    failed++;
                    continue;
                } catch (IOException error) {
                    out.append("read_error ").append(path).append(" ").append(error.toString()).append('\n');
                    failed++;
                    continue;
                }
                int accepted = Math.min(Math.min(bytes.length, NODE_LIMIT), NODE_BUDGET - nodeBytes);
                String value = new String(bytes, 0, accepted, StandardCharsets.UTF_8);
                nodeBytes += accepted;
                out.append("-- ").append(path).append(" --\n").append(value);
                if (bytes.length > accepted) {
                    out.append("\n[node truncated]");
                    truncated++;
                }
                out.append('\n');
                readable++;
                flush();
            }
            if (!missing.isEmpty()) {
                out.append("missing candidates (").append(Integer.toString(missing.size())).append(")\n");
                for (String path : missing) out.append("  ").append(path).append('\n');
            }
            int skipped = paths.size() - readable - failed - missing.size();
            String status = skipped > 0 || truncated > 0 || failed > 0 ? "partial" : readable > 0 ? "ok" : "unavailable";
            out.append("status=").append(status)
                    .append(" readable=").append(Integer.toString(readable))
                    .append(" missing=").append(Integer.toString(missing.size()))
                    .append(" failed=").append(Integer.toString(failed))
                    .append(" truncated=").append(Integer.toString(truncated))
                    .append(" skipped=").append(Integer.toString(skipped)).append('\n');
            if (skipped > 0) {
                String reason = nodeReaderUnavailable ? "node_reader_unavailable"
                        : remaining() <= 0 ? "deadline" : "node_budget";
                out.append("limit=").append(reason).append('\n');
            }
            flush();
        }

        Iterable<Path> directories(String path, Predicate<String> accepts, int limit) {
            if (remaining() <= 0 || nodeReaderUnavailable) return List.of();
            try {
                var result = readFile(() -> scanDirectory(path, accepts, limit));
                if (result.truncated()) out.append("\ndirectory_truncated ").append(path).append('\n');
                return result.entries();
            }
            catch (NoSuchFileException ignored) { return List.of(); }
            catch (IOException | DirectoryIteratorException | SecurityException error) {
                out.append("\ndirectory_error ").append(path).append(" ").append(error.toString()).append('\n');
                return List.of();
            }
        }

        private record DirectoryScan(Iterable<Path> entries, boolean truncated) {}

        private DirectoryScan scanDirectory(String path, Predicate<String> accepts, int limit) throws IOException {
            var entries = new TreeSet<Path>();
            boolean truncated = false;
            try (var files = Files.newDirectoryStream(Paths.get(path))) {
                for (Path entry : files) {
                    if (Thread.currentThread().isInterrupted()) break;
                    if (accepts.test(entry.getFileName().toString())) {
                        entries.add(entry);
                        if (entries.size() > limit) {
                            entries.pollLast();
                            truncated = true;
                        }
                    }
                }
            }
            return new DirectoryScan(entries, truncated);
        }

        private <T> T readFile(Callable<T> read) throws IOException {
            java.util.concurrent.Future<T> task;
            try { task = NODE_READER.submit(read); }
            catch (RejectedExecutionException error) {
                nodeReaderUnavailable = true;
                throw new IOException("Node worker busy", error);
            }
            try { return task.get(Math.min(NODE_TIMEOUT_MS, Math.max(1, remaining())), TimeUnit.MILLISECONDS); }
            catch (TimeoutException error) {
                nodeReaderUnavailable = true;
                task.cancel(true);
                NODE_READER.purge();
                throw new IOException("Kernel read timed out", error);
            } catch (InterruptedException error) {
                task.cancel(true);
                Thread.currentThread().interrupt();
                throw new IOException("Kernel read interrupted", error);
            } catch (ExecutionException error) {
                Throwable cause = error.getCause();
                if (cause instanceof IOException io) throw io;
                if (cause instanceof RuntimeException runtime) throw runtime;
                if (cause instanceof Error fatal) throw fatal;
                throw new IOException(cause);
            }
        }

        String command(String title, LongFunction<CommandResult> take) throws IOException {
            out.append("\n=== ").append(title).append(" ===\n");
            flush();
            long available = Math.min(COMMAND_MS, remaining() - 250);
            CommandResult result = available > 0 ? take.apply(available) : null;
            out.append(result != null ? result.renderLog() : "status=skipped limit=deadline\n");
            flush();
            return result != null ? result.getStatus() : "skipped";
        }
    }
}
