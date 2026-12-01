package io.stari.monitor.next.systemui

import android.graphics.Color
import android.util.Log
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.function.IntConsumer

/** Reads tint supplied by SystemUI for its own status bar icons. */
internal class TintBridge(
    private val loader: ClassLoader,
    initialTint: Int?,
) {
    private var listener: IntConsumer? = null
    private var tint = initialTint ?: Color.WHITE

    @Synchronized
    fun setListener(next: IntConsumer?) {
        listener = next
        next?.accept(tint)
    }

    fun interface HookInstaller {
        fun install(method: Method, id: String, hooker: XposedInterface.Hooker)
    }

    fun install(installHook: HookInstaller) {
        hook(
            installHook,
            "com.android.systemui.statusbar.StatusBarIconView",
            { it.name == "onDarkChanged" && it.parameterTypes.size == 3 && it.parameterTypes[2] == Int::class.javaPrimitiveType },
        ) { chain ->
            (chain.getArg(2) as? Int)?.let(::publish)
        }
        val fields = mutableMapOf<Class<*>, Field?>()
        hook(
            installHook,
            "com.android.systemui.statusbar.phone.DarkIconDispatcherImpl",
            { it.name == "applyIconTint" || it.name == "applyDarkIntensity" },
        ) { chain ->
            val dispatcher = chain.thisObject
            if (dispatcher != null) {
                val type = dispatcher.javaClass
                val field = synchronized(fields) {
                    if (type in fields) fields[type] else findField(type).also { fields[type] = it }
                }
                field?.getInt(dispatcher)?.let(::publish)
            }
        }
    }

    private fun hook(
        installHook: HookInstaller,
        name: String,
        accepts: (Method) -> Boolean,
        read: (XposedInterface.Chain) -> Unit,
    ) {
        try {
            val type = Class.forName(name, false, loader)
            for (method in type.declaredMethods.filter(accepts)) {
                installHook.install(method, "status-tint") { chain ->
                    val result = chain.proceed()
                    try {
                        read(chain)
                    } catch (_: ReflectiveOperationException) {
                    } catch (_: RuntimeException) {
                    }
                    result
                }
            }
        } catch (error: Throwable) {
            Log.i("StariNext", "SystemUI tint adapter unavailable for " + name + ": " + error.javaClass.simpleName)
        }
    }

    private fun findField(initial: Class<*>): Field? {
        var type: Class<*>? = initial
        while (type != null) {
            for (name in fieldNames) {
                try {
                    val field = type.getDeclaredField(name)
                    field.isAccessible = true
                    return field
                } catch (_: NoSuchFieldException) {
                }
            }
            type = type.superclass
        }
        return null
    }

    @Synchronized
    private fun publish(color: Int) {
        if (color == tint) return
        tint = color
        listener?.accept(color)
    }

    @Synchronized
    fun retire(): Int {
        listener = null
        return tint
    }

    companion object {
        private val fieldNames = listOf("mIconTint", "iconTint")
    }
}
