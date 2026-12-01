package io.stari.monitor.next.diagnostics;

import android.app.Service;
import android.content.Intent;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import io.stari.monitor.next.BuildConfig;
import io.stari.monitor.next.root.IRootBackend;
import io.stari.monitor.next.root.ITaskFpsListener;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/** Non-root remote process used only to exercise AIDL FD transfer and ownership. */
public final class IpcSmokeService extends Service {
    private final IRootBackend.Stub binder = new IRootBackend.Stub() {
        @Override public int rootUid() { return android.os.Process.myUid(); }
        @Override public int buildNumber() { return BuildConfig.VERSION_CODE; }
        @Override public boolean restartSystemUi() { return false; }
        @Override public void startTaskFps(int taskId, ITaskFpsListener listener) { throw new UnsupportedOperationException(); }
        @Override public void stopTaskFps(ITaskFpsListener listener) { throw new UnsupportedOperationException(); }
        @Override public void diagnosticTimeline(ParcelFileDescriptor output, boolean detailed) { diagnostics(output); }
        @Override public void diagnostics(ParcelFileDescriptor output) {
            try (var stream = new ParcelFileDescriptor.AutoCloseOutputStream(output)) {
                stream.write("binder-pipe-evidence".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            } catch (IOException error) { throw new IllegalStateException(error); }
        }
        @Override public boolean openSession(ParcelFileDescriptor fd) {
            new Thread(() -> {
                try (var input = new ParcelFileDescriptor.AutoCloseInputStream(fd);
                     var output = new ParcelFileDescriptor.AutoCloseOutputStream(ParcelFileDescriptor.dup(fd.getFileDescriptor()))) {
                    var incoming = new DataInputStream(input);
                    var outgoing = new DataOutputStream(output);
                    if (!"ping".equals(incoming.readUTF())) throw new IOException("Unexpected request");
                    outgoing.writeUTF("pong"); outgoing.flush();
                    incoming.read(); // Client shutdown must release the remote reader too.
                } catch (IOException ignored) { /* Client cancellation is expected. */ }
            }, "Stari-IpcSmoke").start();
            return true;
        }
    };
    @Override public IBinder onBind(Intent intent) { return binder; }
}
