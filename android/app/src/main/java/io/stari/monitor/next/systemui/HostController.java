package io.stari.monitor.next.systemui;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.WindowManager;
import android.widget.FrameLayout;
import io.stari.monitor.next.BuildConfig;
import io.stari.monitor.next.diagnostics.DiagnosticLog;
import io.stari.monitor.next.layout.DisplayProfiles;
import io.stari.monitor.next.protocol.Monitor;
import java.util.HashMap;
import java.util.Map;

/** Owns exactly one rendered surface. All lifecycle and View work is confined to main. */
final class HostController implements DaemonConnection.Listener, AutoCloseable {
    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final WindowManager windows;
    private final PowerManager power;
    private final TaskFpsProbe fpsProbe;
    private final DaemonConnection connection;
    private final Map<String, Monitor.Sample> samples = new HashMap<>();
    private final Runnable retry = () -> { retryPending = false; reconcile(); };
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (strip == null || !strip.isAttachedToWindow()) return;
            strip.update(samples, connected);
            main.postDelayed(this, 1000);
        }
    };
    private final View.OnAttachStateChangeListener statusListener = new View.OnAttachStateChangeListener() {
        @Override public void onViewAttachedToWindow(View view) { reconcile(); }
        @Override public void onViewDetachedFromWindow(View view) {
            if ("status_bar".equals(attachedMode)) detach();
            main.post(HostController.this::reconcile);
        }
    };
    private final BroadcastReceiver environment = new BroadcastReceiver() {
        @Override public void onReceive(Context ignored, Intent intent) {
            if (Intent.ACTION_BATTERY_CHANGED.equals(intent.getAction())) {
                boolean nextCharging = isCharging(intent);
                if (charging != nextCharging) {
                    charging = nextCharging;
                    updateStrip();
                    reconcile();
                }
                return;
            }
            if (Intent.ACTION_CONFIGURATION_CHANGED.equals(intent.getAction())) {
                boolean nextLandscape = isLandscape();
                if (landscape != nextLandscape) {
                    landscape = nextLandscape;
                    updateStrip();
                }
            }
            resetRetry();
            reconcile();
        }
    };
    private Monitor.Configuration config;
    private Monitor.LayoutPreview layoutPreview;
    private long configRevision;
    private Monitor.Subscription demand = Monitor.Subscription.getDefaultInstance();
    private MonitorStrip strip;
    private View statusBarRoot;
    private View statusAnchor;
    private FrameLayout statusHost;
    private final int[] statusLocation = new int[2];
    private final ViewTreeObserver.OnPreDrawListener statusPosition = () -> {
        positionStatusBar();
        return true;
    };
    private String session = "";
    private String attachedMode = "none";
    private String lastReport = "";
    private Monitor.HostReport hostReport = Monitor.HostReport.getDefaultInstance();
    private Monitor.Sample fps;
    private boolean connected;
    private boolean landscape;
    private boolean charging;
    private boolean started;
    private boolean retryPending;
    private boolean changingSurface;
    private int retries;
    private int systemTint = 0xffffffff;
    private int overlayType;
    private WindowManager.LayoutParams overlayParams;

    HostController(Context context) {
        this.context = context;
        connection = new DaemonConnection(context, this);
        windows = context.getSystemService(WindowManager.class);
        power = context.getSystemService(PowerManager.class);
        fpsProbe = new TaskFpsProbe(context, this::onFps);
        landscape = isLandscape();
    }

    void start() {
        if (started) return;
        started = true;
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_USER_PRESENT);
        filter.addAction(Intent.ACTION_CONFIGURATION_CHANGED);
        filter.addAction(Intent.ACTION_TIME_CHANGED);
        filter.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        filter.addAction(Intent.ACTION_BATTERY_CHANGED);
        Intent battery = Build.VERSION.SDK_INT >= 33
                ? context.registerReceiver(environment, filter, Context.RECEIVER_NOT_EXPORTED)
                : context.registerReceiver(environment, filter);
        charging = isCharging(battery);
        report(false, "none", "等待后端配置");
        connection.start();
    }

    private static boolean isCharging(Intent battery) {
        if (battery == null || battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) == 0) return false;
        int status = battery.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN);
        return status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL;
    }

    void setStatusBarRoot(View root) {
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post(() -> setStatusBarRoot(root)); return; }
        if (statusBarRoot == root) return;
        if (statusBarRoot != null) statusBarRoot.removeOnAttachStateChangeListener(statusListener);
        if ("status_bar".equals(attachedMode)) detach();
        statusBarRoot = root;
        if (root != null) root.addOnAttachStateChangeListener(statusListener);
        resetRetry();
        reconcile();
    }

    void setTint(int color) {
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post(() -> setTint(color)); return; }
        systemTint = color;
        applyTint();
    }

    @Override public void onState(Monitor.State state) {
        fpsProbe.setRequested(state.getHostFpsRequested());
        if (!session.equals(state.getSessionId())) {
            session = state.getSessionId();
            layoutPreview = null;
        }
        if (configRevision != state.getRevision()) layoutPreview = null;
        configRevision = state.getRevision();
        samples.clear();
        for (Monitor.Sample sample : state.getSamplesList()) samples.put(sample.getMetricId(), sample);
        if (state.hasConfig() && !state.getConfig().equals(config)) {
            config = state.getConfig();
            resetRetry();
        }
        updateStrip();
        reconcile();
    }

    @Override public void onLayoutPreview(Monitor.LayoutPreview preview) {
        if (config == null || preview.getRevision() != configRevision) return;
        layoutPreview = preview.hasProfile() ? preview : null;
        updateStrip();
        if (strip == null || !strip.isAttachedToWindow()) return;
        if ("status_bar".equals(attachedMode)) positionStatusBar();
        else if ("overlay".equals(attachedMode)) attachOverlay();
        strip.update(samples, connected);
    }

    @Override public void onTelemetry(Monitor.Telemetry data) {
        if (!session.equals(data.getSessionId())) return;
        for (Monitor.Sample sample : data.getSamplesList()) samples.put(sample.getMetricId(), sample);
        if (strip != null) strip.update(samples, connected);
    }

    @Override public void onConnection(boolean ready, String detail) {
        DiagnosticLog.event("SystemUI", "connected=" + ready + " " + detail);
        connected = ready;
        if (!ready) {
            fpsProbe.setRequested(false);
            if (layoutPreview != null) onLayoutPreview(Monitor.LayoutPreview.newBuilder().setRevision(configRevision).build());
        }
        if (strip != null) strip.update(samples, ready);
        if (ready) {
            // A new daemon needs an initial report even if the visible surface did not change.
            lastReport = "";
            resetRetry();
            reconcile();
        }
    }

    private void reconcile() {
        if (changingSurface) return;
        boolean show = shouldShow();
        if (!show) {
            detach();
            updateDemand(false);
            report(false, config == null ? "none" : config.getDisplayMode(), hiddenReason());
            return;
        }
        if (strip == null) {
            strip = new MonitorStrip(context);
            updateStrip();
            strip.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override public void onViewAttachedToWindow(View view) {
                    startTick();
                    main.post(HostController.this::reconcile);
                }
                @Override public void onViewDetachedFromWindow(View view) {
                    main.removeCallbacks(tick);
                    if (!changingSurface) main.post(HostController.this::reconcile);
                }
            });
        }
        applyTint();
        strip.update(samples, connected);
        if ("status_bar".equals(config.getDisplayMode())) attachStatusBar();
        else attachOverlay();
        updateDemand(strip.isAttachedToWindow());
    }

    private boolean shouldShow() {
        if (config == null || !config.getEnabled()) return false;
        if (landscape ? !config.getShowLandscape() : !config.getShowPortrait()) return false;
        if (!config.getShowScreenOff() && power != null && !power.isInteractive()) return false;
        return !DisplayProfiles.displayRows(config, activeProfile()).isEmpty();
    }

    private String hiddenReason() {
        if (config == null) return "等待后端配置";
        if (!config.getEnabled()) return "显示已关闭";
        if (landscape ? !config.getShowLandscape() : !config.getShowPortrait()) return "当前屏幕方向已隐藏";
        if (!config.getShowScreenOff() && power != null && !power.isInteractive()) return "屏幕关闭，采样已释放";
        return "没有可见指标";
    }

    private Monitor.DisplayProfile currentProfile() { return DisplayProfiles.stored(config, landscape); }

    private Monitor.DisplayProfile activeProfile() {
        return DisplayProfiles.resolveCharging(config, currentProfile(), charging);
    }

    private Monitor.DisplayProfile renderedProfile() {
        return layoutPreview != null && layoutPreview.getLandscape() == landscape
                ? DisplayProfiles.resolveCharging(config, layoutPreview.getProfile(), charging) : activeProfile();
    }

    private void updateStrip() {
        if (strip != null && config != null) strip.configure(config, renderedProfile());
    }

    private void updateDemand(boolean show) {
        Monitor.Subscription.Builder builder = Monitor.Subscription.newBuilder().setActive(show).setLeaseMs(30000);
        if (show) {
            java.util.Set<String> ids = DisplayProfiles.sampledItems(activeProfile());
            for (Monitor.Item item : config.getItemsList()) {
                if (ids.contains(item.getId())) {
                    builder.addDemands(Monitor.Demand.newBuilder().setMetricId(item.getId()).setIntervalMs(item.getIntervalMs()));
                }
            }
        }
        Monitor.Subscription next = builder.build();
        if (!next.equals(demand)) { demand = next; connection.setSubscription(next); }
    }

    private void attachStatusBar() {
        if (!"status_bar".equals(attachedMode)) detach();
        View anchor = statusAnchor();
        FrameLayout parent = statusFrame(anchor);
        if (parent == null || !anchor.isAttachedToWindow()) {
            if (strip.getParent() != null) detach();
            report(false, "status_bar", parent == null ? "等待可用的状态栏容器" : "等待状态栏挂载");
            return;
        }
        try {
            if (strip.getParent() != parent) {
                detach();
                changingSurface = true;
                parent.addView(strip, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.LEFT));
                statusHost = parent;
                parent.getViewTreeObserver().addOnPreDrawListener(statusPosition);
                changingSurface = false;
            }
            statusAnchor = anchor;
            attachedMode = "status_bar";
            positionStatusBar();
            report(strip.isAttachedToWindow(), "status_bar", "已挂载到状态栏；多行内容受状态栏高度限制");
            startTick();
        } catch (RuntimeException error) {
            changingSurface = false;
            detach();
            report(false, "status_bar", "状态栏挂载失败: " + error.getClass().getSimpleName());
            scheduleRetry();
        }
    }

    private void positionStatusBar() {
        if (statusHost == null || statusAnchor == null || strip == null) return;
        Monitor.DisplayProfile profile = renderedProfile();
        FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) strip.getLayoutParams();
        int left = -statusHost.getPaddingLeft();
        int right = -statusHost.getPaddingRight();
        if (params.leftMargin != left || params.rightMargin != right) {
            params.leftMargin = left;
            params.rightMargin = right;
            strip.setLayoutParams(params);
        }
        statusAnchor.getLocationInWindow(statusLocation);
        int anchorTop = statusLocation[1] + statusAnchor.getPaddingTop();
        statusHost.getLocationInWindow(statusLocation);
        int hostTop = statusLocation[1] + statusHost.getPaddingTop();
        float alpha = statusAnchor.isShown() ? 1f : 0f;
        for (View view = statusAnchor; view != statusHost && view != null;
                view = view.getParent() instanceof View ? (View) view.getParent() : null) {
            alpha *= view.getAlpha();
        }
        strip.setAlpha(alpha);
        strip.setTranslationY(anchorTop - hostTop + dp(profile.getOffsetYDp()));
    }

    private View statusAnchor() {
        if (statusBarRoot == null) return null;
        int id = statusBarRoot.getResources().getIdentifier("status_bar", "id", "com.android.systemui");
        View named = id == 0 ? null : statusBarRoot.findViewById(id);
        return named instanceof FrameLayout ? named : statusBarRoot;
    }

    private static FrameLayout statusFrame(View anchor) {
        FrameLayout host = null;
        // The inner status bar reserves space for the clock, icons and cutout.
        for (View view = anchor; view != null;
                view = view.getParent() instanceof View ? (View) view.getParent() : null) {
            if (view instanceof FrameLayout) host = (FrameLayout) view;
        }
        return host;
    }

    private void attachOverlay() {
        if ("overlay".equals(attachedMode) && strip.isAttachedToWindow() && overlayParams != null) {
            Monitor.DisplayProfile profile = renderedProfile();
            int y = dp(profile.getOffsetYDp());
            try {
                if (y != overlayParams.y) {
                    overlayParams.y = y;
                    windows.updateViewLayout(strip, overlayParams);
                }
                report(true, "overlay", overlayDescription());
                return;
            } catch (RuntimeException error) { detach(); }
        }
        if (retryPending) return;
        detach();
        if (windows == null) { report(false, "overlay", "WindowManager 不可用"); scheduleRetry(); return; }
        RuntimeException failure = null;
        // SystemUI-owned status-bar sub-panel is trusted by Settings and does
        // not trigger Android's "screen overlay" tap protection. Keep 2038 as
        // a compatibility fallback for ROMs that reject the system-panel type.
        for (int type : new int[] {2024, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY}) {
            WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                            | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                    PixelFormat.TRANSLUCENT);
            params.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            Monitor.DisplayProfile profile = renderedProfile();
            params.y = dp(profile.getOffsetYDp());
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
                params.setFitInsetsTypes(0);
            } else {
                params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            }
            params.setTitle("StariM RS");
            strip.setTranslationY(0);
            strip.setAlpha(1f);
            try {
                changingSurface = true;
                windows.addView(strip, params);
                changingSurface = false;
                overlayParams = params;
                overlayType = type;
                attachedMode = "overlay";
                retries = 0;
                report(strip.isAttachedToWindow(), "overlay", overlayDescription());
                startTick();
                return;
            } catch (RuntimeException error) {
                changingSurface = false;
                failure = error;
                try { windows.removeViewImmediate(strip); } catch (RuntimeException ignored) {}
            }
        }
        report(false, "overlay", "悬浮窗挂载失败: " + (failure == null ? "未知错误" : failure.getClass().getSimpleName()));
        scheduleRetry();
    }

    private String overlayDescription() { return overlayType == WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY ? "已挂载悬浮窗 (2038)" : "已挂载 SystemUI 面板窗口 (2024)"; }

    private void detach() {
        main.removeCallbacks(tick);
        if (statusHost != null) {
            statusHost.getViewTreeObserver().removeOnPreDrawListener(statusPosition);
            statusHost = null;
            statusAnchor = null;
        }
        if (strip == null) return;
        changingSurface = true;
        try {
            if ("overlay".equals(attachedMode)) {
                if (windows != null) windows.removeViewImmediate(strip);
            } else if (strip.getParent() instanceof ViewGroup) ((ViewGroup) strip.getParent()).removeView(strip);
        } catch (RuntimeException error) { Log.w("StariNext", "Removing host surface", error); }
        finally {
            changingSurface = false;
            attachedMode = "none";
            overlayParams = null;
        }
    }

    private void startTick() {
        main.removeCallbacks(tick);
        if (strip != null && strip.isAttachedToWindow()) main.postDelayed(tick, 1000);
    }

    private void applyTint() {
        if (strip != null && config != null) strip.tint(config.getAutoTint() ? systemTint : config.getTextColor());
    }

    private void report(boolean attached, String mode, String detail) {
        String signature = attached + "|" + mode + "|" + detail;
        if (signature.equals(lastReport)) return;
        lastReport = signature;
        DiagnosticLog.event("SystemUI", "attached=" + attached + " mode=" + mode + " " + detail);
        Monitor.HostReport.Builder builder = Monitor.HostReport.newBuilder().setAttached(attached).setMode(mode).setDetail(detail)
                .setVersion(BuildConfig.VERSION_NAME + "+" + BuildConfig.VERSION_CODE)
                .setBoottimeMs(SystemClock.elapsedRealtime());
        if (fps != null) builder.setFps(fps);
        hostReport = builder.build();
        connection.setReport(hostReport);
    }

    private void onFps(Monitor.Sample sample) {
        fps = sample;
        hostReport = hostReport.toBuilder().setFps(sample).setBoottimeMs(SystemClock.elapsedRealtime()).build();
        connection.setReport(hostReport);
    }

    private void scheduleRetry() {
        if (retryPending) return;
        retryPending = true;
        main.postDelayed(retry, Math.min(60000, 1000L << Math.min(retries++, 6)));
    }
    private void resetRetry() { retries = 0; retryPending = false; main.removeCallbacks(retry); }
    private boolean isLandscape() { return context.getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE; }
    private int dp(float value) { return Math.round(value * context.getResources().getDisplayMetrics().density); }

    @Override public void close() {
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post(this::close); return; }
        main.removeCallbacksAndMessages(null);
        if (statusBarRoot != null) statusBarRoot.removeOnAttachStateChangeListener(statusListener);
        statusBarRoot = null;
        detach();
        if (started) {
            try { context.unregisterReceiver(environment); } catch (IllegalArgumentException ignored) {}
        }
        started = false;
        fpsProbe.close();
        connection.close();
    }
}
