package io.stari.monitor.next.systemui;

import android.app.ActivityManager;
import android.app.KeyguardManager;
import android.content.ComponentName;
import android.content.Context;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.WindowManager;
import android.window.TaskFpsCallback;
import io.stari.monitor.next.protocol.Monitor;
import java.io.Closeable;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/** Framework task-tree presentation FPS. Binder queries and callback management stay off main. */
final class TaskFpsProbe implements Closeable {
    private static final long EXPIRY_MS = 5000;
    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final HandlerThread thread = new HandlerThread("Stari-TaskFPS");
    private final Consumer<Monitor.Sample> listener;
    private final PowerManager power;
    private final KeyguardManager keyguard;
    private final WindowManager windows;
    private Handler worker;
    private Object taskManager;
    private Method getTasks;
    private Method register;
    private Method unregister;
    private Object callback;
    private boolean requested;
    private boolean closed;
    private boolean initialized;
    private boolean available;
    private String unsupported = "系统 FPS API 尚未初始化";
    private int taskId = -1;
    private String target = "";
    private long generation;
    private long lastFrame;
    private long registeredAt;
    private long nextRegister;
    private long lastDelivery;
    private Monitor.Sample latest;
    private Monitor.Sample lastPublished;
    private final Runnable poll = new Runnable() {
        @Override public void run() {
            if (closed || !requested) return;
            try { inspectTask(); }
            catch (Throwable error) {
                release();
                publish(status(Monitor.Quality.UNAVAILABLE, "前台任务查询失败: " + reason(error)));
            }
            if (requested && !closed) worker.postDelayed(this, 1000);
        }
    };

    TaskFpsProbe(Context context, Consumer<Monitor.Sample> listener) {
        this.context = context;
        this.listener = listener;
        power = context.getSystemService(PowerManager.class);
        keyguard = context.getSystemService(KeyguardManager.class);
        windows = context.getSystemService(WindowManager.class);
        thread.start();
        worker = new Handler(thread.getLooper());
    }

    void setRequested(boolean active) {
        worker.post(() -> {
            if (closed || requested == active) return;
            requested = active;
            worker.removeCallbacks(poll);
            if (active) worker.post(poll);
            else { release(); publish(status(Monitor.Quality.UNAVAILABLE, "没有应用 FPS 订阅，回调已释放")); }
        });
    }

    private boolean initialize() {
        if (initialized) return available;
        initialized = true;
        try {
            Class<?> callbackType = Class.forName("android.window.TaskFpsCallback", false, context.getClassLoader());
            register = WindowManager.class.getMethod("registerTaskFpsCallback", int.class, Executor.class, callbackType);
            unregister = WindowManager.class.getMethod("unregisterTaskFpsCallback", callbackType);
            Class<?> manager = Class.forName("android.app.ActivityTaskManager");
            taskManager = manager.getMethod("getInstance").invoke(null);
            getTasks = manager.getMethod("getTasks", int.class);
            if (windows == null) throw new IllegalStateException("WindowManager 不可用");
            // Registration is authoritative: some vendor ROMs grant the permission via service policy.
            available = true;
        } catch (Throwable error) { unsupported = "系统任务 FPS API 不可用: " + reason(error); }
        return available;
    }

    private void inspectTask() throws Exception {
        if (!initialize()) { publish(status(Monitor.Quality.UNAVAILABLE, unsupported)); return; }
        if ((power != null && !power.isInteractive()) || (keyguard != null && keyguard.isKeyguardLocked())) {
            release();
            publish(status(Monitor.Quality.UNAVAILABLE, "熄屏或锁屏，应用 FPS 回调已释放"));
            return;
        }
        Object result = getTasks.invoke(taskManager, 1);
        if (!(result instanceof List) || ((List<?>) result).isEmpty()) {
            release(); publish(status(Monitor.Quality.UNAVAILABLE, "未找到前台任务")); return;
        }
        Object raw = ((List<?>) result).get(0);
        if (!(raw instanceof ActivityManager.RunningTaskInfo)) {
            release(); publish(status(Monitor.Quality.UNAVAILABLE, "ROM 返回了不支持的前台任务类型")); return;
        }
        ActivityManager.RunningTaskInfo task = (ActivityManager.RunningTaskInfo) raw;
        ComponentName top = task.topActivity;
        int id = task.taskId;
        if (id < 0 || top == null) {
            release(); publish(status(Monitor.Quality.UNAVAILABLE, "前台任务身份暂不可用")); return;
        }
        String packageName = top.getPackageName();
        if (id != taskId || !target.equals(packageName)) {
            release(); taskId = id; target = packageName;
            nextRegister = 0;
        }
        long now = SystemClock.elapsedRealtime();
        if (callback == null && now >= nextRegister) bind();
        if (callback == null) return;
        long age = now - (lastFrame == 0 ? registeredAt : lastFrame);
        if (age > EXPIRY_MS) {
            Monitor.Sample old = latest;
            releaseCallback();
            nextRegister = now + 5000;
            if (old != null) publish(old.toBuilder().setQuality(Monitor.Quality.STALE)
                    .setDetail("前台任务 " + target + " (#" + taskId + ") 回调超过5秒未更新；已注销并等待重试").build());
            else publish(status(Monitor.Quality.UNAVAILABLE, "前台任务 " + target + " (#" + taskId + ") 未返回 FPS；回调已注销"));
        }
    }

