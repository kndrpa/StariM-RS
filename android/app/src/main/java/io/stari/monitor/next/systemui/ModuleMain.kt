package io.stari.monitor.next.systemui

import android.app.Application
import android.app.Instrumentation
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.View
import io.github.libxposed.api.XposedInterface.HookHandle
import io.github.libxposed.api.XposedInterface.Hooker
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.HotReloadedParam
import io.github.libxposed.api.XposedModuleInterface.HotReloadingParam
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam
import io.stari.monitor.next.BuildConfig
import io.stari.monitor.next.diagnostics.DiagnosticLog
import java.lang.reflect.Executable
import java.lang.reflect.Method
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.function.IntConsumer

/** libxposed entry and handoff between successive SystemUI module generations. */
class ModuleMain : XposedModule() {
    @Volatile private var main: Handler? = null
    private val hooksInstalled = AtomicBoolean()
    private val applicationHooksInstalled = AtomicBoolean()
    @Volatile private var mainProcess = false
    @Volatile private var retired = false
    private var reloadToken = ""
    private var hostContext: Context? = null
    private var controller: HostController? = null
    @Volatile private var tint: TintBridge? = null
    @Volatile private var panels: PanelBridge? = null
    private val latestStatusBar = AtomicReference<View>()
    private val previousHooks = mutableMapOf<Executable, HookHandle>()

    override fun onModuleLoaded(param: ModuleLoadedParam) {
        mainProcess = param.processName == ReloadContract.PROCESS
        DiagnosticLog.event(
            "xposed-entry",
            "module loaded process=${param.processName} uid=${Process.myUid()} build=${BuildConfig.VERSION_CODE}" +
                " framework=$frameworkName $frameworkVersion",
        )
        if (mainProcess) prepareApplication()
    }

    override fun onPackageLoaded(param: PackageLoadedParam) {
        if (!mainProcess || retired || param.packageName != ReloadContract.PROCESS) return
        DiagnosticLog.event("xposed-entry", "package loaded")
        prepareApplication()
    }

    override fun onPackageReady(param: PackageReadyParam) {
        if (!mainProcess || retired || param.packageName != ReloadContract.PROCESS) return
        DiagnosticLog.event("xposed-entry", "package ready")
        val handler = prepareApplication()
        if (handler == null) {
            Log.w(TAG, "Main looper is not available at package-ready")
            return
        }
        if (hooksInstalled.compareAndSet(false, true)) installSystemUiHooks(handler, param.classLoader, null)
    }

    @Synchronized
    private fun prepareApplication(): Handler? {
        val handler = main ?: (Looper.getMainLooper() ?: return null).let { Handler(it).also { main = it } }
        if (applicationHooksInstalled.compareAndSet(false, true)) {
            installApplicationHooks(handler)
            handler.post { pollApplication(handler, 0) }
        }
        return handler
    }

    private fun installSystemUiHooks(handler: Handler, loader: ClassLoader, previousTint: Int?, previousPanels: Array<*>? = null) {
        val bridge = TintBridge(loader, previousTint)
        tint = bridge
        bridge.install(::installHook)
        val panelBridge = PanelBridge(handler, ::installHook) { !retired }
        panels = panelBridge
        panelBridge.install(loader, previousPanels)
        handler.post {
            if (!retired) controller?.let {
                bridge.setListener(IntConsumer(it::setTint))
                panelBridge.setListener(it::setPanel)
            }
        }
        installStatusBarViewHooks(handler, loader)
        for (name in statusBarFragments) {
            try {
                val type = Class.forName(name, false, loader)
                val method = type.getDeclaredMethod("onViewCreated", View::class.java, Bundle::class.java)
                installHook(method, "status-fragment") { chain ->
                    val result = chain.proceed()
                    postStatusBar(handler, chain.getArg(0) as? View)
                    result
                }
                break
            } catch (_: ReflectiveOperationException) {
                // Overlay attachment does not require a status bar fragment.
            } catch (error: Throwable) {
                Log.w(TAG, "Status bar adapter unavailable", error)
            }
        }
    }

