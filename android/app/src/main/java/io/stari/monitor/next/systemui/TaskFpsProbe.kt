package io.stari.monitor.next.systemui

import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.PowerManager
import android.os.RemoteException
import android.os.SystemClock
import android.view.Display
import io.stari.monitor.next.diagnostics.DiagnosticLog
import io.stari.monitor.next.protocol.Monitor
import io.stari.monitor.next.root.IRootBackend
import io.stari.monitor.next.root.ITaskFpsListener
import java.io.Closeable
import java.util.function.Consumer

/** Reads framework state on one worker and sends immutable readings to the main thread. */
internal class TaskFpsProbe(context: Context, private val listener: Consumer<Reading>) : Closeable {
    data class Reading(
        val normal: Monitor.Sample?,
        val foreground: Monitor.ForegroundTask,
        val captureTask: Monitor.Sample?,
        val captureScreen: Monitor.Sample?,
    )

    private data class Request(
        val active: Boolean,
        val foregroundOnly: Boolean,
        val screen: Boolean,
        val captureDeadline: Long,
        val displayId: Int,
        val backend: IRootBackend?,
    ) {
        val capture get() = captureDeadline != 0L && SystemClock.elapsedRealtime() < captureDeadline
        val needsTask get() = capture || (active && !screen)
        val needsCallback get() = backend != null && (capture || (active && !screen && !foregroundOnly))
        val needsScreen get() = capture || (active && screen)
    }

    private data class Foreground(
        val taskId: Int,
        val activity: ComponentName,
        val displayId: Int?,
    ) {
        val packageName get() = activity.packageName
    }

    private val main = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("Stari-TaskFPS").apply { start() }
    private val worker = Handler(thread.looper)
    private val framework = TaskFpsFramework()
    private val power = context.getSystemService(PowerManager::class.java)
    private val keyguard = context.getSystemService(KeyguardManager::class.java)
    private val screen = ScreenFpsProbe(context.getSystemService(DisplayManager::class.java))

    // Main thread writes desired state. Worker-created reports are delivered only while it still matches.
    @Volatile
    private var desired = Request(false, false, false, 0L, Display.DEFAULT_DISPLAY, null)
    @Volatile
    private var rootPanel: Monitor.Sample? = null
    @Volatile
    private var closed = false

    // Worker-owned state.
    private var request = desired
    private var foreground: Foreground? = null
    private var foregroundGeneration = 0L
    private var foregroundCheckedAt = 0L
    private var callback: ITaskFpsListener? = null
    private var callbackGeneration = 0L
    private var callbackRegisteredAt = 0L
    private var retries = 0
    private var nextRegistration = 0L
    private var callbackUnsupported: String? = null
    private var taskReading: Monitor.Sample? = null
    private var screenReading: Monitor.Sample? = null
    private var lastCallbackAt = 0L
    private var lastDelivery = 0L

    private val poll = object : Runnable {
        override fun run() {
            if (closed || request !== desired) return
            if (!request.needsCallback && callback != null) {
                releaseCallback()
                taskReading = null
                nextRegistration = 0
                retries = 0
            }
            val interactive = power?.isInteractive != false
            if (request.needsTask) inspectTask(interactive)
            else if (foreground != null || taskReading != null) clearTask()
            if (request.needsScreen) {
                val now = SystemClock.elapsedRealtime()
                val rootHasPanel = rootPanel?.let { now - it.boottimeMs in 0..3000 } ?: false
                screenReading = screen.inspect(interactive, request.displayId, request.capture, rootHasPanel)
            } else if (screenReading != null) {
                screen.stop()
                screenReading = null
            }
            publish()
            if (!closed && request === desired && (request.needsTask || request.needsScreen)) {
                worker.postDelayed(this, if (request.active && request.screen) SCREEN_POLL_MS else POLL_MS)
            }
        }
    }

    fun setRequested(active: Boolean, foregroundOnly: Boolean, screen: Boolean, captureDeadline: Long,
                     displayId: Int, backend: IRootBackend?) {
        val next = Request(active, foregroundOnly, screen, captureDeadline, displayId, backend)
        if (closed || next == desired) return
        desired = next
        worker.post {
            if (closed || desired !== next) return@post
            val backendChanged = request.backend !== next.backend
            if (backendChanged) callbackUnsupported = null
            if (backendChanged || request.displayId != next.displayId || !next.needsTask) clearTask()
            else if (!next.needsCallback) {
                releaseCallback()
                taskReading = null
                nextRegistration = 0
                retries = 0
            }
            if (request.displayId != next.displayId || !next.needsScreen) {
                this.screen.stop()
                screenReading = null
            }
            request = next
            worker.removeCallbacks(poll)
            if (next.needsTask || next.needsScreen) worker.post(poll)
            else publish()
        }
    }

