package io.stari.monitor.next.root;

import android.content.Context;
import android.net.Uri;
import android.os.Bundle;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.system.Os;
import android.system.OsConstants;
import io.stari.monitor.next.BuildConfig;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.atomic.AtomicBoolean;

/** Binder-authenticated anonymous stream. FD shutdown interrupts blocking reads and writes. */
public final class BackendChannel implements Closeable {
    private final ParcelFileDescriptor socket;
    private final IRootBackend backend;
    private final InputStream input;
    private final OutputStream output;
    private final AtomicBoolean closed = new AtomicBoolean();

    private BackendChannel(ParcelFileDescriptor socket, IRootBackend backend) throws IOException {
        this.socket = socket;
        this.backend = backend;
        input = new ParcelFileDescriptor.AutoCloseInputStream(socket);
        try { output = new ParcelFileDescriptor.AutoCloseOutputStream(ParcelFileDescriptor.dup(socket.getFileDescriptor())); }
        catch (IOException error) { input.close(); throw error; }
    }
    public InputStream getInputStream() { return input; }
    public OutputStream getOutputStream() { return output; }
    public IRootBackend getBackend() { return backend; }

    public static BackendChannel open(Context context, boolean interactive) throws IOException {
        if (Looper.myLooper() == Looper.getMainLooper()) throw new IOException("连接必须在后台执行");
        try {
            IRootBackend backend;
            if (interactive) backend = RootBackendManager.connect(context, true);
            else {
                Bundle result = context.getContentResolver().call(Uri.parse("content://" + BackendProvider.AUTHORITY), "backend", null, null);
                if (result == null || result.getBinder("backend") == null)
                    throw new IOException(result == null ? "无法连接 App" : result.getString("error", "请先打开 App"));
                backend = IRootBackend.Stub.asInterface(result.getBinder("backend"));
            }
            if (backend.rootUid() != 0) throw new IOException("拒绝非 Root 后端");
            if (backend.buildNumber() != BuildConfig.VERSION_CODE) throw new IOException("后端版本不一致，请重新打开 App");
            // Keep the socket's SELinux label in the client domain. A root-created
            // socket can permit read/write yet deny getopt/setopt/shutdown in clients.
            ParcelFileDescriptor[] pair = ParcelFileDescriptor.createSocketPair();
            try {
                if (!backend.openSession(pair[1])) throw new IOException("后端连接数已满");
                return new BackendChannel(pair[0], backend);
            } catch (Exception error) {
                pair[0].close(); throw error;
            } finally { pair[1].close(); }
        } catch (IOException error) {
            throw error;
        } catch (Exception error) {
            throw new IOException(error.getMessage() == null ? "后端连接失败" : error.getMessage(), error);
        }
    }

    @Override public void close() {
        if (!closed.compareAndSet(false, true)) return;
        try { Os.shutdown(socket.getFileDescriptor(), OsConstants.SHUT_RDWR); } catch (Exception ignored) {}
        try { input.close(); } catch (IOException ignored) {}
        try { output.close(); } catch (IOException ignored) {}
    }
}
