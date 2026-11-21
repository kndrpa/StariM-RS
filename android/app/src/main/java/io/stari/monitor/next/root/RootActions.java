package io.stari.monitor.next.root;

import java.io.IOException;
import java.io.ByteArrayOutputStream;
import java.util.concurrent.TimeUnit;

/** Fixed, user-requested Root actions. No caller-provided commands are accepted. */
final class RootActions {
    private RootActions() {}

    static boolean restartSystemUi() throws IOException {
        Process process = new ProcessBuilder("/system/bin/toybox", "killall", "-s", "9", "com.android.systemui")
                .redirectErrorStream(true).start();
        try {
            if (!process.waitFor(5, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new IOException("重启 SystemUI 超时");
            }
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[512];
            try (var input = process.getInputStream()) {
                for (int count, remaining = 2048; remaining > 0 && (count = input.read(buffer, 0, Math.min(buffer.length, remaining))) > 0;) {
                    output.write(buffer, 0, count);
                    remaining -= count;
                }
            }
            if (process.exitValue() != 0) {
                String detail = new String(output.toByteArray(), java.nio.charset.StandardCharsets.UTF_8).trim();
                throw new IOException(detail.isEmpty() ? "找不到 SystemUI 进程或重启失败" : detail);
            }
            return true;
        } catch (InterruptedException error) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new IOException("重启 SystemUI 已取消", error);
        }
    }
}
