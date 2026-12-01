package io.stari.monitor.next.systemui;

import android.app.Application;
import android.app.Instrumentation;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedInterface.HookHandle;
import io.github.libxposed.api.XposedInterface.Hooker;
import io.stari.monitor.next.BuildConfig;
import io.stari.monitor.next.diagnostics.DiagnosticLog;
import java.lang.reflect.Executable;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** Small modern libxposed entry; no collectors, native libraries or blocking I/O here. */
public final class ModuleMain extends XposedModule {
    private volatile Handler main;
    private final AtomicBoolean hooksInstalled = new AtomicBoolean();
    private final AtomicBoolean applicationHooksInstalled = new AtomicBoolean();
    private volatile boolean mainProcess;
    private volatile boolean retired;
    private String reloadToken = "";
    private Context hostContext;
    private HostController controller;
    private volatile TintBridge tint;
    private final AtomicReference<View> latestStatusBar = new AtomicReference<>();
    private final Map<Executable, HookHandle> previousHooks = new HashMap<>();

    @Override public void onModuleLoaded(ModuleLoadedParam param) {
        mainProcess = ReloadContract.PROCESS.equals(param.getProcessName());
        DiagnosticLog.event("xposed-entry", "module loaded process=" + param.getProcessName()
                + " uid=" + android.os.Process.myUid() + " build=" + BuildConfig.VERSION_CODE
                + " framework=" + getFrameworkName() + " " + getFrameworkVersion());
        if (mainProcess) prepareApplication();
    }

    @Override public void onPackageLoaded(PackageLoadedParam param) {
        if (!mainProcess || retired || !ReloadContract.PROCESS.equals(param.getPackageName())) return;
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
        if (!mainProcess || retired || !ReloadContract.PROCESS.equals(param.getPackageName())) return;
        DiagnosticLog.event("xposed-entry", "package ready");
        if (!prepareApplication()) { Log.w("StariNext", "Main looper is not available at package-ready"); return; }
        if (!hooksInstalled.compareAndSet(false, true)) return;
        installSystemUiHooks(param.getClassLoader(), null);
    }

    private void installSystemUiHooks(ClassLoader loader, Integer previousTint) {
        tint = new TintBridge(loader, previousTint);
        tint.install(this::installHook);
        main.post(() -> {
            if (!retired && controller != null) tint.setListener(controller::setTint);
        });
        installStatusBarViewHooks(loader);
        for (String name : new String[] {
                "com.android.systemui.statusbar.phone.fragment.CollapsedStatusBarFragment",
                "com.android.systemui.statusbar.phone.CollapsedStatusBarFragment"}) {
            try {
                Class<?> type = Class.forName(name, false, loader);
                Method method = type.getDeclaredMethod("onViewCreated", View.class, Bundle.class);
                installHook(method, "status-fragment", chain -> {
                    Object result = chain.proceed();
                    postStatusBar((View) chain.getArg(0));
                    return result;
                });
                break;
            } catch (ReflectiveOperationException ignored) {
                // Independent overlay initialization below does not require a Fragment.
            } catch (Throwable error) { Log.w("StariNext", "Status bar adapter unavailable", error); }
        }
    }

    private void installHook(Method method, String id, Hooker hooker) {
        HookHandle previous = previousHooks.get(method);
        if (previous == null) {
            hook(method).setId(id).intercept(hooker);
        } else {
            previous.replaceHook(hooker);
            previousHooks.remove(method);
        }
    }

