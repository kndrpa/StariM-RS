package io.stari.monitor.next.systemui

import android.content.Context
import android.app.KeyguardManager
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewTreeObserver
import io.stari.monitor.next.diagnostics.DiagnosticLog
import io.stari.monitor.next.protocol.Monitor.PanelScene
import java.lang.reflect.Field
import java.lang.reflect.Method

internal fun activePanelScene(shadeOpen: Boolean, quickSettingsOpen: Boolean, controlOpen: Boolean,
    keyguardShowing: Boolean): PanelScene = when {
    controlOpen -> PanelScene.CONTROLS
    keyguardShowing && !quickSettingsOpen -> PanelScene.NORMAL
    shadeOpen -> if (quickSettingsOpen) PanelScene.CONTROLS else PanelScene.NOTIFICATIONS
    else -> PanelScene.NORMAL
}

/** Translates SystemUI's shade and control center callbacks to one active panel. */
internal class PanelBridge(
    private val main: Handler,
    private val hook: TintBridge.HookInstaller,
    private val isActive: () -> Boolean,
) {
    private var listener: ((PanelScene, View?) -> Unit)? = null
    private var shadeRoot: View? = null
    private var shadeOpen = false
    private var quickSettingsOpen = false
    private var controlRoot: View? = null
    private var keyguardShowing: Boolean? = null
    private var controlCandidate: View? = null
    private var controlObserver: ViewTreeObserver? = null
    private val controlVisibility = ViewTreeObserver.OnGlobalLayoutListener {
        controlCandidate?.let(::updateControlVisibility)
    }
    private val controlAttachment = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) {
            removeControlVisibilityListener()
            controlObserver = view.viewTreeObserver.also { it.addOnGlobalLayoutListener(controlVisibility) }
            updateControlVisibility(view)
        }

        override fun onViewDetachedFromWindow(view: View) {
            removeControlVisibilityListener()
            if (controlRoot != null) {
                controlRoot = null
                enqueuePublish()
            }
        }
    }
    @Volatile private var vendorLoader: ClassLoader? = null
    private var pending = false
    private val publish = Runnable {
        pending = false
        if (isActive()) publishCurrent()
    }

    fun install(loader: ClassLoader, previous: Array<*>?) {
        shadeRoot = previous?.getOrNull(0) as? View
        shadeOpen = previous?.getOrNull(1) == true
        quickSettingsOpen = previous?.getOrNull(2) == true
        controlRoot = previous?.getOrNull(3) as? View
        keyguardShowing = previous?.getOrNull(5) as? Boolean
        val shade = listOf(
            "com.android.systemui.shade.NotificationShadeWindowControllerImpl",
            "com.android.systemui.statusbar.phone.NotificationShadeWindowControllerImpl",
        ).firstNotNullOfOrNull { findClass(loader, it) }
        val shadeSignal = shade?.booleanMethod("onShadeOrQsExpanded") ?: shade?.booleanMethod("setPanelVisible")
        val getRoot = shade?.method("getWindowRootView") ?: shade?.method("getNotificationShadeView")
        val rootField = if (getRoot == null) shade?.field("mWindowRootView") else null
        val nativeShade = intercept(shadeSignal, "shade-visibility") { owner, opened ->
            if (opened is Boolean) onMain {
                val root = if (opened) {
                    readView(getRoot, owner) ?: runCatching { rootField?.get(owner) as? View }.getOrNull()
                } else shadeRoot
                if (shadeOpen == opened && shadeRoot === root) return@onMain
                shadeOpen = opened
                shadeRoot = root
                if (!opened) quickSettingsOpen = false
                enqueuePublish()
            }
        }
        val quickSettings = shade?.booleanMethod("onQsExpansionChanged")
            ?: shade?.booleanMethod("setQsExpanded")
            ?: findClass(loader, "com.android.systemui.statusbar.phone.LightBarController")?.booleanMethod("setQsExpanded")
        val nativeControls = intercept(quickSettings, "shade-quick-settings") { _, expanded ->
            if (expanded is Boolean) updateQuickSettings(expanded)
        }
        val windowState = installWindowState(shade, getRoot, rootField)
        intercept(shade?.booleanMethod("setKeyguardShowing"), "shade-keyguard") { _, showing ->
            if (showing is Boolean) onMain {
                keyguardShowing = showing
                enqueuePublish()
            }
        }
        val pluginFactory = findClass(loader, "com.android.systemui.shared.plugins.PluginInstance\$PluginFactory")
        val createContext = pluginFactory?.findMethod("createPluginContext") {
            Context::class.java.isAssignableFrom(it.returnType)
        }
        intercept(createContext, "control-center-plugin") { _, result ->
            if (result is Context && result.packageName == "miui.systemui.plugin") {
                installVendor(result.classLoader)
            }
        }
        (previous?.getOrNull(4) as? ClassLoader)?.let(::installVendor)
        installVendorWindows(loader)
        DiagnosticLog.event("SystemUI", "面板适配 通知=$nativeShade 快捷设置=${nativeControls || windowState} 锁屏=$windowState")
    }

    private fun installWindowState(shade: Class<*>?, getRoot: Method?, rootField: Field?): Boolean {
        val apply = shade?.findMethod("apply") {
            it.returnType == Void.TYPE && it.parameterCount == 1 &&
                it.parameterTypes[0].simpleName in setOf("NotificationShadeWindowState", "State")
        } ?: return false
        val stateType = apply.parameterTypes[0]
        val expanded = stateType.field("qsExpanded")
        val keyguard = stateType.field("keyguardShowing")
        val visible = stateType.field("shadeOrQsExpanded") ?: stateType.field("panelExpanded") ?: stateType.field("panelVisible")
        return intercept(apply, "shade-window-state") { owner, state ->
            if (state != null) {
                val qs = expanded?.getBoolean(state) ?: quickSettingsOpen
                val locked = keyguard?.getBoolean(state)
                val opened = visible?.getBoolean(state) ?: shadeOpen
                val root = readView(getRoot, owner) ?: runCatching { rootField?.get(owner) as? View }.getOrNull()
                onMain {
                    if (quickSettingsOpen != qs || keyguardShowing != locked || shadeOpen != opened || shadeRoot !== root) {
                        quickSettingsOpen = qs
                        keyguardShowing = locked
                        shadeOpen = opened
                        shadeRoot = root
                        enqueuePublish()
                    }
                }
            }
        }
    }

    private fun installVendorWindows(loader: ClassLoader) {
        // Also handles plugins already loaded before the module was hot-reloaded.
        val global = findClass(loader, "android.view.WindowManagerGlobal") ?: return
        val addView = global.findMethod("addView") {
            it.parameterCount >= 1 && it.parameterTypes[0] == View::class.java
        }
        try {
            if (addView != null) hook.install(addView, "control-center-window") { chain ->
                val result = chain.proceed()
                if (isActive()) (chain.getArg(0) as? View)?.let { view -> onMain { observeControlWindow(view) } }
                result
            }
        } catch (error: RuntimeException) {
            DiagnosticLog.event("SystemUI", "控制中心窗口适配失败 ${error.javaClass.simpleName}")
        }
        main.post {
            if (!isActive()) return@post
            val instance = runCatching { global.method("getInstance")?.invoke(null) }.getOrNull() ?: return@post
            val views = runCatching { global.field("mViews")?.get(instance) as? List<*> }.getOrNull()
            views?.filterIsInstance<View>()?.forEach(::observeControlWindow)
        }
    }

    private fun observeControlWindow(view: View) {
        val name = view.javaClass.name
        if (!(name.startsWith("miui.systemui.controlcenter.") ||
                name == "com.android.systemui.controlcenter.phone.ControlPanelWindowView") || controlCandidate === view) return
        clearControlWindow()
        controlCandidate = view
        view.addOnAttachStateChangeListener(controlAttachment)
        view.javaClass.classLoader?.let(::installVendor)
        controlObserver = view.viewTreeObserver.also { it.addOnGlobalLayoutListener(controlVisibility) }
        updateControlVisibility(view)
        DiagnosticLog.event("SystemUI", "控制中心窗口已接入 $name")
    }

    private fun removeControlVisibilityListener() {
        val observer = controlObserver?.takeIf { it.isAlive } ?: controlCandidate?.viewTreeObserver
        observer?.takeIf { it.isAlive }?.removeOnGlobalLayoutListener(controlVisibility)
        controlObserver = null
    }

    private fun clearControlWindow() {
        removeControlVisibilityListener()
        controlCandidate?.removeOnAttachStateChangeListener(controlAttachment)
        controlCandidate = null
    }

    private fun updateControlVisibility(view: View) {
        val next = view.takeIf { it.isShown && it.alpha > 0f }
        if (controlRoot === next) return
        controlRoot = next
        enqueuePublish()
    }

    private fun updateQuickSettings(expanded: Boolean) = onMain {
        if (quickSettingsOpen != expanded) {
            quickSettingsOpen = expanded
            enqueuePublish()
        }
    }

    @Synchronized
    private fun installVendor(loader: ClassLoader) {
        if (vendorLoader === loader || !isActive()) return
        val controller = findClass(loader, "miui.systemui.controlcenter.windowview.ControlCenterExpandController") ?: return
        val start = controller.method("onStart") ?: return
        val stop = controller.method("onStop") ?: return
        val getView = controller.method("getView") ?: return
        val opened = intercept(start, "control-center-open") { owner, _ ->
            if (!controller.isInstance(owner)) return@intercept
            val view = readView(getView, owner)
            onMain {
                controlRoot = view
                enqueuePublish()
            }
        }
        val closed = intercept(stop, "control-center-close") { owner, _ ->
            if (!controller.isInstance(owner)) return@intercept
            onMain {
                controlRoot = null
                enqueuePublish()
            }
        }
        vendorLoader = loader
        DiagnosticLog.event("SystemUI", "HyperOS 控制中心适配 打开=$opened 关闭=$closed")
    }

    private fun intercept(method: Method?, id: String, result: (Any?, Any?) -> Unit): Boolean {
        if (method == null) return false
        return try {
            hook.install(method, id) { chain ->
                val value = chain.proceed()
                if (isActive()) result(chain.thisObject, if (method.parameterCount == 1 &&
                        method.returnType == Void.TYPE) chain.getArg(0) else value)
                value
            }
            true
        } catch (error: RuntimeException) {
            DiagnosticLog.event("SystemUI", "面板回调安装失败 $id ${error.javaClass.simpleName}")
            false
        }
    }

    fun setListener(value: ((PanelScene, View?) -> Unit)?) {
        listener = value
        if (value != null) publishCurrent()
    }

    fun snapshot(): Array<Any?> = arrayOf(shadeRoot, shadeOpen, quickSettingsOpen, controlRoot, vendorLoader, keyguardShowing)

    fun stopDispatch() {
        listener = null
        pending = false
        main.removeCallbacks(publish)
        clearControlWindow()
    }

    private fun publishCurrent() {
        val control = controlRoot
        val locked = keyguardShowing ?: (shadeRoot?.context?.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true)
        val scene = activePanelScene(shadeOpen, quickSettingsOpen, control != null, locked)
        listener?.invoke(scene, if (scene == PanelScene.NORMAL) null else control ?: shadeRoot)
    }

    private inline fun onMain(crossinline action: () -> Unit) {
        if (Looper.myLooper() == main.looper) action()
        else main.post { if (isActive()) action() }
    }

    private fun enqueuePublish() {
        if (pending) return
        pending = main.post(publish)
    }

    private fun readView(method: Method?, owner: Any?): View? =
        runCatching { method?.invoke(owner) as? View }.getOrNull()

    private fun findClass(loader: ClassLoader, name: String): Class<*>? =
        runCatching { Class.forName(name, false, loader) }.getOrNull()

    private fun Class<*>.method(name: String): Method? = findMethod(name) { it.parameterCount == 0 }

    private fun Class<*>.field(name: String): Field? =
        generateSequence<Class<*>>(this) { it.superclass }.firstNotNullOfOrNull { type ->
            runCatching { type.getDeclaredField(name).apply { isAccessible = true } }.getOrNull()
        }

    private fun Class<*>.booleanMethod(name: String): Method? = findMethod(name) {
        it.parameterCount == 1 && (it.parameterTypes[0] == Boolean::class.javaPrimitiveType ||
            it.parameterTypes[0] == Boolean::class.javaObjectType)
    }

    private fun Class<*>.findMethod(name: String, matches: (Method) -> Boolean): Method? =
        generateSequence<Class<*>>(this) { it.superclass }.firstNotNullOfOrNull { type ->
            runCatching {
                type.declaredMethods.firstOrNull { it.name == name && matches(it) }?.apply { isAccessible = true }
            }.getOrNull()
        }
}
