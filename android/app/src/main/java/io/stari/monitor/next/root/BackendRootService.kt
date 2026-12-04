package io.stari.monitor.next.root

import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import com.topjohnwu.superuser.ipc.RootService
import io.stari.monitor.next.BuildConfig
import io.stari.monitor.next.diagnostics.DiagnosticLog
import java.io.IOException
import java.io.PrintWriter
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

class BackendRootService : RootService() {
    private val initialized = CompletableFuture<Int>()
    private var ownerUid = -1
    private var systemUiUid = -1
    private lateinit var taskFps: RootTaskFps
    private val diagnostics = ThreadPoolExecutor(0, 1, 30, TimeUnit.SECONDS, ArrayBlockingQueue(1)) { task ->
        Thread(task, "Stari-RootDiagnostic").apply { isDaemon = true }
    }

    override fun onCreate() {
        ownerUid = applicationInfo.uid
        systemUiUid = SystemUiIdentity.resolve(this)
        taskFps = RootTaskFps(this)
        DiagnosticLog.event("root", "created uid=${Process.myUid()} owner_uid=$ownerUid build=${BuildConfig.VERSION_CODE}")
        Thread({
            try {
                RustBackend.load()
                val status = RustBackend.nativeInitialize()
                DiagnosticLog.event("root", "Rust initialization status=$status")
                initialized.complete(status)
            } catch (error: Throwable) {
                DiagnosticLog.error("root", "Rust initialization failed", error)
                initialized.completeExceptionally(error)
            }
        }, "Stari-Initialize").apply { isDaemon = true; start() }
    }

    private fun enforceCaller(caller: Int) {
        if (CallerPolicy.allowed(caller, ownerUid, systemUiUid)) return
        val detail = "Root caller denied uid=$caller owner_uid=$ownerUid systemui_uid=$systemUiUid"
        DiagnosticLog.event("identity", detail)
        throw SecurityException(detail)
    }

    private inline fun runAsRootForSystemUi(action: () -> Unit) {
        if (!CallerPolicy.isSystemUi(Binder.getCallingUid(), systemUiUid)) {
            throw SecurityException("Only SystemUI may control task FPS")
        }
        val identity = Binder.clearCallingIdentity()
        try { action() } finally { Binder.restoreCallingIdentity(identity) }
    }

    private val binder = object : IRootBackend.Stub() {
        override fun rootUid(): Int {
            enforceCaller(Binder.getCallingUid())
            return Process.myUid()
        }

        override fun buildNumber(): Int {
            enforceCaller(Binder.getCallingUid())
            return BuildConfig.VERSION_CODE
        }

        override fun startTaskFps(taskId: Int, listener: ITaskFpsListener) =
            runAsRootForSystemUi { taskFps.start(taskId, listener) }

        override fun stopTaskFps(listener: ITaskFpsListener) =
            runAsRootForSystemUi { taskFps.stop(listener) }

        override fun restartSystemUi(): Boolean {
            if (Binder.getCallingUid() != ownerUid) throw SecurityException("Only the app may restart SystemUI")
            try { return RootActions.restartSystemUi() }
            catch (error: IOException) { throw IllegalStateException(error.message, error) }
        }

        override fun diagnostics(output: ParcelFileDescriptor?) {
            streamDiagnostic(output) { owned, _ ->
                PrintWriter(ParcelFileDescriptor.AutoCloseOutputStream(owned).writer(Charsets.UTF_8)).use { stream ->
                    val status = try { if (initialized.isDone) initialized.join().toString() else "pending" }
                    catch (error: Exception) { error.toString() }
                    RootDiagnostics.collect(stream, owned.fd, status, ownerUid, systemUiUid)
                }
            }
        }

        override fun diagnosticTimeline(output: ParcelFileDescriptor?, detailed: Boolean, incidentAt: Long) {
            streamDiagnostic(output) { owned, user ->
                writeNative(owned) { fd -> RustBackend.nativeExportTimeline(fd, user, detailed, incidentAt) }
            }
        }

        override fun diagnosticFpsCapture(output: ParcelFileDescriptor?, startedBoottimeMs: Long) {
            streamDiagnostic(output) { owned, user ->
                writeNative(owned) { fd -> RustBackend.nativeExportFpsCapture(fd, user, startedBoottimeMs) }
            }
        }

        override fun openSession(stream: ParcelFileDescriptor?): Boolean {
            val caller = Binder.getCallingUid()
            try {
                stream.use { incoming ->
                    enforceCaller(caller)
                    if (incoming == null) throw IOException("Missing session FD")
                    val status = initialized.get(15, TimeUnit.SECONDS)
                    when (status) {
                        0 -> Unit
                        1 -> throw IOException("未获得 Root 权限")
                        3 -> throw IOException("无法访问后端配置目录")
                        4 -> throw IOException("StariM RS 后端仍在运行，请重启后再试")
                        else -> throw IOException("Root 后端初始化失败（$status）")
                    }
                    val systemUi = CallerPolicy.isSystemUi(caller, systemUiUid)
                    return withNativeFd(incoming) { fd -> RustBackend.nativeOpen(fd, caller, systemUi) }
                }
            } catch (error: Exception) {
                DiagnosticLog.error("root", "Session failed uid=$caller", error)
                throw IllegalStateException(error.message, error)
            }
        }
    }

    private fun streamDiagnostic(output: ParcelFileDescriptor?, write: (ParcelFileDescriptor, Int) -> Unit) {
        val caller = Binder.getCallingUid()
        try {
            output.use {
                if (!CallerPolicy.allowedDiagnostics(caller, ownerUid)) throw SecurityException("Diagnostics caller not allowed")
                if (it == null) throw IOException("Missing diagnostic FD")
                val user = CallerPolicy.userId(if (caller == 0) ownerUid else caller)
                val owned = ParcelFileDescriptor.dup(it.fileDescriptor)
                try {
                    diagnostics.execute {
                        try {
                            owned.use { write(it, user) }
                        } catch (error: Exception) {
                            DiagnosticLog.error("root", "Diagnostic stream failed", error)
                        } catch (error: LinkageError) {
                            DiagnosticLog.error("root", "Diagnostic stream failed", error)
                        }
                    }
                } catch (error: RuntimeException) {
                    try { owned.close() } catch (closeError: IOException) { error.addSuppressed(closeError) }
                    throw error
                }
            }
        } catch (error: IOException) {
            throw IllegalStateException("Cannot open a diagnostic stream", error)
        }
    }

    private inline fun writeNative(owned: ParcelFileDescriptor, write: (Int) -> Boolean) {
        RustBackend.load()
        if (!withNativeFd(owned, write)) throw IOException("Rust diagnostic export failed")
    }

    private inline fun <T> withNativeFd(owned: ParcelFileDescriptor, useFd: (Int) -> T): T {
        val fd = owned.detachFd()
        try { return useFd(fd) }
        catch (error: UnsatisfiedLinkError) {
            try { ParcelFileDescriptor.adoptFd(fd).close() } catch (closeError: IOException) {
                error.addSuppressed(closeError)
            }
            throw error
        }
    }

    override fun onBind(intent: Intent): IBinder = binder

    override fun onDestroy() {
        taskFps.close()
        super.onDestroy()
    }
}
