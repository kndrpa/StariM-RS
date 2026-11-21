package io.stari.monitor.next.systemui;

import android.graphics.Color;
import android.util.Log;
import io.github.libxposed.api.XposedModule;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.function.IntConsumer;

/** Listens to actual SystemUI tint dispatch instead of sampling pixels behind the overlay. */
final class TintBridge {
    private final XposedModule module;
    private final ClassLoader loader;
    private IntConsumer listener;
    private int tint = Color.WHITE;
    TintBridge(XposedModule module, ClassLoader loader) { this.module = module; this.loader = loader; }
    void setListener(IntConsumer listener) { this.listener = listener; listener.accept(tint); }

    void install() {
        hookIcon();
        try {
            Class<?> type = Class.forName("com.android.systemui.statusbar.phone.DarkIconDispatcherImpl", false, loader);
            for (Method method : type.getDeclaredMethods()) {
                if (!method.getName().equals("applyIconTint") && !method.getName().equals("applyDarkIntensity")) continue;
                module.hook(method).intercept(chain -> {
                    Object result = chain.proceed();
                    Integer color = readTint(chain.getThisObject());
                    if (color != null) publish(color);
                    return result;
                });
            }
        } catch (Throwable error) { Log.i("StariNext", "Dispatcher tint adapter not available: " + error.getClass().getSimpleName()); }
    }

    private void hookIcon() {
        try {
            Class<?> type = Class.forName("com.android.systemui.statusbar.StatusBarIconView", false, loader);
            for (Method method : type.getDeclaredMethods()) {
                Class<?>[] args = method.getParameterTypes();
                if (!method.getName().equals("onDarkChanged") || args.length != 3 || args[2] != int.class) continue;
                module.hook(method).intercept(chain -> {
                    Object result = chain.proceed();
                    publish((Integer) chain.getArg(2));
                    return result;
                });
            }
        } catch (Throwable error) { Log.i("StariNext", "Icon tint adapter not available: " + error.getClass().getSimpleName()); }
    }

    private Integer readTint(Object object) {
        for (Class<?> type = object.getClass(); type != null; type = type.getSuperclass()) {
            for (String name : new String[] {"mIconTint", "iconTint"}) {
                try { Field field = type.getDeclaredField(name); field.setAccessible(true); return field.getInt(object); }
                catch (ReflectiveOperationException ignored) {}
            }
        }
        return null;
    }

    private void publish(int value) {
        if (value == tint) return;
        tint = value;
        IntConsumer callback = listener;
        if (callback != null) callback.accept(value);
    }
}