    fun updateRootPanel(sample: Monitor.Sample?) {
        rootPanel = sample?.takeIf(ScreenFpsProbe::isRootPanelReading)
    }

    private fun inspectTask(interactive: Boolean) {
        if (!interactive || keyguard?.isKeyguardLocked == true) {
            clearTask()
            taskReading = taskStatus(Monitor.Quality.UNAVAILABLE, "熄屏或锁屏，应用帧率探测暂停")
            return
        }
        val candidate = try {
            framework.foreground(request.displayId)
        } catch (error: ReflectiveOperationException) {
            clearTask()
            taskReading = taskStatus(Monitor.Quality.ERROR, "前台任务查询失败，" + describe(error))
            return
        } catch (error: RuntimeException) {
            clearTask()
            taskReading = taskStatus(Monitor.Quality.ERROR, "前台任务查询失败，" + describe(error))
            return
        }
        val activity = candidate?.info?.let { it.topActivity ?: it.baseActivity }
        val taskId = candidate?.info?.taskId
        if (activity == null || taskId == null || taskId < 0) {
            clearTask()
            taskReading = taskStatus(Monitor.Quality.UNAVAILABLE, "当前显示器未找到可用的前台任务")
            return
        }

        val current = Foreground(taskId, activity, candidate.displayId)
        val previous = foreground
        if (previous != current) {
            if (previous == null || previous.taskId != current.taskId || previous.displayId != current.displayId ||
                previous.packageName != current.packageName
            ) clearTask()
            foreground = current
            foregroundGeneration++
        }
        val now = SystemClock.elapsedRealtime()
        foregroundCheckedAt = now
        if (!request.needsCallback) {
            taskReading = taskStatus(Monitor.Quality.WARMING_UP, "已识别前台任务，等待读取选定来源")
            return
        }
        callbackUnsupported?.let {
            taskReading = taskStatus(Monitor.Quality.UNAVAILABLE, it)
            return
        }
        if (callback == null && now >= nextRegistration) bind(current)
        if (callback == null) return

        val reading = taskReading ?: return
        // Keep the listener alive between attempts. A valid 0 FPS is still a callback.
        val silence = now - maxOf(callbackRegisteredAt, lastCallbackAt)
        if (retries < RETRY_MS.size && silence >= RETRY_MS[retries]) {
            val attempt = ++retries
            DiagnosticLog.event("task-fps", "retry=$attempt task=$taskId silenceMs=$silence lastCallback=$lastCallbackAt")
            releaseCallback()
            bind(current)
            return
        }
        if (reading.quality == Monitor.Quality.WARMING_UP && now - callbackRegisteredAt > CALLBACK_EXPIRY_MS) {
            taskReading = taskStatus(Monitor.Quality.UNAVAILABLE, "前台任务仍在，暂未收到系统帧率回调")
        } else if (reading.quality == Monitor.Quality.VALID && now - reading.boottimeMs > CALLBACK_EXPIRY_MS) {
            taskReading = reading.toBuilder().setQuality(Monitor.Quality.STALE)
                .setDetail("前台任务仍在，系统帧率回调超过 5 秒未更新").build()
        }
    }

    private fun bind(target: Foreground) {
        val backend = checkNotNull(request.backend)
        val generation = ++callbackGeneration
        val listener = object : ITaskFpsListener.Stub() {
            override fun onFps(fps: Float, boottimeMs: Long) {
                worker.post { accept(generation, fps, boottimeMs) }
            }
        }
        try {
            backend.startTaskFps(target.taskId, listener)
            callback = listener
            callbackRegisteredAt = SystemClock.elapsedRealtime()
            lastCallbackAt = 0
            lastDelivery = 0
            val detail = if (retries == 0) "等待前台任务的首个系统帧率回调"
                else "已重新注册第 ${retries} 次，等待系统帧率回调"
            taskReading = taskStatus(Monitor.Quality.WARMING_UP, detail)
        } catch (error: RemoteException) {
            registerFailed(error)
        } catch (error: RuntimeException) {
            registerFailed(error)
        }
    }

    private fun registerFailed(error: Throwable) {
        nextRegistration = SystemClock.elapsedRealtime() + 30000
        callbackUnsupported = when (error) {
            is SecurityException -> "Root 后端未获系统任务帧率回调权限"
            is UnsupportedOperationException -> "系统任务帧率接口不可用，" + describe(error)
            else -> callbackUnsupported
        }
        taskReading = taskStatus(Monitor.Quality.UNAVAILABLE, callbackUnsupported ?: "系统任务帧率注册失败，" + describe(error))
    }

