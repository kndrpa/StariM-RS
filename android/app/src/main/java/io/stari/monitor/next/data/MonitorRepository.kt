package io.stari.monitor.next.data

import android.os.SystemClock
import android.content.Context
import io.stari.monitor.next.diagnostics.DiagnosticLog
import io.stari.monitor.next.protocol.Monitor
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class MonitorState(
    val snapshot: Monitor.State? = null,
    val samples: Map<String, Monitor.Sample> = emptyMap(),
    val host: Monitor.HostReport? = null,
    val receivedAt: Long = 0,
    val sequence: Long = 0,
)

class MonitorRepository(private val scope: CoroutineScope, context: Context) {
    private val client = DaemonClient(scope, context.applicationContext, ::accept)
    val connection = client.connection
    private val _state = MutableStateFlow(MonitorState())
    val state = _state.asStateFlow()
    private var subscriptionJob: Job? = null
    private var foreground = false
    private var dashboardMetrics = emptySet<String>()
    private var diagnosticsVisible = false
    private var diagnosticMetrics = emptySet<String>()

    init {
        scope.launch {
            connection.collectLatest { status ->
                if (status.connected && foreground) renewSubscription()
            }
        }
    }

    fun start() { foreground = true; client.start() }
    fun retry() { if (foreground) client.retry() }
    fun stop() { foreground = false; subscriptionJob?.cancel(); client.stop() }
    fun setVisibleReadings(home: Set<String>, diagnostics: Boolean, selected: Set<String>) {
        val wanted = if (diagnostics) selected else emptySet()
        if (dashboardMetrics == home && diagnosticsVisible == diagnostics && diagnosticMetrics == wanted) return
        dashboardMetrics = home
        diagnosticsVisible = diagnostics
        diagnosticMetrics = wanted
        if (connection.value.connected && foreground) renewSubscription()
    }

    private fun visibleDemand(config: Monitor.Configuration?): Map<String, Int> = buildMap {
        if (config != null) for (item in config.itemsList) {
            if (item.id in diagnosticMetrics || (config.homeEnabled && item.id in dashboardMetrics)) {
                put(item.id, item.intervalMs.coerceAtLeast(250))
            }
        }
    }

