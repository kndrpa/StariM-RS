package io.stari.monitor.next.root;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import com.topjohnwu.superuser.Shell;
import com.topjohnwu.superuser.ipc.RootService;
import io.stari.monitor.next.diagnostics.DiagnosticLog;
import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Lives in the ordinary App process. RootService daemon survives this process. */
public final class RootBackendManager {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static CompletableFuture<IRootBackend> pending;
    private static ServiceConnection binding;
    private RootBackendManager() {}

    /** Export must never create a new shell, prompt for root, or wait for authorization. */
    public static synchronized IRootBackend connectedForDiagnostics() {
        if (pending == null || !pending.isDone() || pending.isCompletedExceptionally()) return null;
        return pending.getNow(null);
    }

    public static IRootBackend connect(Context context, boolean interactive) throws IOException {
        if (Looper.myLooper() == Looper.getMainLooper()) throw new IOException("Root 连接必须在后台执行");
        Context app = context.getApplicationContext();
        if (!interactive && !app.getSharedPreferences("root", 0).getBoolean("enabled", false)) {
            throw new IOException("请先打开 App 完成 Root 授权");
        }
        CompletableFuture<IRootBackend> attempt = request(app);
        try { return attempt.get(30, TimeUnit.SECONDS); }
        catch (Exception error) {
            if (!attempt.isDone()) attempt.completeExceptionally(new IOException("Root 授权或启动超时，请重试"));
            Throwable cause = error.getCause() == null ? error : error.getCause();
            throw new IOException(cause.getMessage() == null ? "Root 启动失败" : cause.getMessage(), cause);
        }
    }

    public static void restore(Context context) {
        Context app = context.getApplicationContext();
        if (app.getSharedPreferences("root", 0).getBoolean("enabled", false)) request(app);
    }

    private static CompletableFuture<IRootBackend> request(Context app) {
        synchronized (RootBackendManager.class) {
            if (pending == null) {
                pending = new CompletableFuture<>();
                CompletableFuture<IRootBackend> created = pending;
                MAIN.post(() -> begin(app, created));
            }
            return pending;
        }
    }

    private static void begin(Context app, CompletableFuture<IRootBackend> attempt) {
        DiagnosticLog.event("root-client", "authorization/bind requested");
        attempt.whenComplete((backend, error) -> {
            if (error != null) DiagnosticLog.error("root-client", "Root connection failed", error);
            else DiagnosticLog.event("root-client", "Root Binder connected");
        });
        // libsu builds its shell asynchronously. No su command is run on main.
        MAIN.postDelayed(() -> attempt.completeExceptionally(new IOException("Root 授权或启动超时，请重试")), 30000);
        try { Shell.getShell(shell -> MAIN.post(() -> {
            if (attempt.isDone()) return;
            if (!shell.isRoot()) {
                attempt.completeExceptionally(new IOException("未获得 Root 权限，请在 Root 管理器中授权后重试"));
                return;
            }
            ServiceConnection connection = new ServiceConnection() {
                @Override public void onServiceConnected(ComponentName name, IBinder service) {
                    if (attempt.isDone()) { RootService.unbind(this); return; }
                    app.getSharedPreferences("root", 0).edit().putBoolean("enabled", true).apply();
                    attempt.complete(IRootBackend.Stub.asInterface(service));
                }
                @Override public void onServiceDisconnected(ComponentName name) {
                    attempt.completeExceptionally(new IOException("Root 服务已断开"));
                    synchronized (RootBackendManager.class) {
                        if (pending == attempt) { pending = null; binding = null; }
                    }
                }
                @Override public void onNullBinding(ComponentName name) {
                    attempt.completeExceptionally(new IOException("Root 服务未返回连接"));
                }
            };
            synchronized (RootBackendManager.class) {
                if (pending != attempt || attempt.isDone()) return;
                binding = connection;
            }
            try {
                RootService.bind(new Intent(app, BackendRootService.class).addCategory(RootService.CATEGORY_DAEMON_MODE), connection);
            } catch (Exception error) { attempt.completeExceptionally(error); }
        })); } catch (RuntimeException error) { attempt.completeExceptionally(error); }
    }

    /** Explicit retry clears a denied/timed-out shell; automatic reconnect does not repeatedly prompt. */
    public static void retry() {
        DiagnosticLog.event("root-client", "explicit retry");
        ServiceConnection old;
        synchronized (RootBackendManager.class) {
            old = binding; binding = null;
            if (pending != null && !pending.isDone()) pending.completeExceptionally(new IOException("正在重新连接"));
            pending = null;
        }
        if (old != null) MAIN.post(() -> RootService.unbind(old));
        Shell shell = Shell.getCachedShell();
        if (shell != null && !shell.isRoot()) try { shell.close(); } catch (IOException ignored) {}
    }
}
