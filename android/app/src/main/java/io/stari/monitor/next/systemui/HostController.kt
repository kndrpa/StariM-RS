package io.stari.monitor.next.systemui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.core.view.doOnAttach
import io.stari.monitor.next.BuildConfig
import io.stari.monitor.next.diagnostics.DiagnosticLog
import io.stari.monitor.next.layout.DisplayProfiles
import io.stari.monitor.next.layout.DisplaySlot
import io.stari.monitor.next.layout.customTextColor
import io.stari.monitor.next.protocol.Monitor
import io.stari.monitor.next.root.IRootBackend
import io.stari.monitor.next.ui.MetricFormat
import kotlin.math.roundToInt

/** Owns the lifecycle of the monitor, its active window, and the corresponding subscription. */
internal class HostController(private val context: Context, private val reloadToken: String) :
    DaemonConnection.Listener, AutoCloseable {
    private val main = Handler(Looper.getMainLooper())
    private val windows = context.getSystemService(WindowManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)
    private val samples = mutableMapOf<String, Monitor.Sample>()
    private val fpsProbe = TaskFpsProbe(context, ::onFps)
    private val connection = DaemonConnection(context, this)
    private var config: Monitor.Configuration? = null
    private var layoutPreview: Monitor.LayoutPreview? = null
    private var layout: HostDisplayState? = null
    private var configRevision = 0L
    private var demand = Monitor.Subscription.getDefaultInstance()
    private var session = ""
    private var hostReport = Monitor.HostReport.getDefaultInstance()
    private var lastForeground = Monitor.ForegroundTask.getDefaultInstance()
    private var transitionAt = 0L
    private var taskTransitionAt = 0L
    private var remoteFpsRequested = false
    private var fpsCaptureActive = false
    private var fpsCaptureDeadline = 0L

    private var monitor: MonitorStrip? = null
    private var freeMonitor: MonitorStrip? = null
    private var freeOverlay: AttachedOverlay? = null
    private var statusBarRoot: View? = null
    private var panelScene = Monitor.PanelScene.NORMAL
    private var panelRoot: View? = null
    private var panelMountFailed = false
    private var statusBar: AttachedStatusBar? = null
    private var overlay: AttachedOverlay? = null
    private var changingWindow = false
    private var lastReport = ""
    private var backend: IRootBackend? = null
    private val connected get() = backend != null
    private var started = false
    private var receiverRegistered = false
    private var closed = false
    private var landscape = isLandscape()
    private var charging = false
    private var retryPending = false
    private var retries = 0
    private var systemTint = -1
    private var lastTimelineReport = 0L

    private val retry = Runnable {
        retryPending = false
        reconcile()
    }
    private val tick = object : Runnable {
        override fun run() {
            val view = monitor ?: return
            if (closed || !view.isAttachedToWindow) return
            updateMonitors()
            val now = SystemClock.elapsedRealtime()
            val visibleCount = visibleMonitor(view)?.displayedItems().orEmpty().size +
                visibleMonitor(freeMonitor)?.displayedItems().orEmpty().size
            if (hostReport.hasDisplay() && visibleCount != hostReport.display.displayedItemsCount) {
                report(hostReport.attached, hostReport.mode, hostReport.detail)
            }
            if (connected && localFpsRequested() && now - lastTimelineReport >= 5_000) {
                lastTimelineReport = now
                val actual = displayedFps()
                val reported = hostReport.display.takeIf { it.hasDisplayedFps() }?.displayedFps
                if (actual != reported) setHostReport(hostReport.toBuilder().setBoottimeMs(now))
            }
            main.postDelayed(this, 1000)
        }
    }
    private val statusListener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = reconcile()

        override fun onViewDetachedFromWindow(view: View) {
            if (statusBar != null && layout?.slot?.isPanel != true) detach()
            main.post(::reconcile)
        }
    }
    private val panelListener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) {
            panelMountFailed = false
            resolveLayout()
            reconcile()
        }

        override fun onViewDetachedFromWindow(view: View) {
            main.post {
                resolveLayout()
                reconcile()
            }
        }
    }
    private val monitorListener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) {
            startTick()
            main.post(::reconcile)
        }

        override fun onViewDetachedFromWindow(view: View) {
            main.removeCallbacks(tick)
            if (!changingWindow) main.post(::reconcile)
        }
    }
    private val environment = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_BATTERY_CHANGED -> {
                    val next = isCharging(intent)
                    if (charging == next) return
                    charging = next
                    resolveLayout()
                }
                Intent.ACTION_CONFIGURATION_CHANGED -> {
                    landscape = isLandscape()
                    panelMountFailed = false
                    resolveLayout()
                    resetRetry()
                }
                else -> resetRetry()
            }
            reconcile()
        }
    }

    fun start() {
        if (started || closed) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_CONFIGURATION_CHANGED)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_BATTERY_CHANGED)
        }
        val battery = context.registerReceiver(environment, filter, Context.RECEIVER_NOT_EXPORTED)
        receiverRegistered = true
        charging = isCharging(battery)
        started = true
        report(false, "none", "等待后端配置")
        connection.start()
    }

    fun setStatusBarRoot(root: View?) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { setStatusBarRoot(root) }
            return
        }
        if (closed || statusBarRoot === root) return
        statusBarRoot?.removeOnAttachStateChangeListener(statusListener)
        if (statusBar != null && layout?.slot?.isPanel != true) detach()
        statusBarRoot = root
        root?.addOnAttachStateChangeListener(statusListener)
        resetRetry()
        reconcile()
    }

    fun getReloadStatusBarRoot(): View? = statusBarRoot

    fun setPanel(scene: Monitor.PanelScene, root: View?) {
        if (closed || (panelScene == scene && panelRoot === root)) return
        panelRoot?.removeOnAttachStateChangeListener(panelListener)
        panelScene = scene
        panelRoot = root
        panelMountFailed = false
        panelRoot?.addOnAttachStateChangeListener(panelListener)
        resetRetry()
        resolveLayout()
        reconcile()
    }

    fun setTint(color: Int) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { setTint(color) }
            return
        }
        if (closed || systemTint == color) return
        systemTint = color
        applyTint()
    }

    override fun onState(state: Monitor.State) {
        remoteFpsRequested = state.hostFpsRequested
        fpsCaptureActive = state.fpsCaptureActive && (state.captureContent == Monitor.CaptureContent.CAPTURE_ALL ||
            state.captureContent == Monitor.CaptureContent.CAPTURE_FPS_ONLY)
        fpsCaptureDeadline = state.fpsCaptureDeadlineBoottimeMs
        val sessionChanged = session != state.sessionId
        val dropPreview = layoutPreview != null && (sessionChanged || configRevision != state.revision)
        if (dropPreview) layoutPreview = null
        session = state.sessionId
        configRevision = state.revision
        val configChanged = state.hasConfig() && config != state.config
        if (state.hasConfig() && (configChanged || sessionChanged)) {
            if (config?.fpsSource != state.config.fpsSource || sessionChanged) {
                lastForeground = Monitor.ForegroundTask.getDefaultInstance()
                transitionAt = 0
                taskTransitionAt = 0
                hostReport = hostReport.toBuilder().clearFps().clearForeground()
                    .clearCaptureTaskFps().clearCaptureScreenFps().build()
            }
            config = state.config
            resetRetry()
        }
        samples.clear()
        for (sample in state.samplesList) acceptSample(sample)
        fpsProbe.updateRootPanel(samples["fps"])
        if (configChanged || dropPreview) resolveLayout()
        reconcile()
    }

    override fun onLayoutPreview(preview: Monitor.LayoutPreview) {
        if (config == null || preview.revision != configRevision) return
        layoutPreview = preview.takeIf { it.hasProfile() }
        layout?.updatePreview(layoutPreview)
        reconcile()
    }

    override fun onTelemetry(data: Monitor.Telemetry) {
        if (session != data.sessionId) return
        for (sample in data.samplesList) {
            acceptSample(sample)
            if (sample.metricId == "fps") fpsProbe.updateRootPanel(sample)
        }
        updateMonitors()
    }

    private fun acceptSample(sample: Monitor.Sample) {
        if (sample.metricId != "fps" || matchesCurrentForeground(sample)) samples[sample.metricId] = sample
    }

    override fun onConnection(backend: IRootBackend?, detail: String) {
        this.backend = backend
        DiagnosticLog.event("SystemUI", "connected=" + connected + " " + detail)
        if (connected) {
            lastReport = ""
            resetRetry()
        } else {
            remoteFpsRequested = false
            fpsCaptureActive = false
            fpsCaptureDeadline = 0
            fpsProbe.updateRootPanel(null)
            layoutPreview = null
            resolveLayout()
        }
        reconcile()
    }

    private fun resolveLayout() {
        layout = config?.let {
            val slot = DisplaySlot(landscape, panelScene)
            val hidden = DisplayProfiles.panel(it, slot.activeLayout).mode == Monitor.PanelMode.HIDDEN
            val scene = if (hidden || panelContainer() != null) panelScene else Monitor.PanelScene.NORMAL
            HostDisplayState.resolve(it, layoutPreview, landscape, charging, scene)
        }
    }

    private fun panelContainer(): FrameLayout? =
        panelRoot?.let(AttachedStatusBar::container)?.takeIf { it.isAttachedToWindow && !panelMountFailed }

    private fun reconcile() {
        if (closed || !started || changingWindow) return
        val current = layout
        val hidden = current?.hiddenReason(power?.isInteractive != false)
        if (current == null || hidden != null) {
            detach()
            updateDemand(null)
            val stillAttached = hasAttachedMonitor()
            report(stillAttached, current?.mode ?: "none",
                if (stillAttached) "监视条卸载失败" else hidden ?: "等待后端配置")
            return
        }

        val view = monitor ?: MonitorStrip(context).also {
            it.addOnAttachStateChangeListener(monitorListener)
            monitor = it
        }
        view.configure(current.configuration, current.renderedProfile)
        applyTint()
        val offsetPx = (current.renderedProfile.offsetYDp * view.resources.displayMetrics.density).roundToInt()
        val panel = if (current.slot.isPanel) panelContainer() else null
        val mountedInView = panel != null || current.mode == "status_bar"
        val detail = if (mountedInView) attachStatusBar(view, offsetPx, panel) else attachOverlay(view, offsetPx)
        val attached = view.isAttachedToWindow && if (mountedInView) statusBar != null else overlay != null
        if (panel != null && !attached && retryPending) {
            panelMountFailed = true
            resetRetry()
            resolveLayout()
            reconcile()
            return
        }
        val freeUnavailable = if (attached &&
            DisplayProfiles.freeItems(current.configuration, current.renderedProfile).isNotEmpty()
        ) {
            !attachFreeItems(current)
        } else {
            closeFreeItems()
            false
        }
        samples["fps"]?.takeUnless(::matchesCurrentForeground)?.let { samples.remove("fps") }
        updateMonitors()
        updateDemand(current.subscription.takeIf { attached })
        val described = when {
            panel != null -> "${current.slot.label} · $detail"
            panelScene != Monitor.PanelScene.NORMAL ->
                "${DisplaySlot(landscape, panelScene).label}的容器不可用，使用普通布局 · $detail"
            else -> detail
        }
        report(attached, current.mode, if (freeUnavailable) "$described · 自由移动项目挂载失败" else described)
    }

    private fun attachFreeItems(state: HostDisplayState): Boolean {
        val manager = windows ?: return false
        val view = freeMonitor ?: MonitorStrip(context, freePositioned = true).also { freeMonitor = it }
        view.configure(state.configuration, state.renderedProfile)
        view.setHostAlpha(1f)
        applyTint()
        if (freeOverlay != null && view.parent != null) return true
        return try {
            freeOverlay = AttachedOverlay.attach(manager, view, 0, freeItems = true)
            view.doOnAttach { main.post(::reconcile) }
            true
        } catch (error: RuntimeException) {
            Log.w("StariNext", "Free monitor items mount failed", error)
            false
        }
    }

    private fun closeFreeItems() {
        try {
            freeOverlay?.close()
        } catch (error: RuntimeException) {
            if (freeMonitor?.parent != null) {
                freeMonitor?.setHostAlpha(0f)
                Log.w("StariNext", "Removing free monitor items failed", error)
                return
            }
        }
        freeOverlay = null
        freeMonitor = null
    }

    private fun updateMonitors() {
        monitor?.update(samples, connected)
        freeMonitor?.update(samples, connected)
    }

    private fun displayedFps(): Monitor.Sample? =
        visibleMonitor(monitor)?.displayedFps() ?: visibleMonitor(freeMonitor)?.displayedFps()

    private fun visibleMonitor(view: MonitorStrip?): MonitorStrip? =
        view?.takeIf { it.isAttachedToWindow && it.isShown && it.alpha > 0 }

    private fun hasAttachedMonitor(): Boolean =
        monitor?.parent != null || monitor?.isAttachedToWindow == true ||
            freeMonitor?.parent != null || freeMonitor?.isAttachedToWindow == true

    private fun attachStatusBar(view: MonitorStrip, offsetPx: Int, panel: FrameLayout?): String {
        val anchor = panel ?: statusBarRoot?.let(AttachedStatusBar::anchor)
        val container = panel ?: anchor?.let(AttachedStatusBar::container)
        if (anchor == null || container == null || !anchor.isAttachedToWindow) {
            detach()
            return "等待可用的状态栏容器"
        }
        return changeWindow(if (panel == null) "状态栏" else "下拉面板") {
            if (statusBar?.matches(anchor, container) != true) {
                detach()
                check(view.parent == null) { "旧监视条窗口仍挂载" }
                val surface = AttachedStatusBar(view, anchor, container)
                statusBar = surface
                surface.attach()
            }
            statusBar?.positionAt(offsetPx)
            if (panel == null) "已挂载到状态栏，多行内容受状态栏高度限制" else "已挂载到面板"
        }
    }

    private fun attachOverlay(view: MonitorStrip, offsetPx: Int): String {
        val manager = windows ?: run {
            detach()
            return "WindowManager 不可用"
        }
        return changeWindow("悬浮窗") {
            val surface = overlay?.takeIf { view.parent != null } ?: run {
                detach()
                check(view.parent == null) { "旧监视条窗口仍挂载" }
                AttachedOverlay.attach(manager, view, offsetPx).also { overlay = it }
            }
            surface.positionAt(offsetPx)
            surface.detail
        }
    }

    private fun changeWindow(name: String, attach: () -> String): String {
        if (retryPending) return "等待重试" + name
        changingWindow = true
        return try {
            attach().also { retries = 0 }
        } catch (error: RuntimeException) {
            detach()
            scheduleRetry()
            Log.w("StariNext", "SystemUI monitor mount failed", error)
            name + "挂载失败，" + error.javaClass.simpleName
        } finally {
            changingWindow = false
        }
    }

    private fun detach() {
        val wasChanging = changingWindow
        changingWindow = true
        try {
            closeFreeItems()
            statusBar?.close()
            statusBar = null
            overlay?.close()
            overlay = null
        } catch (error: RuntimeException) {
            val view = monitor
            if (view?.isAttachedToWindow != true && view?.parent == null) {
                statusBar = null
                overlay = null
            }
            Log.w("StariNext", "Removing SystemUI monitor", error)
        } finally {
            changingWindow = wasChanging
            if (monitor?.isAttachedToWindow != true) main.removeCallbacks(tick)
        }
    }

    private fun updateDemand(request: Monitor.Subscription?) {
        val next = request ?: INACTIVE_SUBSCRIPTION
        if (next != demand) {
            demand = next
            connection.setSubscription(next)
        }
        val source = config?.fpsSource
        fpsProbe.setRequested(
            localFpsRequested() || connected && remoteFpsRequested,
            source == "timestats" || source == "fpsgo",
            source == "panel",
            if (connected && fpsCaptureActive) fpsCaptureDeadline else 0L,
            displayId(),
            backend,
        )
    }

    @Suppress("DEPRECATION")
    private fun displayId(): Int = monitor?.display?.displayId ?: statusBarRoot?.display?.displayId
        ?: windows?.defaultDisplay?.displayId ?: Display.DEFAULT_DISPLAY

    private fun localFpsRequested() = demand.demandsList.any { it.metricId == "fps" }

    private fun onFps(reading: TaskFpsProbe.Reading) {
        if (closed || !started || config == null) return
        val target = reading.foreground
        val taskChanged = lastForeground.taskId != target.taskId || lastForeground.packageName != target.packageName ||
            lastForeground.hasDisplayId() != target.hasDisplayId() || lastForeground.displayId != target.displayId
        if (taskChanged || lastForeground.activity != target.activity || lastForeground.transitionGeneration != target.transitionGeneration) {
            lastForeground = target
            transitionAt = target.boottimeMs
            if (taskChanged) taskTransitionAt = transitionAt
            val previous = samples["fps"]
            if (previous == null || !matchesCurrentForeground(previous)) {
                val continuing = reading.normal?.takeIf {
                    !taskChanged && it.source.startsWith("framework.task:") && matchesCurrentForeground(it) &&
                        MetricFormat.quality(it, 1000, SystemClock.elapsedRealtime()) == Monitor.Quality.VALID
                }
                if (continuing != null) samples["fps"] = continuing else samples.remove("fps")
                if (previous != continuing) updateMonitors()
            }
        }
        setHostReport(hostReport.toBuilder().setForeground(reading.foreground)
            .setBoottimeMs(SystemClock.elapsedRealtime()).clearFps().clearCaptureTaskFps().clearCaptureScreenFps()
            .apply {
                reading.normal?.let(::setFps)
                reading.captureTask?.let(::setCaptureTaskFps)
                reading.captureScreen?.let(::setCaptureScreenFps)
            })
    }

    private fun matchesCurrentForeground(sample: Monitor.Sample): Boolean {
        val source = sample.source
        val panel = source.startsWith("panel:")
        if (config?.fpsSource == "panel") {
            if (panel) return displayId() == Display.DEFAULT_DISPLAY
            return sample.quality != Monitor.Quality.VALID
        }
        if (panel) return false
        if (sample.quality == Monitor.Quality.VALID) {
            val expectedPrefix = when (config?.fpsSource) {
                "task" -> "framework.task"
                "timestats" -> "surfaceflinger."
                "fpsgo" -> "mtk.fpsgo"
                else -> null
            }
            if (expectedPrefix != null && !source.startsWith(expectedPrefix)) return false
        }
        if (lastForeground.packageName.isEmpty()) return sample.quality != Monitor.Quality.VALID
        if (source.startsWith("framework.task:") && sample.quality == Monitor.Quality.VALID) {
            return source == "framework.task:${lastForeground.taskId}:${lastForeground.packageName}" &&
                sample.boottimeMs >= taskTransitionAt
        }
        return sample.boottimeMs >= transitionAt &&
            (sample.text.isEmpty() || sample.text == lastForeground.packageName)
    }

    private fun report(attached: Boolean, mode: String, detail: String) {
        val signature = attached.toString() + "|" + mode + "|" + detail
        val visibleStrip = visibleMonitor(monitor).takeIf { attached }
        val visibleFree = visibleMonitor(freeMonitor).takeIf { attached }
        val display = Monitor.DisplayReport.newBuilder().setAppliedRevision(configRevision)
            .setCharging(charging).setInteractive(power?.isInteractive != false).setLandscape(landscape)
            .setScene(layout?.slot?.scene ?: Monitor.PanelScene.NORMAL)
            .addAllExpectedItems(layout?.expectedItems.orEmpty())
            .addAllDisplayedItems(visibleStrip?.displayedItems().orEmpty())
            .addAllDisplayedItems(visibleFree?.displayedItems().orEmpty()).build()
        if (signature != lastReport) {
            lastReport = signature
            DiagnosticLog.event("SystemUI", "attached=" + attached + " mode=" + mode + " " + detail)
        } else if (hostReport.hasDisplay() && display.equals(displayWithoutMeasuredFps(hostReport.display)) &&
            hostReport.hasLandscape() == fpsCaptureActive &&
            (!fpsCaptureActive || hostReport.landscape == landscape &&
                hostReport.localFpsRequested == localFpsRequested())
        ) return
        setHostReport(hostReport.toBuilder().setAttached(attached).setMode(mode).setDetail(detail).setDisplay(display)
            .setVersion(BuildConfig.VERSION_NAME + "+" + BuildConfig.VERSION_CODE)
            .setReloadToken(if (layout == null) "" else reloadToken)
            .setBoottimeMs(SystemClock.elapsedRealtime()))
    }

    private fun setHostReport(report: Monitor.HostReport.Builder) {
        val actualFps = if (report.attached) displayedFps() else null
        if (report.hasDisplay()) report.setDisplay(report.display.toBuilder().clearDisplayedFps().apply {
            actualFps?.let(::setDisplayedFps)
        })
        report.clearCaptureDisplayFps().clearLandscape().clearLocalFpsRequested()
        if (connected && fpsCaptureActive) {
            report.setLandscape(landscape).setLocalFpsRequested(localFpsRequested())
            actualFps?.let(report::setCaptureDisplayFps)
        } else {
            report.clearCaptureTaskFps().clearCaptureScreenFps()
        }
        hostReport = report.build()
        connection.setReport(hostReport)
    }

    /** Display FPS is sampled locally and changes independently from layout state. */
    private fun displayWithoutMeasuredFps(display: Monitor.DisplayReport): Monitor.DisplayReport =
        display.toBuilder().clearDisplayedFps().build()

    private fun startTick() {
        main.removeCallbacks(tick)
        if (monitor?.isAttachedToWindow == true) main.postDelayed(tick, 1000)
    }

    private fun applyTint() {
        val current = config ?: return
        val dark = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val tint = current.customTextColor(dark) ?: systemTint
        monitor?.tint(tint, darkTheme = dark)
        freeMonitor?.tint(tint, darkTheme = dark)
    }

    private fun scheduleRetry() {
        if (retryPending || closed) return
        retryPending = true
        main.postDelayed(retry, (1000L shl retries.coerceAtMost(6)).coerceAtMost(60_000L))
        retries++
    }

    private fun resetRetry() {
        retries = 0
        retryPending = false
        main.removeCallbacks(retry)
    }

    private fun isLandscape() = context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    fun detachForReload(): Boolean {
        detach()
        return !hasAttachedMonitor()
    }

    override fun close() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post(::close)
            return
        }
        if (closed) return
        closed = true
        started = false
        main.removeCallbacksAndMessages(null)
        statusBarRoot?.removeOnAttachStateChangeListener(statusListener)
        statusBarRoot = null
        panelRoot?.removeOnAttachStateChangeListener(panelListener)
        panelRoot = null
        monitor?.removeOnAttachStateChangeListener(monitorListener)
        detach()
        try {
            if (receiverRegistered) context.unregisterReceiver(environment)
        } catch (error: IllegalArgumentException) {
            Log.w("StariNext", "Removing SystemUI monitor receiver", error)
        } finally {
            fpsProbe.close()
            connection.close()
        }
    }

    fun awaitStopped(deadline: Long): Boolean =
        fpsProbe.awaitStopped(deadline) && connection.awaitStopped(deadline)

    companion object {
        private val INACTIVE_SUBSCRIPTION = Monitor.Subscription.newBuilder().setLeaseMs(30_000).build()

        private fun isCharging(battery: Intent?): Boolean {
            if (battery == null || battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) == 0) return false
            val status = battery.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
            return status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        }
    }
}
