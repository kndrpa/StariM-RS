package io.stari.monitor.next.data

import android.os.SystemClock
import android.content.Context
import io.stari.monitor.next.layout.DisplayProfiles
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
    val notice: String? = null,
)

class MonitorRepository(private val scope: CoroutineScope, context: Context) {
    private val client = DaemonClient(scope, context.applicationContext, ::accept)
    val connection = client.connection
    private val _state = MutableStateFlow(MonitorState())
    val state = _state.asStateFlow()
    private var subscriptionJob: Job? = null
    private var foreground = false
    private var dashboardVisible = true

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
    fun dashboardVisible(visible: Boolean) {
        dashboardVisible = visible
        if (connection.value.connected && foreground) renewSubscription()
    }

    private fun renewSubscription() {
        subscriptionJob?.cancel()
        subscriptionJob = scope.launch {
            while (isActive && foreground && connection.value.connected) {
                try {
                    val config = _state.value.snapshot?.config
                    val active = dashboardVisible && config?.homeEnabled == true
                    val subscription = Monitor.Subscription.newBuilder().setActive(active).setLeaseMs(30_000)
                    if (active) {
                        config.itemsList.filter { it.id in DisplayProfiles.dashboardMetrics }.forEach {
                            subscription.addDemands(Monitor.Demand.newBuilder().setMetricId(it.id).setIntervalMs(it.intervalMs.coerceAtLeast(250)))
                        }
                    }
                    client.request(Monitor.Request.newBuilder().setSubscribe(subscription))
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { notice(e.message ?: "更新订阅失败") }
                delay(10_000)
            }
        }
    }

    private fun accept(response: Monitor.Response) {
        when (response.bodyCase) {
            Monitor.Response.BodyCase.STATE -> {
                val incoming = response.state
                if (incoming.protocolVersion != 1) return
                val old = _state.value
                if (old.snapshot?.sessionId == incoming.sessionId && incoming.revision < old.snapshot.revision) return
                val previousConfig = old.snapshot?.config
                val changedDemand = previousConfig?.let {
                    it.itemsList != incoming.config.itemsList || it.homeEnabled != incoming.config.homeEnabled
                } ?: true
                _state.value = old.copy(snapshot = incoming, samples = incoming.samplesList.associateBy { it.metricId },
                    host = incoming.hostReport.takeIf { incoming.hasHostReport() }, receivedAt = SystemClock.elapsedRealtime(),
                    sequence = if (old.snapshot?.sessionId == incoming.sessionId) old.sequence else 0)
                if (changedDemand && foreground && connection.value.connected) renewSubscription()
            }
            Monitor.Response.BodyCase.TELEMETRY -> {
                val telemetry = response.telemetry
                val old = _state.value
                if (telemetry.sessionId != old.snapshot?.sessionId || telemetry.sequence <= old.sequence) return
                _state.value = old.copy(samples = old.samples + telemetry.samplesList.associateBy { it.metricId },
                    sequence = telemetry.sequence, receivedAt = SystemClock.elapsedRealtime())
            }
            Monitor.Response.BodyCase.HOST_REPORT -> _state.value = _state.value.copy(host = response.hostReport)
            else -> Unit
        }
    }

    suspend fun refresh() { client.request(Monitor.Request.newBuilder().setGetState(true)) }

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

    suspend fun reset() {
        val current = _state.value.snapshot ?: throw IOException("等待后端读取配置")
        submitConfig(Monitor.Request.newBuilder().setResetConfig(true).setExpectedRevision(current.revision))
    }
    suspend fun exportConfig(): String {
        val response = client.request(Monitor.Request.newBuilder().setExportConfig(true))
        if (!response.hasExportedConfig()) throw IOException("后端未返回配置备份")
        return response.exportedConfig
    }
    suspend fun importConfig(json: String) {
        if (json.toByteArray(Charsets.UTF_8).size > 131_072) throw IOException("备份超过 128 KiB 限制")
        val current = _state.value.snapshot ?: throw IOException("等待后端读取配置")
        submitConfig(Monitor.Request.newBuilder().setImportConfig(json).setExpectedRevision(current.revision))
    }
    fun notice(message: String?) { _state.value = _state.value.copy(notice = message) }
}
