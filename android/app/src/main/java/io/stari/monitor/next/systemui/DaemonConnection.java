package io.stari.monitor.next.systemui;

import android.content.Context;
import io.stari.monitor.next.root.BackendChannel;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import io.stari.monitor.next.BuildConfig;
import io.stari.monitor.next.diagnostics.DiagnosticLog;
import io.stari.monitor.next.protocol.Monitor;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/** Independent SystemUI client. Updates replace snapshots; no unbounded writer queue exists. */
final class DaemonConnection implements Closeable {
    interface Listener {
        void onState(Monitor.State state);
        void onTelemetry(Monitor.Telemetry data);
        void onLayoutPreview(Monitor.LayoutPreview preview);
        void onConnection(boolean ready, String detail);
    }
    private static final int LIMIT = 262144;
    private static final long WRITE_TIMEOUT_MS = 6000;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Listener listener;
    private final Context context;
    private final AtomicBoolean running = new AtomicBoolean();
    private final AtomicBoolean started = new AtomicBoolean();
    private final AtomicLong ids = new AtomicLong(1);
    private final AtomicLong subscriptionRevision = new AtomicLong();
    private final AtomicLong reportRevision = new AtomicLong();
    private final Object writeLock = new Object();
    private final Semaphore wakeup = new Semaphore(0);
    private final AtomicReference<WriteAttempt> writing = new AtomicReference<>();
    // This executor never performs writes. A blocked sender cannot prevent its deadline firing.
    private final ScheduledExecutorService watchdog = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "Stari-HostDeadline"); t.setDaemon(true); return t;
    });
    private final Thread sender = daemonThread(this::sendLoop, "Stari-HostSend");
    private final Thread reader = daemonThread(this::connectLoop, "Stari-HostRead");
    private volatile Connection active;
    private volatile Monitor.Subscription subscription = Monitor.Subscription.getDefaultInstance();
    private volatile Monitor.HostReport report = Monitor.HostReport.getDefaultInstance();

    DaemonConnection(Context context, Listener listener) { this.context = context; this.listener = listener; }

    void start() {
        if (!started.compareAndSet(false, true)) return;
        running.set(true);
        watchdog.scheduleWithFixedDelay(this::checkWriteDeadline, 250, 250, TimeUnit.MILLISECONDS);
        sender.start();
        reader.start();
    }

    void setSubscription(Monitor.Subscription value) {
        subscription = value;
        subscriptionRevision.incrementAndGet();
        signalWriter();
    }

    void setReport(Monitor.HostReport value) {
        report = value;
        reportRevision.incrementAndGet();
        signalWriter();
    }

    private void signalWriter() {
        // At most one wake-up is pending, however many FPS/report updates arrive while blocked.
        synchronized (wakeup) {
            if (wakeup.availablePermits() == 0) wakeup.release();
        }
    }

    private void sendLoop() {
        Connection previous = null;
        long sentSubscription = -1;
        long sentReport = -1;
        long lastRenewal = 0;
        while (running.get()) {
            try { wakeup.tryAcquire(10, TimeUnit.SECONDS); }
            catch (InterruptedException ignored) { Thread.currentThread().interrupt(); return; }
            if (!running.get()) return;
            Connection current = active;
            if (current == null || !current.ready) continue;
            if (previous != current) {
                previous = current;
                sentSubscription = -1;
                sentReport = -1;
                lastRenewal = 0;
            }
            long now = SystemClock.elapsedRealtime();
            boolean renew = now - lastRenewal >= 10000;
            long nextSubscription = subscriptionRevision.get();
            if (renew || nextSubscription != sentSubscription) {
                if (!write(current, Monitor.Request.newBuilder().setSubscribe(subscription))) continue;
                sentSubscription = nextSubscription;
            }
            long nextReport = reportRevision.get();
            if (renew || nextReport != sentReport) {
                Monitor.HostReport snapshot = report.toBuilder().setBoottimeMs(SystemClock.elapsedRealtime()).build();
                if (!write(current, Monitor.Request.newBuilder().setHostReport(snapshot))) continue;
                sentReport = nextReport;
            }
            if (renew && write(current, Monitor.Request.newBuilder().setGetState(true))) lastRenewal = now;
        }
    }

    private void connectLoop() {
        long retryMs = 1000;
        while (running.get()) {
            Connection connected = null;
            try (BackendChannel socket = BackendChannel.open(context, false)) {
                connected = new Connection(socket);
                active = connected;
                DataInputStream input = new DataInputStream(socket.getInputStream());
                if (!write(connected, Monitor.Request.newBuilder().setHello(Monitor.Hello.newBuilder()
                        .setProtocolVersion(1).setClientVersion(BuildConfig.VERSION_NAME).setClientName("systemui"))))
                    throw new IOException("发送协议握手失败");
                while (running.get()) {
                    int length = input.readInt();
                    if (length <= 0 || length > LIMIT) throw new IOException("无效消息长度");
                    byte[] bytes = new byte[length];
                    input.readFully(bytes);
                    Monitor.Response response = Monitor.Response.parseFrom(bytes);
                    connected.lastReadAt = SystemClock.elapsedRealtime();
                    if (!connected.ready && !response.hasState() && !response.hasError()) throw new IOException("后端未完成协议握手");
                    if (response.hasError()) throw new IOException(response.getError().getCode() + ": " + response.getError().getMessage());
                    if (response.hasState()) {
                        Monitor.State state = response.getState();
                        if (state.getProtocolVersion() != 1) throw new IOException("后端协议版本不兼容");
                        if (!connected.ready) {
                            connected.ready = true;
                            retryMs = 1000;
                            deliver(() -> listener.onConnection(true, "已连接"));
                            signalWriter();
                        }
                        deliver(() -> listener.onState(state));
                    } else if (response.hasTelemetry()) {
                        Monitor.Telemetry data = response.getTelemetry();
                        deliver(() -> listener.onTelemetry(data));
                    } else if (response.hasLayoutPreview()) {
                        Monitor.LayoutPreview preview = response.getLayoutPreview();
                        deliver(() -> listener.onLayoutPreview(preview));
                    }
                }
            } catch (Exception error) {
                DiagnosticLog.error("SystemUI", "Backend connection failed uid=" + android.os.Process.myUid(), error);
                deliver(() -> listener.onConnection(false, "后端未连接: " + safeMessage(error)));
            } finally {
                if (connected != null) connected.ready = false;
                if (active == connected) active = null;
            }
            if (!running.get()) break;
            try { Thread.sleep(retryMs); }
            catch (InterruptedException ignored) { Thread.currentThread().interrupt(); break; }
            retryMs = Math.min(15000, retryMs * 2);
        }
    }

    private boolean write(Connection current, Monitor.Request.Builder builder) {
        if (!running.get()) return false;
        byte[] bytes = builder.setId(ids.getAndIncrement()).build().toByteArray();
        if (bytes.length > LIMIT) return false;
        synchronized (writeLock) {
            if (!running.get() || active != current) return false;
            WriteAttempt attempt = new WriteAttempt(current, SystemClock.elapsedRealtime());
            writing.set(attempt);
            try {
                current.output.writeInt(bytes.length);
                current.output.write(bytes);
                current.output.flush();
                return true;
            } catch (IOException error) {
                current.close();
                return false;
            } finally { writing.compareAndSet(attempt, null); }
        }
    }

    private void checkWriteDeadline() {
        Connection current = active;
        if (current != null && SystemClock.elapsedRealtime() - current.lastReadAt > 25000) current.close();
        WriteAttempt attempt = writing.get();
        if (attempt != null && SystemClock.elapsedRealtime() - attempt.startedAt >= WRITE_TIMEOUT_MS
                && writing.compareAndSet(attempt, null)) {
            // Close this captured generation only. Never read active here and close its successor.
            attempt.connection.close();
        }
    }

    private void deliver(Runnable callback) { main.post(() -> { if (running.get()) callback.run(); }); }
    private static String safeMessage(Exception e) { return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(); }
    private static Thread daemonThread(Runnable action, String name) { Thread t = new Thread(action, name); t.setDaemon(true); return t; }

    @Override public void close() {
        running.set(false);
        started.set(true);
        watchdog.shutdownNow();
        sender.interrupt();
        reader.interrupt();
        Connection current = active;
        if (current != null) current.close();
        main.removeCallbacksAndMessages(null);
    }

    private static final class Connection {
        final BackendChannel socket;
        final DataOutputStream output;
        volatile boolean ready;
        volatile long lastReadAt = SystemClock.elapsedRealtime();
        Connection(BackendChannel socket) { this.socket = socket; output = new DataOutputStream(socket.getOutputStream()); }
        void close() { socket.close(); }
    }
    private static final class WriteAttempt {
        final Connection connection;
        final long startedAt;
        WriteAttempt(Connection connection, long startedAt) { this.connection = connection; this.startedAt = startedAt; }
    }
}