    @Synchronized
    private fun installHook(method: Method, id: String, hooker: Hooker) {
        val previous = previousHooks[method]
        if (previous == null) hook(method).setId(id).intercept(hooker)
        else {
            previous.replaceHook(hooker)
            previousHooks.remove(method)
        }
    }

    private fun postStatusBar(handler: Handler, view: View?) {
        if (view == null) return
        latestStatusBar.set(view)
        if (retired) return
        handler.post {
            if (retired) return@post
            initialize(view.context)
            controller?.setStatusBarRoot(view)
        }
    }

    private fun installStatusBarViewHooks(handler: Handler, loader: ClassLoader) {
        for (name in statusBarViews) {
            try {
                val type = Class.forName(name, false, loader)
                for (callback in listOf("onAttachedToWindow", "onFinishInflate")) {
                    try {
                        val method = type.getDeclaredMethod(callback)
                        installHook(method, "status-view") { chain ->
                            val result = chain.proceed()
                            postStatusBar(handler, chain.thisObject as? View)
                            result
                        }
                    } catch (_: NoSuchMethodException) {}
                }
            } catch (_: ClassNotFoundException) {
            } catch (error: Throwable) {
                Log.w(TAG, "PhoneStatusBarView adapter unavailable", error)
            }
        }
    }

    private fun installApplicationHooks(handler: Handler) {
        try {
            val method = Application::class.java.getDeclaredMethod("attach", Context::class.java)
            installHook(method, "application-attach") { chain ->
                val result = chain.proceed()
                val app = chain.thisObject as Application
                if (!retired) handler.post { initialize(app) }
                result
            }
        } catch (error: Throwable) {
            Log.w(TAG, "Application attach fallback unavailable", error)
        }
        try {
            val method = Instrumentation::class.java.getDeclaredMethod("callApplicationOnCreate", Application::class.java)
            installHook(method, "application-create") { chain ->
                val result = chain.proceed()
                val app = chain.getArg(0) as Application
                if (!retired) handler.post { initialize(app) }
                result
            }
        } catch (error: Throwable) {
            Log.w(TAG, "Instrumentation fallback unavailable", error)
        }
    }

    private fun pollApplication(handler: Handler, attempt: Int) {
        if (retired || controller != null || attempt >= 20) return
        try { currentApplication()?.let(::initialize) } catch (_: Throwable) {}
        if (controller == null) handler.postDelayed({ pollApplication(handler, attempt + 1) }, 500)
    }

    private fun currentApplication(): Application? =
        Class.forName("android.app.ActivityThread").getDeclaredMethod("currentApplication").invoke(null) as? Application

    private data class Handoff(val context: Context, val tint: Int?, val previous: HostController?, val panels: Array<Any?>?)

    override fun onHotReloading(param: HotReloadingParam): Boolean {
        val handler = main ?: return false
        if (!mainProcess || retired || param.extras?.getString(ReloadContract.TOKEN).isNullOrEmpty()) return false
        val deadline = SystemClock.elapsedRealtime() + 4000
        val lastHostRoot = AtomicReference<View>()
        val retire = FutureTask {
            val context = checkNotNull(hostContext ?: currentApplication()) { "SystemUI application is unavailable" }
            val old = controller
            if (old != null) {
                lastHostRoot.set(old.getReloadStatusBarRoot())
                check(old.detachForReload()) { "The old SystemUI monitor is still attached" }
            }
            retired = true
            handler.removeCallbacksAndMessages(null)
            val oldTint = tint?.retire()
            panels?.stopDispatch()
            try { old?.close() } finally { controller = null }
            Handoff(context, oldTint, old, panels?.snapshot())
        }
        if (Looper.myLooper() == handler.looper) retire.run()
        else if (!handler.post(retire)) return false

        var accepted = false
        try {
            val state = retire.get((deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0), TimeUnit.MILLISECONDS)
            check(state.previous?.awaitStopped(deadline) != false) { "SystemUI monitor cleanup timed out" }
            // Objects here must be readable by the old and new module class loaders.
            param.setSavedInstanceState(arrayOf(state.context, latestStatusBar, state.tint, lastHostRoot.get(), state.panels))
            accepted = true
            return true
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IllegalStateException("SystemUI monitor cleanup interrupted", error)
        } catch (error: Exception) {
            throw IllegalStateException("SystemUI monitor cleanup failed", error)
        } finally {
            retire.cancel(false)
            handler.removeCallbacks(retire)
            if (!accepted) handler.post {
                if (!retired) return@post
                retired = false
                val app = hostContext
                if (app == null) pollApplication(handler, 0) else initialize(app)
                restoreStatusBar(latestStatusBar.get(), lastHostRoot.get())
            }
        }
    }