    private void postStatusBar(View view) {
        if (view == null) return;
        latestStatusBar.set(view);
        if (retired) return;
        main.post(() -> {
            if (retired) return;
            initialize(view.getContext());
            if (controller != null) controller.setStatusBarRoot(view);
        });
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
                        installHook(method, "status-view", chain -> {
                            Object result = chain.proceed();
                            postStatusBar((View) chain.getThisObject());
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
            installHook(method, "application-attach", chain -> {
                Object result = chain.proceed();
                Application app = (Application) chain.getThisObject();
                if (!retired) main.post(() -> initialize(app));
                return result;
            });
        } catch (Throwable error) { Log.w("StariNext", "Application attach fallback unavailable", error); }
        try {
            Method method = Instrumentation.class.getDeclaredMethod("callApplicationOnCreate", Application.class);
            installHook(method, "application-create", chain -> {
                Object result = chain.proceed();
                Application app = (Application) chain.getArg(0);
                if (!retired) main.post(() -> initialize(app));
                return result;
            });
        } catch (Throwable error) { Log.w("StariNext", "Instrumentation fallback unavailable", error); }
    }

    private void pollApplication(int attempt) {
        if (retired || controller != null || attempt >= 20) return;
        try {
            Application app = currentApplication();
            if (app != null) initialize(app);
        } catch (Throwable ignored) {}
        if (controller == null) main.postDelayed(() -> pollApplication(attempt + 1), 500);
    }

    private static Application currentApplication() throws ReflectiveOperationException {
        Class<?> type = Class.forName("android.app.ActivityThread");
        return (Application) type.getDeclaredMethod("currentApplication").invoke(null);
    }

    private record Handoff(Context context, Integer tint, HostController previous) {}

    @Override public boolean onHotReloading(HotReloadingParam param) {
        String token = param.getExtras() == null ? null : param.getExtras().getString(ReloadContract.TOKEN);
        Handler handler = main;
        if (!mainProcess || retired || handler == null || token == null || token.isEmpty()) return false;
        long deadline = SystemClock.elapsedRealtime() + 4000;
        AtomicReference<View> lastHostRoot = new AtomicReference<>();
        FutureTask<Handoff> retire = new FutureTask<>(() -> {
            Context context = hostContext != null ? hostContext : currentApplication();
            if (context == null) throw new IllegalStateException("SystemUI application is unavailable");
            HostController old = controller;
            if (old != null) {
                lastHostRoot.set(old.getReloadStatusBarRoot());
                if (!old.detachForReload()) throw new IllegalStateException("The old SystemUI monitor is still attached");
            }
            retired = true;
            handler.removeCallbacksAndMessages(null);
            Integer oldTint = tint == null ? null : tint.retire();
            try {
                if (old != null) old.close();
            } finally {
                controller = null;
            }
            return new Handoff(context, oldTint, old);
        });
        if (Looper.myLooper() == handler.getLooper()) retire.run();
        else if (!handler.post(retire)) return false;
        boolean accepted = false;
        try {
            Handoff state = retire.get(Math.max(0, deadline - SystemClock.elapsedRealtime()), TimeUnit.MILLISECONDS);
            if (state.previous() != null && !state.previous().awaitStopped(deadline))
                throw new IllegalStateException("SystemUI monitor cleanup timed out");
            // Only Android/SystemUI objects and boxed values cross the module classloader boundary.
            param.setSavedInstanceState(new Object[] { state.context(), latestStatusBar, state.tint(), lastHostRoot.get() });
            accepted = true;
            return true;
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("SystemUI monitor cleanup interrupted", error);
        } catch (Exception error) {
            throw new IllegalStateException("SystemUI monitor cleanup failed", error);
        } finally {
            retire.cancel(false);
            handler.removeCallbacks(retire);
            if (!accepted) handler.post(() -> {
                if (!retired) return;
                retired = false;
                if (hostContext == null) pollApplication(0);
                else initialize(hostContext);
                restoreStatusBar(latestStatusBar.get(), lastHostRoot.get());
            });
        }
    }

    @Override public void onHotReloaded(HotReloadedParam param) {
        Object[] state = (Object[]) param.getSavedInstanceState();
        if (!ReloadContract.PROCESS.equals(param.getProcessName()) || state == null || state.length != 4
                || !(state[0] instanceof Context app) || !(state[1] instanceof AtomicReference<?> previousRoot)) {
            throw new IllegalStateException("SystemUI handoff state is unavailable");
        }
        reloadToken = param.getExtras() == null ? "" : param.getExtras().getString(ReloadContract.TOKEN, "");
        mainProcess = true;
        main = new Handler(Looper.getMainLooper());
        applicationHooksInstalled.set(true);
        hooksInstalled.set(true);
        for (HookHandle handle : param.getOldHookHandles()) previousHooks.put(handle.getExecutable(), handle);
        try {
            installSystemUiHooks(app.getClassLoader(), (Integer) state[2]);
        } finally {
            for (HookHandle handle : previousHooks.values()) handle.unhook();
            previousHooks.clear();
        }
        main.post(() -> {
            initialize(app);
            restoreStatusBar((View) previousRoot.get(), (View) state[3]);
        });
        DiagnosticLog.event("xposed-entry", "module reloaded build=" + BuildConfig.VERSION_CODE);
    }

    private void restoreStatusBar(View latest, View lastHostRoot) {
        if (controller == null) return;
        View current = controller.getReloadStatusBarRoot();
        if (current != null && current.isAttachedToWindow()) return;
        View candidate = current != null ? current : latest;
        View root = candidate != null && candidate.isAttachedToWindow() ? candidate
                : lastHostRoot != null && lastHostRoot.isAttachedToWindow() ? lastHostRoot
                : candidate != null ? candidate : lastHostRoot;
        if (root != null) {
            latestStatusBar.compareAndSet(null, root);
            controller.setStatusBarRoot(root);
        }
    }

    private void initialize(Context source) {
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post(() -> initialize(source)); return; }
        if (retired || controller != null || source == null) return;
        try {
            Context app = source.getApplicationContext();
            hostContext = app != null ? app : source;
            controller = new HostController(hostContext, reloadToken);
            if (tint != null) tint.setListener(controller::setTint);
            controller.start();
            DiagnosticLog.event("xposed-entry", "host started context=" + source.getPackageName());
        } catch (Throwable error) {
            if (tint != null) tint.setListener(null);
            if (controller != null) controller.close();
            controller = null;
            Log.e("StariNext", "Host initialization failed", error);
        }
    }
}