    private fun renewSubscription() {
        subscriptionJob?.cancel()
        val demands = visibleDemand(_state.value.snapshot?.config)
        val active = diagnosticsVisible || demands.isNotEmpty()
        val subscription = Monitor.Subscription.newBuilder().setActive(active)
            .setObserveSamples(diagnosticsVisible).setLeaseMs(30_000).apply {
            for ((id, interval) in demands) {
                addDemands(Monitor.Demand.newBuilder().setMetricId(id).setIntervalMs(interval))
            }
        }.build()
        subscriptionJob = scope.launch {
            while (isActive && foreground && connection.value.connected) {
                try {
                    client.request(Monitor.Request.newBuilder().setSubscribe(subscription))
                    if (!active) break
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { DiagnosticLog.error("subscription", "App subscription failed", e) }
                delay(10_000)
            }
        }
    }

    private fun accept(response: Monitor.Response) {
        when (response.bodyCase) {
            Monitor.Response.BodyCase.STATE -> {
                val incoming = response.state
                if (incoming.protocolVersion != ProtocolFrames.VERSION) return
                val old = _state.value
                val previous = old.snapshot
                val sameSession = previous != null && previous.sessionId == incoming.sessionId
                if (sameSession && incoming.revision < previous.revision) return
                val changedDemand = (dashboardMetrics.isNotEmpty() || diagnosticMetrics.isNotEmpty()) &&
                    (!sameSession || previous.revision != incoming.revision) &&
                    visibleDemand(previous?.config) != visibleDemand(incoming.config)
                _state.value = old.copy(snapshot = incoming, samples = incoming.samplesList.associateBy { it.metricId },
                    host = incoming.hostReport.takeIf { incoming.hasHostReport() }, receivedAt = SystemClock.elapsedRealtime(),
                    sequence = if (sameSession) old.sequence else 0)
                if (changedDemand && foreground && connection.value.connected) renewSubscription()
            }
            Monitor.Response.BodyCase.TELEMETRY -> {
                val telemetry = response.telemetry
                val old = _state.value
                if (telemetry.sessionId != old.snapshot?.sessionId || telemetry.sequence <= old.sequence) return
                val samples = if (telemetry.samplesCount == 0) old.samples else LinkedHashMap(old.samples).apply {
                    for (sample in telemetry.samplesList) put(sample.metricId, sample)
                }
                _state.value = old.copy(samples = samples,
                    sequence = telemetry.sequence, receivedAt = SystemClock.elapsedRealtime())
            }
            Monitor.Response.BodyCase.HOST_REPORT -> _state.value = _state.value.copy(host = response.hostReport)
            else -> Unit
        }
    }

    suspend fun refresh() { client.request(Monitor.Request.newBuilder().setGetState(true)) }

    suspend fun fpsCapture(action: Monitor.FpsCaptureAction,
        options: Monitor.CaptureOptions? = null): Monitor.FpsCapture {
        val request = Monitor.Request.newBuilder().setFpsCapture(action)
        options?.let { request.setCaptureOptions(it) }
        val response = client.request(request)
        if (!response.hasFpsCapture()) throw IOException("后端未返回帧率记录")
        val capture = response.fpsCapture
        if (action != Monitor.FpsCaptureAction.FPS_CAPTURE_GET || capture.nextOffset == 0) return capture
        val combined = capture.toBuilder()
        var offset = capture.nextOffset
        while (offset != 0) {
            val cursor = Monitor.CaptureCursor.newBuilder()
                .setStartedBoottimeMs(capture.startedBoottimeMs).setOffset(offset)
            val page = client.request(Monitor.Request.newBuilder().setFpsCapture(action).setCaptureCursor(cursor))
            if (!page.hasFpsCapture()) throw IOException("后端未返回帧率记录")
            val next = page.fpsCapture
            if (next.nextOffset != 0 && next.nextOffset <= offset) throw IOException("帧率记录分页无效")
            combined.addAllPoints(next.pointsList)
                .setActive(next.active).setSkippedPoints(next.skippedPoints).setStoppedBoottimeMs(next.stoppedBoottimeMs)
            offset = next.nextOffset
        }
        return combined.clearNextOffset().build()
    }

    suspend fun sendLayoutPreview(preview: Monitor.LayoutPreview) {
        if (connection.value.connected) client.request(Monitor.Request.newBuilder().setLayoutPreview(preview))
    }

    suspend fun update(transform: (Monitor.Configuration) -> Monitor.Configuration) {
        val current = _state.value.snapshot ?: throw IOException("等待后端读取配置")
        val changed = transform(current.config)
        if (changed == current.config) return
        submitConfig(Monitor.Request.newBuilder().setSetConfig(Monitor.ConfigChange.newBuilder()
            .setExpectedRevision(current.revision).setConfig(changed)))
    }

    private suspend fun submitConfig(request: Monitor.Request.Builder) {
        try {
            client.request(request)
        } catch (e: BackendException) {
            if (e.code == "REVISION_CONFLICT") {
                refresh()
                throw IOException("设置已更新，请重新修改")
            }
            throw e
        }
    }

    private fun observedRevision(observed: Monitor.State?): Long {
        val current = _state.value.snapshot ?: throw IOException("等待后端读取配置")
        if (observed == null || observed.sessionId != current.sessionId || observed.revision != current.revision) {
            throw IOException("监视器配置已更新，请重新确认后再试")
        }
        return observed.revision
    }
    suspend fun reset(observed: Monitor.State?) {
        submitConfig(Monitor.Request.newBuilder().setResetConfig(true).setExpectedRevision(observedRevision(observed)))
    }
    suspend fun restoreConfig(observed: Monitor.State?) {
        submitConfig(Monitor.Request.newBuilder().setRestoreConfig(true).setExpectedRevision(observedRevision(observed)))
    }
    suspend fun exportConfig(): String {
        val response = client.request(Monitor.Request.newBuilder().setExportConfig(true))
        if (!response.hasExportedConfig()) throw IOException("后端未返回配置备份")
        return response.exportedConfig
    }
    suspend fun importConfig(json: String, observed: Monitor.State?) {
        submitConfig(Monitor.Request.newBuilder().setImportConfig(json).setExpectedRevision(observedRevision(observed)))
    }
}
