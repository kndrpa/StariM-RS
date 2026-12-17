package io.stari.monitor.next.root

import android.content.Context
import android.os.Handler
import android.os.IBinder
import android.os.RemoteException
import android.os.SystemClock
import android.view.WindowManager
import android.window.TaskFpsCallback
import io.stari.monitor.next.diagnostics.DiagnosticLog
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.Executor

/** Owns the framework registration for the connected SystemUI host. */
internal class RootTaskFps(private val context: Context) {
    private val api by lazy { Framework(checkNotNull(context.getSystemService(WindowManager::class.java))) }
    private val callbackHandler = Handler(context.mainLooper)
    private val executor = Executor { callbackHandler.post(it) }
    private var current: Registration? = null

    @Synchronized
    fun start(taskId: Int, listener: ITaskFpsListener) {
        require(taskId >= 0) { "Invalid task ID" }
        stopCurrent()
        val registration = Registration(taskId, listener)
        try {
            registration.binder.linkToDeath(registration, 0)
        } catch (error: RemoteException) {
            throw IllegalStateException("SystemUI disconnected", error)
        }
        try {
            registration.callback = frameworkCall {
                api.start(taskId, executor, registration::deliver)
            }
        } catch (error: RuntimeException) {
            registration.binder.unlinkToDeath(registration, 0)
            throw error
        }
        current = registration
        registration.active = true
        DiagnosticLog.event("task-fps", "registered task=$taskId uid=${android.os.Process.myUid()}")
    }

    @Synchronized
    fun stop(listener: ITaskFpsListener) {
        if (current?.binder == listener.asBinder()) stopCurrent()
    }

    @Synchronized
    fun close() {
        stopCurrent()
    }

    private fun stopCurrent() {
        val registration = current ?: return
        current = null
        registration.active = false
        try {
            frameworkCall { api.stop(registration.callback) }
            DiagnosticLog.event("task-fps", "unregistered task=${registration.taskId}")
        } catch (error: RuntimeException) {
            DiagnosticLog.error("task-fps", "Framework unregister failed", error)
        } finally {
            registration.binder.unlinkToDeath(registration, 0)
        }
    }

    private inner class Registration(val taskId: Int, val listener: ITaskFpsListener) : IBinder.DeathRecipient {
        val binder: IBinder = listener.asBinder()
        lateinit var callback: Any
        @Volatile var active = false

        private var first = true

        fun deliver(fps: Float) {
            if (!active) return
            try {
                val stamp = SystemClock.elapsedRealtime()
                if (first) {
                    first = false
                    DiagnosticLog.event("task-fps", "framework first task=$taskId at=$stamp")
                }
                listener.onFps(fps, stamp)
            } catch (_: RemoteException) {
                // Binder death also releases the framework registration.
            }
        }

        override fun binderDied() = synchronized(this@RootTaskFps) {
            if (current === this) close()
        }
    }

    private class Framework(private val windows: WindowManager) {
        private val type = Class.forName("android.window.TaskFpsCallback")
        private val register = WindowManager::class.java.getMethod("registerTaskFpsCallback", Int::class.javaPrimitiveType, Executor::class.java, type)
        private val unregister = WindowManager::class.java.getMethod("unregisterTaskFpsCallback", type)

        fun start(taskId: Int, executor: Executor, deliver: (Float) -> Unit): Any =
            Callback(deliver).also { register.invoke(windows, taskId, executor, it) }

        fun stop(callback: Any) { unregister.invoke(windows, callback) }

        private class Callback(private val deliver: (Float) -> Unit) : TaskFpsCallback() {
            override fun onFpsReported(fps: Float) = deliver(fps)
        }
    }

    private inline fun <T> frameworkCall(action: () -> T): T = try {
        action()
    } catch (error: InvocationTargetException) {
        val cause = error.targetException
        if (cause is SecurityException) throw cause
        throw IllegalStateException(cause.toString(), cause)
    } catch (error: ReflectiveOperationException) {
        throw UnsupportedOperationException(error.toString(), error)
    } catch (error: LinkageError) {
        throw UnsupportedOperationException(error.toString(), error)
    }
}
