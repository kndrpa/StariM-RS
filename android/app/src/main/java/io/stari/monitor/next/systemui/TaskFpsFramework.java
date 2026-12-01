package io.stari.monitor.next.systemui;

import android.app.ActivityManager;
import android.view.Display;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.List;

/** Finds the foreground task for the monitor's display. */
final class TaskFpsFramework {
    record RunningTask(ActivityManager.RunningTaskInfo info, Integer displayId) {}

    private Object taskManager;
    private Method getTasks;
    private Method getDisplayTasks;
    private Field displayIdField;
    private Field visibleField;
    private Field focusedField;

    RunningTask foreground(int displayId) throws ReflectiveOperationException {
        if (getTasks == null) {
            Class<?> manager = Class.forName("android.app.ActivityTaskManager");
            taskManager = manager.getMethod("getInstance").invoke(null);
            try {
                getDisplayTasks = manager.getMethod("getTasks", int.class, boolean.class, boolean.class, int.class);
            } catch (NoSuchMethodException ignored) {}
            displayIdField = taskField("displayId");
            visibleField = taskField("isVisible");
            focusedField = taskField("isFocused");
            getTasks = manager.getMethod("getTasks", int.class);
        }
        boolean filtered = getDisplayTasks != null && displayId != Display.INVALID_DISPLAY;
        Object result = null;
        if (filtered) {
            try {
                result = getDisplayTasks.invoke(taskManager, 8, false, false, displayId);
            } catch (InvocationTargetException error) {
                Throwable cause = cause(error);
                if (!(cause instanceof UnsupportedOperationException) && !(cause instanceof IllegalArgumentException))
                    throw error;
                getDisplayTasks = null;
                filtered = false;
            }
        }
        if (!filtered) result = getTasks.invoke(taskManager, displayIdField == null ? 1 : 16);
        if (!(result instanceof List<?> tasks)) return null;
        RunningTask firstVisible = null;
        for (Object entry : tasks) {
            if (!(entry instanceof ActivityManager.RunningTaskInfo task)) continue;
            int reportedDisplay = displayIdField == null ? Display.INVALID_DISPLAY : displayIdField.getInt(task);
            Integer actualDisplay = reportedDisplay != Display.INVALID_DISPLAY ? Integer.valueOf(reportedDisplay)
                    : filtered ? Integer.valueOf(displayId) : null;
            if (displayId != Display.INVALID_DISPLAY && actualDisplay != null && actualDisplay != displayId) continue;
            if (!filtered && actualDisplay == null && displayId > Display.DEFAULT_DISPLAY) continue;
            if (visibleField != null && !visibleField.getBoolean(task)) continue;
            RunningTask candidate = new RunningTask(task, actualDisplay);
            if (firstVisible == null) firstVisible = candidate;
            if (focusedField == null || focusedField.getBoolean(task)) return candidate;
        }
        return firstVisible;
    }

    private static Field taskField(String name) {
        try {
            return ActivityManager.RunningTaskInfo.class.getField(name);
        } catch (NoSuchFieldException ignored) {
            return null;
        }
    }

    static Throwable cause(Throwable error) {
        return error instanceof InvocationTargetException && error.getCause() != null ? error.getCause() : error;
    }
}
