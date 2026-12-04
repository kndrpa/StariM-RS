package io.stari.monitor.next.systemui

import android.app.ActivityManager
import android.view.Display
import java.lang.reflect.Field
import java.lang.reflect.InvocationTargetException

/** Finds the foreground task for the monitor's display. */
internal class TaskFpsFramework {
    data class RunningTask(val info: ActivityManager.RunningTaskInfo, val displayId: Int?)

    private val manager by lazy(LazyThreadSafetyMode.NONE) {
        Class.forName("android.app.ActivityTaskManager")
    }
    private val taskManager by lazy(LazyThreadSafetyMode.NONE) {
        manager.getMethod("getInstance").invoke(null)
    }
    private val getTasks by lazy(LazyThreadSafetyMode.NONE) {
        manager.getMethod("getTasks", Int::class.javaPrimitiveType)
    }
    private var displayFilterSupported = true
    private val getDisplayTasks by lazy(LazyThreadSafetyMode.NONE) {
        try {
            manager.getMethod(
                "getTasks", Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType, Int::class.javaPrimitiveType,
            )
        } catch (_: NoSuchMethodException) { null }
    }
    private val displayIdField by lazy(LazyThreadSafetyMode.NONE) { taskField("displayId") }
    private val visibleField by lazy(LazyThreadSafetyMode.NONE) { taskField("isVisible") }
    private val focusedField by lazy(LazyThreadSafetyMode.NONE) { taskField("isFocused") }

    fun foreground(displayId: Int): RunningTask? {
        var filtered = false
        var result: Any? = null
        if (displayFilterSupported && displayId != Display.INVALID_DISPLAY) {
            getDisplayTasks?.let { method ->
                try {
                    result = method.invoke(taskManager, 8, false, false, displayId)
                    filtered = true
                } catch (error: InvocationTargetException) {
                    when (cause(error)) {
                        is UnsupportedOperationException, is IllegalArgumentException -> displayFilterSupported = false
                        else -> throw error
                    }
                }
            }
        }
        if (!filtered) result = getTasks.invoke(taskManager, if (displayIdField == null) 1 else 16)
        val tasks = result as? List<*> ?: return null
        var firstVisible: RunningTask? = null
        for (entry in tasks) {
            val task = entry as? ActivityManager.RunningTaskInfo ?: continue
            val reported = displayIdField?.getInt(task)?.takeUnless { it == Display.INVALID_DISPLAY }
            val actual = reported ?: displayId.takeIf { filtered }
            if (displayId != Display.INVALID_DISPLAY && actual != null && actual != displayId) continue
            if (!filtered && actual == null && displayId > Display.DEFAULT_DISPLAY) continue
            if (visibleField?.getBoolean(task) == false) continue
            val candidate = RunningTask(task, actual)
            if (focusedField?.getBoolean(task) != false) return candidate
            if (firstVisible == null) firstVisible = candidate
        }
        return firstVisible
    }

    private fun taskField(name: String): Field? = try {
        ActivityManager.RunningTaskInfo::class.java.getField(name)
    } catch (_: NoSuchFieldException) { null }

    companion object {
        fun cause(error: Throwable): Throwable =
            (error as? InvocationTargetException)?.cause ?: error
    }
}
