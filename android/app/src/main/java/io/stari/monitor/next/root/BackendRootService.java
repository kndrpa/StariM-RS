package io.stari.monitor.next.root;

import android.content.Intent;
import android.os.Binder;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import com.topjohnwu.superuser.ipc.RootService;
import io.stari.monitor.next.BuildConfig;
import io.stari.monitor.next.diagnostics.DiagnosticLog;
import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;

public final class BackendRootService extends RootService {
    private final CompletableFuture<Integer> initialized = new CompletableFuture<>();
    private int ownerUid;
    private int systemUiUid = -1;
    private final ThreadPoolExecutor diagnostics = new ThreadPoolExecutor(0, 1, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(1), task -> { Thread thread = new Thread(task, "Stari-RootDiagnostic"); thread.setDaemon(true); return thread; });

    @Override public void onCreate() {
        ownerUid = getApplicationInfo().uid;
        systemUiUid = SystemUiIdentity.resolve(this);
        DiagnosticLog.event("root", "created uid=" + Process.myUid() + " owner_uid=" + ownerUid + " build=" + BuildConfig.VERSION_CODE);
        Thread init = new Thread(() -> {
            try {
                RustBackend.load(); int status = RustBackend.nativeInitialize();
                DiagnosticLog.event("root", "Rust initialization status=" + status);
                initialized.complete(status);
            } catch (Throwable error) {
                DiagnosticLog.error("root", "Rust initialization failed", error); initialized.completeExceptionally(error);
            }
        }, "Stari-Initialize");
        init.setDaemon(true);
        init.start();
    }

    private void enforceCaller() {
        int caller = Binder.getCallingUid();
        if (!CallerPolicy.allowed(caller, ownerUid, systemUiUid)) {
            String detail = "Root caller denied uid=" + caller + " owner_uid=" + ownerUid + " systemui_uid=" + systemUiUid;
            DiagnosticLog.event("identity", detail);
            throw new SecurityException(detail);
        }
    }

    private final IRootBackend.Stub binder = new IRootBackend.Stub() {
        @Override public int rootUid() { enforceCaller(); return Process.myUid(); }
        @Override public int buildNumber() { enforceCaller(); return BuildConfig.VERSION_CODE; }
        @Override public boolean restartSystemUi() {
            if (Binder.getCallingUid() != ownerUid) throw new SecurityException("Only the app may restart SystemUI");
            try { return RootActions.restartSystemUi(); }
            catch (IOException error) { throw new IllegalStateException(error.getMessage(), error); }
        }
        @Override public void diagnostics(ParcelFileDescriptor output) {
            try (output) {
                if (!CallerPolicy.allowedDiagnostics(Binder.getCallingUid(), ownerUid)) throw new SecurityException("Diagnostics caller not allowed");
                if (output == null) throw new IOException("Missing diagnostic FD");
                ParcelFileDescriptor owned = ParcelFileDescriptor.dup(output.getFileDescriptor());
                try {
                    diagnostics.execute(() -> {
                        try (var stream = new ParcelFileDescriptor.AutoCloseOutputStream(owned)) {
                            String status;
                            try { status = initialized.isDone() ? String.valueOf(initialized.join()) : "pending"; }
                            catch (Exception error) { status = error.toString(); }
                            stream.write(RootDiagnostics.collect(status, ownerUid, systemUiUid).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                        } catch (Throwable error) { DiagnosticLog.error("root", "Diagnostic stream failed", error); }
                    });
                } catch (RuntimeException error) { owned.close(); throw error; }
            } catch (IOException error) { throw new IllegalStateException("Cannot create diagnostic stream", error); }
        }
        @Override public boolean openSession(ParcelFileDescriptor stream) {
            final int caller = Binder.getCallingUid();
            try (stream) {
                enforceCaller();
                if (stream == null) throw new IOException("Missing session FD");
                int status = initialized.get(15, TimeUnit.SECONDS);
                if (status != 0) throw new IOException(switch (status) {
                    case 1 -> "未获得 Root 权限";
                    case 3 -> "无法访问后端配置目录";
                    case 4 -> "StariM RS 后端仍在运行，请重启后再试";
                    default -> "Root 后端初始化失败（" + status + "）";
                });
                return RustBackend.nativeOpen(stream.detachFd(), caller, CallerPolicy.isSystemUi(caller, systemUiUid));
            } catch (Exception error) {
                DiagnosticLog.error("root", "Session failed uid=" + caller, error);
                throw new IllegalStateException(error.getMessage(), error);
            }
        }
    };

    @Override public IBinder onBind(Intent intent) { return binder; }
}