    private fun accept(generation: Long, fps: Float, boottimeMs: Long) {
        if (closed || desired !== request || !request.needsCallback || callback == null || callbackGeneration != generation) return
        val target = foreground ?: return
        val now = SystemClock.elapsedRealtime()
        val previous = lastCallbackAt
        if (boottimeMs < previous || boottimeMs > now || now - boottimeMs > CALLBACK_EXPIRY_MS) return
        taskReading = if (fps.isFinite() && fps in 0f..1000f) {
            if (previous == 0L) {
                DiagnosticLog.event("task-fps", "first task=${target.taskId} retry=$retries deliveryMs=${now - boottimeMs}")
            }
            retries = 0
            lastCallbackAt = boottimeMs
            taskStatus(Monitor.Quality.VALID, "Root 后端接收的前台任务帧率回调", fps.toDouble(), boottimeMs).let { sample ->
                if (!request.capture) sample else sample.toBuilder()
                    .setFpsEvidence(
                        Monitor.FpsEvidence.newBuilder()
                            .setObservedId("task=" + target.taskId + " display=" + target.displayId + " callback=" + generation)
                            .setRaw("fps=" + fps + ", previousCallbackAt=" + previous + ", receivedAt=" + boottimeMs),
                    ).build()
            }
        } else {
            taskStatus(Monitor.Quality.ERROR, "系统返回了无效的应用帧率", stamp = now)
        }
        if (now - lastDelivery >= 250) {
            lastDelivery = now
            publish()
        }
    }

    private fun taskStatus(
        quality: Monitor.Quality,
        detail: String,
        value: Double = 0.0,
        stamp: Long = SystemClock.elapsedRealtime(),
        foregroundOnly: Boolean = !request.needsCallback,
    ): Monitor.Sample {
        val target = foreground
        val kind = if (foregroundOnly) "framework.foreground" else "framework.task"
        val source = if (target == null) kind else kind + ":" + target.taskId + ":" + target.packageName
        return Monitor.Sample.newBuilder().setMetricId("fps").setUnit("fps").setValue(value)
            .setQuality(quality).setSource(source).setBoottimeMs(stamp).setDetail(detail)
            .setText(target?.packageName.orEmpty()).build()
    }

    private fun publish() {
        val snapshot = request
        val identity = foreground?.let { target ->
            val activity = target.activity.flattenToShortString()
            Monitor.ForegroundTask.newBuilder().setTaskId(target.taskId)
                .setPackageName(target.packageName)
                .setBoottimeMs(foregroundCheckedAt)
                .setTransitionGeneration(foregroundGeneration)
                .also { builder ->
                    target.displayId?.let(builder::setDisplayId)
                    if (activity.encodeToByteArray().size <= 320) builder.setActivity(activity)
                }.build()
        } ?: Monitor.ForegroundTask.getDefaultInstance()
        val capturing = snapshot.capture
        val normal = if (!snapshot.active) null else when {
            snapshot.screen -> screenReading
            snapshot.foregroundOnly && foreground != null ->
                taskStatus(Monitor.Quality.WARMING_UP, "已识别前台任务，等待读取选定来源", foregroundOnly = true)
            else -> taskReading
        }
        val reading = Reading(
            normal?.takeIf { !it.hasFpsEvidence() } ?: normal?.toBuilder()?.clearFpsEvidence()?.build(),
            identity,
            taskReading.takeIf { capturing },
            screenReading.takeIf { capturing },
        )
        main.post { if (!closed && desired === snapshot) listener.accept(reading) }
    }

    private fun releaseCallback() {
        callbackGeneration++
        val current = callback
        callback = null
        if (current == null) return
        try {
            checkNotNull(request.backend).stopTaskFps(current)
        } catch (_: RemoteException) {
            // The backend connection is recovered by DaemonConnection.
        } catch (error: RuntimeException) {
            DiagnosticLog.error("task-fps", "Root 后端注销系统任务帧率失败", error)
        }
    }

    private fun clearTask() {
        releaseCallback()
        foreground = null
        foregroundCheckedAt = 0
        taskReading = null
        nextRegistration = 0
        retries = 0
    }

    override fun close() {
        if (closed) return
        closed = true
        main.removeCallbacksAndMessages(null)
        worker.post {
            worker.removeCallbacks(poll)
            try {
                screen.stop()
                clearTask()
            } finally {
                thread.quitSafely()
            }
        }
    }

    fun awaitStopped(deadline: Long): Boolean {
        val remaining = deadline - SystemClock.elapsedRealtime()
        if (remaining > 0) thread.join(remaining)
        return !thread.isAlive
    }

    companion object {
        private const val POLL_MS = 1000L
        private const val SCREEN_POLL_MS = 500L
        private val RETRY_MS = longArrayOf(6_000, 15_000, 30_000)
        private const val CALLBACK_EXPIRY_MS = 5000L

        private fun describe(error: Throwable): String {
            val cause = TaskFpsFramework.cause(error)
            return (cause.javaClass.simpleName + " " + cause.message.orEmpty()).trim().take(180)
        }
    }
}
