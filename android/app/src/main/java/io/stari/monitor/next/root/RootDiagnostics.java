package io.stari.monitor.next.root;

import android.os.Process;
import android.os.SystemClock;
import io.stari.monitor.next.diagnostics.CommandCapture;
import io.stari.monitor.next.diagnostics.DiagnosticLog;
import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;

/** Explicitly requested evidence only; no recursive scan, writes, or arbitrary caller paths. */
final class RootDiagnostics {
    private RootDiagnostics() {}
    static String collect(String initialization, int ownerUid, int systemUiUid) {
        StringBuilder out = new StringBuilder("Stari Root diagnostics\nuid=").append(Process.myUid())
                .append(" pid=").append(Process.myPid()).append(" uptime_ms=").append(SystemClock.elapsedRealtime())
                .append("\nowner_uid=").append(ownerUid).append("\nsystemui_uid=").append(systemUiUid)
                .append("\ninitialization=").append(initialization).append("\n\n");
        for (String path : new String[]{"/proc/self/attr/current", "/sys/fs/selinux/enforce", "/proc/version",
                "/proc/stat", "/proc/meminfo",
                "/sys/kernel/ged/hal/current_freqency", "/sys/kernel/ged/hal/gpu_utilization",
                "/sys/module/ged/parameters/gpu_loading", "/sys/kernel/debug/ged/hal/gpu_utilization",
                "/proc/mali/utilization", "/proc/mtk_mali/utilization",
                "/sys/class/kgsl/kgsl-3d0/clock_mhz", "/sys/class/kgsl/kgsl-3d0/devfreq/cur_freq",
                "/sys/class/kgsl/kgsl-3d0/cur_gpu_clock_freq", "/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage",
                "/sys/class/kgsl/kgsl-3d0/gpu_load"}) node(out, path);
        File[] devfreq = directories(out, "/sys/class/devfreq");
        for (File entry : devfreq) {
            String name = entry.getName().toLowerCase(Locale.ROOT);
            if (name.contains("gpu") || name.contains("mali") || name.contains("kgsl"))
                for (String field : new String[]{"cur_freq", "load", "utilization", "gpu_loading"}) node(out, entry + "/" + field);
        }
        for (File entry : directories(out, "/sys/devices/system/cpu"))
            if (entry.getName().matches("cpu[0-9]+")) node(out, entry + "/cpufreq/scaling_cur_freq");
        for (String supply : new String[]{"battery", "bms"})
            for (String field : new String[]{"status", "temp", "voltage_now", "current_now"})
                node(out, "/sys/class/power_supply/" + supply + "/" + field);
        out.append("\n=== Root events (this process) ===\n").append(DiagnosticLog.snapshot());
        out.append("\n=== StariNext logcat (Root visibility, bounded recent buffer) ===\n").append(CommandCapture.moduleLogcat());
        out.append("\n=== Framework loading errors (this module only) ===\n").append(CommandCapture.frameworkLogcat());
        return out.toString();
    }
    private static File[] directories(StringBuilder out, String path) {
        File[] files = new File(path).listFiles();
        out.append("\n=== directory ").append(path).append(" ===\n");
        if (files == null) { out.append("unavailable / permission denied\n"); return new File[0]; }
        Arrays.sort(files, (a, b) -> a.getName().compareTo(b.getName()));
        int limit = Math.min(files.length, 64);
        for (int i = 0; i < limit; i++) out.append(files[i].getName()).append('\n');
        if (files.length > limit) out.append("[directory truncated]\n");
        return Arrays.copyOf(files, limit);
    }
    private static void node(StringBuilder out, String path) {
        out.append("\n=== ").append(path).append(" ===\n");
        try (FileInputStream input = new FileInputStream(path)) {
            byte[] bytes = new byte[4097];
            int length = 0;
            for (int n; length < bytes.length && (n = input.read(bytes, length, bytes.length - length)) > 0;) length += n;
            out.append(new String(bytes, 0, Math.min(length, 4096), StandardCharsets.UTF_8));
            if (length > 4096) out.append("\n[node truncated]");
            out.append('\n');
        } catch (Exception error) { out.append("ERROR: ").append(error).append('\n'); }
    }
}
