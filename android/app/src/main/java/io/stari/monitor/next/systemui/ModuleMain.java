package io.stari.monitor.next.systemui;

import android.app.Application;
import android.app.Instrumentation;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import io.github.libxposed.api.XposedModule;
import io.stari.monitor.next.BuildConfig;
import io.stari.monitor.next.diagnostics.DiagnosticLog;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicBoolean;

/** Small modern libxposed entry; no collectors, native libraries or blocking I/O here. */
public final class ModuleMain extends XposedModule {
    private Handler main;
    private final AtomicBoolean hooksInstalled = new AtomicBoolean();
    private final AtomicBoolean applicationHooksInstalled = new AtomicBoolean();
    private volatile boolean mainProcess;
    private HostController controller;
    private TintBridge tint;

    @Override public void onModuleLoaded(ModuleLoadedParam param) {
        mainProcess = "com.android.systemui".equals(param.getProcessName());
        DiagnosticLog.event("xposed-entry", "module loaded process=" + param.getProcessName()
                + " uid=" + android.os.Process.myUid() + " build=" + BuildConfig.VERSION_CODE
                + " framework=" + getFrameworkName() + " " + getFrameworkVersion());
        if (mainProcess) prepareApplication();
    }

    @Override public void onPackageLoaded(PackageLoadedParam param) {
        if (!mainProcess || !"com.android.systemui".equals(param.getPackageName())) return;
        DiagnosticLog.event("xposed-entry", "package loaded");
        prepareApplication();
    }

    private boolean prepareApplication() {
        Looper looper = Looper.getMainLooper();
        if (looper == null) return false; // Later package callbacks retry after Looper setup.
        if (main == null) main = new Handler(looper);
        if (applicationHooksInstalled.compareAndSet(false, true)) {
            installApplicationHooks();
            main.post(() -> pollApplication(0));
        }
        return true;
    }

    @Override public void onPackageReady(PackageReadyParam param) {
        if (!mainProcess || !"com.android.systemui".equals(param.getPackageName())) return;
        DiagnosticLog.event("xposed-entry", "package ready");
        if (!prepareApplication()) { Log.w("StariNext", "Main looper is not available at package-ready"); return; }
        if (!hooksInstalled.compareAndSet(false, true)) return;
        tint = new TintBridge(this, param.getClassLoader());
        tint.install();
        if (controller != null) tint.setListener(controller::setTint);
        installStatusBarViewHooks(param.getClassLoader());
        for (String name : new String[] {
                "com.android.systemui.statusbar.phone.fragment.CollapsedStatusBarFragment",
                "com.android.systemui.statusbar.phone.CollapsedStatusBarFragment"}) {
            try {
                Class<?> type = Class.forName(name, false, param.getClassLoader());
                Method method = type.getDeclaredMethod("onViewCreated", View.class, Bundle.class);
                hook(method).intercept(chain -> {
                    Object result = chain.proceed();
                    View view = (View) chain.getArg(0);
                    if (view != null) main.post(() -> {
                        initialize(view.getContext());
                        if (controller != null) controller.setStatusBarRoot(view);
                    });
                    return result;
                });
                break;
            } catch (ReflectiveOperationException ignored) {
                // Independent overlay initialization below does not require a Fragment.
            } catch (Throwable error) { Log.w("StariNext", "Status bar adapter unavailable", error); }
        }
    }

    private void installStatusBarViewHooks(ClassLoader loader) {
        for (String name : new String[] {
                "com.android.systemui.statusbar.phone.PhoneStatusBarView",
                "com.android.systemui.statusbar.phone.ui.view.PhoneStatusBarView"}) {
            try {
                Class<?> type = Class.forName(name, false, loader);
                for (String callback : new String[] {"onAttachedToWindow", "onFinishInflate"}) {
                    try {
                        Method method = type.getDeclaredMethod(callback);
                        hook(method).intercept(chain -> {
                            Object result = chain.proceed();
                            View view = (View) chain.getThisObject();
                            main.post(() -> {
                                initialize(view.getContext());
                                if (controller != null) controller.setStatusBarRoot(view);
                            });
                            return result;
                        });
                    } catch (NoSuchMethodException ignored) {}
                }
            } catch (ClassNotFoundException ignored) {
            } catch (Throwable error) { Log.w("StariNext", "PhoneStatusBarView adapter unavailable", error); }
        }
    }

    private void installApplicationHooks() {
        try {
            Method method = Application.class.getDeclaredMethod("attach", Context.class);
            hook(method).intercept(chain -> {
                Object result = chain.proceed();
                Application app = (Application) chain.getThisObject();
                main.post(() -> initialize(app));
                return result;
            });
        } catch (Throwable error) { Log.w("StariNext", "Application attach fallback unavailable", error); }
        try {
            Method method = Instrumentation.class.getDeclaredMethod("callApplicationOnCreate", Application.class);
            hook(method).intercept(chain -> {
                Object result = chain.proceed();
                Application app = (Application) chain.getArg(0);
                main.post(() -> initialize(app));
                return result;
            });
        } catch (Throwable error) { Log.w("StariNext", "Instrumentation fallback unavailable", error); }
    }

    private void pollApplication(int attempt) {
        if (controller != null || attempt >= 20) return;
        try {
            Class<?> type = Class.forName("android.app.ActivityThread");
            Application app = (Application) type.getDeclaredMethod("currentApplication").invoke(null);
            if (app != null) initialize(app);
        } catch (Throwable ignored) {}
        if (controller == null) main.postDelayed(() -> pollApplication(attempt + 1), 500);
    }

    private void initialize(Context source) {
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post(() -> initialize(source)); return; }
        if (controller != null || source == null) return;
        try {
            Context app = source.getApplicationContext();
            controller = new HostController(app != null ? app : source);
            if (tint != null) tint.setListener(controller::setTint);
            controller.start();
            DiagnosticLog.event("xposed-entry", "host started context=" + source.getPackageName());
        } catch (Throwable error) {
            if (controller != null) controller.close();
            controller = null;
            Log.e("StariNext", "Host initialization failed", error);
        }
    }
}
