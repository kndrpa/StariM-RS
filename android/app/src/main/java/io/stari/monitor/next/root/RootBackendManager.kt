package io.stari.monitor.next.root

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import com.topjohnwu.superuser.Shell
import com.topjohnwu.superuser.ipc.RootService
import io.stari.monitor.next.diagnostics.DiagnosticLog
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** The App owns this binding; the Root daemon can outlive the App process. */
object RootBackendManager {
    private const val TIMEOUT_MS = 30_000L
    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()
    private var current: Attempt? = null
    internal class AuthorizationDenied : IOException("未获得 Root 权限，请在 Root 管理器中授权后重试")

    private class Attempt(val app: Context) {
        val result = CompletableFuture<IRootBackend>()
        // Callback ownership changes only on main; blocking callers read only result.
        var connection: ServiceConnection? = null
        var binder: IBinder? = null
        var death: IBinder.DeathRecipient? = null
        val timeout = Runnable {
            if (waiting(this)) fail(this, IOException("Root 授权或启动超时，请重试"))
        }
    }

    @JvmStatic
    fun connectedForDiagnostics(): IRootBackend? = synchronized(lock) {
        val result = current?.result ?: return@synchronized null
        if (!result.isDone || result.isCompletedExceptionally) return@synchronized null
        result.getNow(null)?.takeIf { it.asBinder().isBinderAlive }
    }

    @JvmStatic
    @Throws(IOException::class)
    fun connect(context: Context, interactive: Boolean): IRootBackend {
        if (Looper.myLooper() == Looper.getMainLooper()) throw IOException("Root 连接必须在后台执行")
        val app = context.applicationContext
        if (!interactive && !wasAuthorized(app)) throw IOException("请先打开 App 完成 Root 授权")
        val attempt = request(app)
        return try {
            attempt.result.get(TIMEOUT_MS, TimeUnit.MILLISECONDS)
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IOException("Root 连接等待已中断", error)
        } catch (error: TimeoutException) {
            main.post(attempt.timeout)
            throw IOException("Root 授权或启动超时，请重试", error)
        } catch (error: ExecutionException) {
            val cause = error.cause ?: error
            throw (cause as? IOException ?: IOException(cause.message ?: "Root 启动失败", cause))
        }
    }

    @JvmStatic
    fun restore(context: Context) {
        val app = context.applicationContext
        if (wasAuthorized(app)) request(app)
    }

    @JvmStatic
    fun retry() {
        DiagnosticLog.event("root-client", "explicit retry")
        val previous = synchronized(lock) {
            current.also { current = null }
        }
        if (previous != null) {
            previous.result.completeExceptionally(IOException("正在重新连接"))
            main.post { release(previous) }
        }
        Shell.getCachedShell()?.takeUnless { it.isRoot }?.let { runCatching { it.close() } }
    }

    private fun wasAuthorized(app: Context): Boolean = app.getSharedPreferences("root", 0).getBoolean("enabled", false)

    private fun request(app: Context): Attempt = synchronized(lock) {
        current ?: Attempt(app).also {
            current = it
            main.post { begin(it) }
        }
    }

    private fun waiting(attempt: Attempt): Boolean = synchronized(lock) {
        current === attempt && !attempt.result.isDone
    }

    private fun begin(attempt: Attempt) {
        if (!waiting(attempt)) return
        DiagnosticLog.event("root-client", "authorization requested")
        main.postDelayed(attempt.timeout, TIMEOUT_MS)
        try {
            Shell.getShell { shell ->
                main.post {
                    if (!waiting(attempt)) return@post
                    if (shell.isRoot) bind(attempt)
                    else fail(attempt, AuthorizationDenied())
                }
            }
        } catch (error: RuntimeException) {
            fail(attempt, error)
        }
    }

    private fun bind(attempt: Attempt) {
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                if (!waiting(attempt)) return
                val recipient = IBinder.DeathRecipient { main.post { disconnected(attempt) } }
                try {
                    service.linkToDeath(recipient, 0)
                    attempt.binder = service
                    attempt.death = recipient
                    val accepted = synchronized(lock) {
                        current === attempt && attempt.result.complete(IRootBackend.Stub.asInterface(service))
                    }
                    if (!accepted) {
                        release(attempt)
                        return
                    }
                    main.removeCallbacks(attempt.timeout)
                    attempt.app.getSharedPreferences("root", 0).edit().putBoolean("enabled", true).apply()
                    DiagnosticLog.event("root-client", "Root Binder connected")
                } catch (error: Exception) {
                    fail(attempt, error)
                }
            }

            override fun onServiceDisconnected(name: ComponentName) = disconnected(attempt)
            override fun onBindingDied(name: ComponentName) = disconnected(attempt)
            override fun onNullBinding(name: ComponentName) = fail(attempt, IOException("Root 服务未返回连接"))
        }
        attempt.connection = connection
        DiagnosticLog.event("root-client", "binding Root service")
        try {
            val intent = Intent(attempt.app, BackendRootService::class.java).addCategory(RootService.CATEGORY_DAEMON_MODE)
            RootService.bind(intent, connection)
        } catch (error: RuntimeException) {
            fail(attempt, error)
        }
    }

    private fun disconnected(attempt: Attempt) {
        synchronized(lock) {
            if (current === attempt) current = null
        }
        fail(attempt, IOException("Root 服务已断开"))
        DiagnosticLog.event("root-client", "Root Binder disconnected")
    }

    private fun fail(attempt: Attempt, error: Exception) {
        if (error !is AuthorizationDenied) synchronized(lock) {
            if (current === attempt) current = null
        }
        if (attempt.result.completeExceptionally(error)) {
            DiagnosticLog.error("root-client", "Root connection failed", error)
        }
        release(attempt)
    }

    private fun release(attempt: Attempt) {
        main.removeCallbacks(attempt.timeout)
        val binder = attempt.binder
        val recipient = attempt.death
        attempt.binder = null
        attempt.death = null
        if (binder != null && recipient != null) runCatching { binder.unlinkToDeath(recipient, 0) }
        val connection = attempt.connection
        attempt.connection = null
        if (connection != null) runCatching { RootService.unbind(connection) }
    }
}