    private void bind() {
        final long token = ++generation;
        final int id = taskId;
        final String packageName = target;
        try {
            Object next = new Callback(fps -> accept(token, id, packageName, fps));
            callback = next;
            registeredAt = SystemClock.elapsedRealtime();
            lastFrame = 0;
            lastDelivery = 0;
            latest = null;
            register.invoke(windows, id, (Executor) action -> worker.post(action), next);
            publish(status(Monitor.Quality.WARMING_UP, "等待前台任务 " + target + " (#" + taskId + ") 的首个真实帧率回调"));
        } catch (Throwable error) {
            releaseCallback();
            nextRegister = SystemClock.elapsedRealtime() + 30000;
            Throwable cause = unwrap(error);
            if (cause instanceof SecurityException) {
                available = false;
                unsupported = "SystemUI 无 ACCESS_FPS_COUNTER 权限，无法读取应用 FPS";
            }
            publish(status(Monitor.Quality.UNAVAILABLE, available ? "应用 FPS 注册失败: " + reason(error) : unsupported));
        }
    }

    private void accept(long token, int id, String packageName, float fps) {
        if (closed || !requested || callback == null || generation != token || taskId != id || !target.equals(packageName)) return;
        if (!Float.isFinite(fps) || fps < 0 || fps > 1000) {
            publish(status(Monitor.Quality.ERROR, "系统返回了无效的应用 FPS"));
            return;
        }
        long now = SystemClock.elapsedRealtime();
        lastFrame = now;
        latest = Monitor.Sample.newBuilder().setMetricId("fps").setValue(fps).setUnit("fps")
                .setQuality(Monitor.Quality.VALID).setSource(source()).setBoottimeMs(now)
                .setDetail("前台任务 " + packageName + " (#" + id + ") 及其子 Surface 的呈现帧率；任务切换检测间隔1秒")
                .setText(packageName).build();
        // Framework usually delivers at 1 Hz. Bound vendor callbacks to at most 4 messages/s.
        if (now - lastDelivery >= 250) { lastDelivery = now; publish(latest); }
    }

    private Monitor.Sample status(Monitor.Quality quality, String detail) {
        return Monitor.Sample.newBuilder().setMetricId("fps").setUnit("fps").setQuality(quality)
                .setSource(source()).setDetail(detail).setBoottimeMs(SystemClock.elapsedRealtime()).setText(target).build();
    }

    private String source() { return taskId >= 0 && !target.isEmpty() ? "framework.task:" + taskId + ":" + target : "framework.task"; }

    private void publish(Monitor.Sample sample) {
        if (lastPublished != null && sample.getQuality() != Monitor.Quality.VALID
                && sample.getQuality() == lastPublished.getQuality() && sample.getSource().equals(lastPublished.getSource())
                && sample.getDetail().equals(lastPublished.getDetail())) return;
        lastPublished = sample;
        main.post(() -> listener.accept(sample));
    }

    private void releaseCallback() {
        generation++;
        Object current = callback;
        callback = null;
        if (current != null && unregister != null) {
            try { unregister.invoke(windows, current); }
            catch (Throwable error) {
                // Do not accumulate another registration when ownership of this one is uncertain.
                available = false;
                unsupported = "应用 FPS 注销失败，已停止重新注册: " + reason(error);
            }
        }
    }

    private void release() {
        releaseCallback();
        taskId = -1; target = ""; latest = null; lastFrame = 0;
    }

    private static Throwable unwrap(Throwable error) {
        return error instanceof InvocationTargetException && error.getCause() != null ? error.getCause() : error;
    }
    private static String reason(Throwable error) {
        Throwable cause = unwrap(error);
        return cause.getClass().getSimpleName() + (cause.getMessage() == null ? "" : ": " + cause.getMessage());
    }

    @Override public void close() {
        worker.post(() -> { closed = true; requested = false; worker.removeCallbacksAndMessages(null); release(); thread.quitSafely(); });
    }

    /** Resolved only after the real framework class has been found. Stub stays compile-only. */
    private static final class Callback extends TaskFpsCallback {
        private final Consumer<Float> sink;
        Callback(Consumer<Float> sink) { this.sink = sink; }
        @Override public void onFpsReported(float fps) { sink.accept(fps); }
    }
}