    override fun onHotReloaded(param: HotReloadedParam) {
        val state = param.savedInstanceState as? Array<*>
        val app = state?.getOrNull(0) as? Context
        val previousRoot = state?.getOrNull(1) as? AtomicReference<*>
        check(param.processName == ReloadContract.PROCESS && state != null && state.size >= 4 && app != null && previousRoot != null) {
            "SystemUI handoff state is unavailable"
        }
        reloadToken = param.extras?.getString(ReloadContract.TOKEN, "").orEmpty()
        mainProcess = true
        val handler = Handler(Looper.getMainLooper())
        main = handler
        applicationHooksInstalled.set(true)
        hooksInstalled.set(true)
        for (handle in param.oldHookHandles) previousHooks[handle.executable] = handle
        try {
            installSystemUiHooks(handler, app.classLoader, state[2] as? Int, state.getOrNull(4) as? Array<*>)
        } finally {
            synchronized(this) {
                for (handle in previousHooks.values) handle.unhook()
                previousHooks.clear()
            }
        }
        handler.post {
            initialize(app)
            restoreStatusBar(previousRoot.get() as? View, state[3] as? View)
        }
        DiagnosticLog.event("xposed-entry", "module reloaded build=${BuildConfig.VERSION_CODE}")
    }

    private fun restoreStatusBar(latest: View?, lastHostRoot: View?) {
        val host = controller ?: return
        val current = host.getReloadStatusBarRoot()
        if (current?.isAttachedToWindow == true) return
        val candidate = current ?: latest
        val root = when {
            candidate?.isAttachedToWindow == true -> candidate
            lastHostRoot?.isAttachedToWindow == true -> lastHostRoot
            else -> candidate ?: lastHostRoot
        } ?: return
        latestStatusBar.compareAndSet(null, root)
        host.setStatusBarRoot(root)
    }

    private fun initialize(source: Context) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main?.post { initialize(source) }
            return
        }
        if (retired || controller != null) return
        try {
            val app = source.applicationContext ?: source
            hostContext = app
            val host = HostController(app, reloadToken)
            controller = host
            tint?.setListener(IntConsumer(host::setTint))
            panels?.setListener(host::setPanel)
            host.start()
            DiagnosticLog.event("xposed-entry", "host started context=${source.packageName}")
        } catch (error: Throwable) {
            tint?.setListener(null)
            panels?.setListener(null)
            controller?.close()
            controller = null
            Log.e(TAG, "Host initialization failed", error)
        }
    }

    private companion object {
        const val TAG = "StariNext"
        val statusBarFragments = listOf(
            "com.android.systemui.statusbar.phone.fragment.CollapsedStatusBarFragment",
            "com.android.systemui.statusbar.phone.CollapsedStatusBarFragment",
        )
        val statusBarViews = listOf(
            "com.android.systemui.statusbar.phone.PhoneStatusBarView",
            "com.android.systemui.statusbar.phone.ui.view.PhoneStatusBarView",
        )
    }
}
