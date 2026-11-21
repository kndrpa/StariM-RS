package io.stari.monitor.next.ui

import android.app.Application
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.stari.monitor.next.data.MonitorRepository
import io.stari.monitor.next.diagnostics.DiagnosticBundle
import io.stari.monitor.next.diagnostics.DiagnosticLog
import io.stari.monitor.next.layout.DisplayProfiles
import io.stari.monitor.next.protocol.Monitor
import io.stari.monitor.next.root.RootBackendManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.io.File

class MonitorViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = MonitorRepository(viewModelScope, application)
    val state = repository.state
    val connection = repository.connection
    private val changes = Channel<suspend () -> Unit>(Channel.BUFFERED)
    private val _diagnosticBusy = MutableStateFlow(false)
    val diagnosticBusy = _diagnosticBusy.asStateFlow()
    val supportsPreview = Build.HARDWARE in setOf("ranchu", "goldfish") ||
        Build.PRODUCT.startsWith("sdk_gphone") || Build.FINGERPRINT.startsWith("generic/")
    private val _preview = MutableStateFlow<Monitor.Configuration?>(null)
    val preview = _preview.asStateFlow()
    private val _layoutPreview = MutableStateFlow<Monitor.LayoutPreview?>(null)
    val layoutPreview = _layoutPreview.asStateFlow()
    private val pendingLayout = Channel<Monitor.LayoutPreview>(Channel.CONFLATED)
    private var layoutGeneration = 0L
    private var remotePreview = false
    private var previousPreview: Monitor.Configuration? = null
    private val defaults by lazy {
        getApplication<Application>().assets.open("preview-state.pb").use {
            Monitor.Response.parseFrom(it).state.config
        }
    }
    var pendingDiagnostic: File? = null
    var pendingBackup: String? = null

    init {
        viewModelScope.launch {
            for (layout in pendingLayout) {
                try { repository.sendLayoutPreview(layout) }
                catch (_: TimeoutCancellationException) { }
                catch (e: CancellationException) { throw e }
                catch (_: IOException) { } // The final save reports connection and validation failures.
                delay(24)
            }
        }
        viewModelScope.launch {
            for (action in changes) {
                try { action() }
                catch (e: TimeoutCancellationException) { repository.notice("等待后端连接超时，请检查模块状态") }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { DiagnosticLog.error("app", "Operation failed", e); repository.notice(e.message ?: "操作失败") }
            }
        }
    }

    fun start() = repository.start()
    fun stop() { cancelLayoutPreview(); repository.stop() }
    fun showDashboard(show: Boolean) = repository.dashboardVisible(show)
    fun clearNotice() = repository.notice(null)
    fun notice(message: String) = repository.notice(message)
    fun setPreview(enabled: Boolean) {
        if (!supportsPreview || (_preview.value != null) == enabled) return
        cancelLayoutPreview()
        if (enabled) _preview.value = previousPreview ?: defaults
        else {
            previousPreview = _preview.value
            _preview.value = null
        }
    }
    fun refresh() = enqueue { repository.refresh() }
    fun retry() = repository.retry()
    fun diagnostics(ready: (File) -> Unit) {
        if (_diagnosticBusy.value) return
        _diagnosticBusy.value = true
        val capturedState = state.value
        val capturedConnection = connection.value
        viewModelScope.launch {
            try {
                val archive = withContext(Dispatchers.IO) { DiagnosticBundle.create(getApplication(), capturedState, capturedConnection) }
                ready(archive)
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) { DiagnosticLog.error("diagnostic", "Export failed", error); notice(error.message ?: "日志导出失败") }
            finally { _diagnosticBusy.value = false }
        }
    }
    fun change(transform: Monitor.Configuration.Builder.() -> Unit) {
        val local = _preview.value
        if (local != null) _preview.value = local.toBuilder().apply(transform).build()
        else enqueue { repository.update { current -> current.toBuilder().apply(transform).build() } }
    }
    fun changeItem(id: String, transform: Monitor.Item.Builder.() -> Unit) = change {
        val index = itemsList.indexOfFirst { it.id == id }
        if (index >= 0) setItems(index, getItems(index).toBuilder().apply(transform))
    }
    fun changeProfile(landscape: Boolean, transform: Monitor.DisplayProfile.Builder.() -> Unit) = change {
        applyProfileEdit(landscape, transform)
    }

    private fun Monitor.Configuration.Builder.applyProfileEdit(landscape: Boolean, transform: Monitor.DisplayProfile.Builder.() -> Unit) {
        val updated = DisplayProfiles.stored(build(), landscape).toBuilder().apply(transform)
        if (landscape) setLandscapeProfile(updated) else setPortraitProfile(updated)
    }

    fun previewProfile(landscape: Boolean, transform: Monitor.DisplayProfile.Builder.() -> Unit) {
        val local = _preview.value
        val state = if (local == null) repository.state.value.snapshot ?: return else null
        val config = local ?: state!!.config
        val update = Monitor.LayoutPreview.newBuilder().setLandscape(landscape)
            .setProfile(DisplayProfiles.stored(config, landscape).toBuilder().apply(transform))
        layoutGeneration++
        if (local != null) _layoutPreview.value = update.build()
        else {
            remotePreview = true
            pendingLayout.trySend(update.setRevision(state!!.revision).build())
        }
    }

    fun finishProfileEdit(landscape: Boolean, transform: Monitor.DisplayProfile.Builder.() -> Unit) {
        if (_preview.value != null) {
            changeProfile(landscape, transform)
            cancelLayoutPreview()
            return
        }
        val generation = layoutGeneration
        val clearWhenDone = { if (generation == layoutGeneration) cancelLayoutPreview() }
        enqueue(onRejected = clearWhenDone) {
            try { repository.update { it.toBuilder().apply { applyProfileEdit(landscape, transform) }.build() } }
            finally { clearWhenDone() }
        }
    }

    fun cancelLayoutPreview() {
        layoutGeneration++
        _layoutPreview.value = null
        if (remotePreview) {
            remotePreview = false
            pendingLayout.trySend(Monitor.LayoutPreview.getDefaultInstance())
        }
    }
    fun copyProfile(landscape: Boolean) = change { DisplayProfiles.copyFromOther(this, landscape) }
    fun changeProfileItem(landscape: Boolean, id: String, transform: Monitor.ItemLayout.Builder.() -> Unit) =
        changeProfile(landscape) {
            val index = itemsList.indexOfFirst { it.id == id }
            if (index >= 0) setItems(index, getItems(index).toBuilder().apply(transform).build())
        }
    fun reorderProfile(landscape: Boolean, ids: List<String>, settled: () -> Unit) {
        fun reorder(config: Monitor.Configuration): Monitor.Configuration {
            val profile = DisplayProfiles.stored(config, landscape).toBuilder()
            DisplayProfiles.reorder(profile, ids)
            return config.toBuilder().apply {
                if (landscape) setLandscapeProfile(profile) else setPortraitProfile(profile)
            }.build()
        }
        val local = _preview.value
        if (local != null) {
            _preview.value = reorder(local)
            settled()
        } else enqueue(onRejected = settled) {
            try {
                repository.update(::reorder)
            } finally {
                settled()
            }
        }
    }
    fun resetProfile(landscape: Boolean) = change {
        val profile = DisplayProfiles.stored(defaults, landscape)
        if (landscape) setLandscapeProfile(profile) else setPortraitProfile(profile)
    }
    fun resetProfileItem(landscape: Boolean, id: String) = change {
        val config = build()
        if (id == "gpu") setGpuBarColored(defaults.gpuBarColored)
        val index = itemsList.indexOfFirst { it.id == id }
        if (index >= 0) defaults.itemsList.firstOrNull { it.id == id }?.let { item ->
            setItems(index, getItems(index).toBuilder().setLabel(item.label).setLabelSp(item.labelSp)
                .setValueSp(item.valueSp).setIntervalMs(item.intervalMs)
                .setDecimals(item.decimals).setUnit(item.unit))
        }
        val profileDefaults = DisplayProfiles.stored(defaults, landscape)
        val updated = DisplayProfiles.resetItem(DisplayProfiles.stored(config, landscape), profileDefaults, id)
        if (landscape) setLandscapeProfile(updated) else setPortraitProfile(updated)
    }

    fun reset() {
        if (_preview.value != null) _preview.value = defaults
        else enqueue { repository.reset() }
    }
    fun restartSystemUi() = enqueue {
        withContext(Dispatchers.IO) { RootBackendManager.connect(getApplication(), false).restartSystemUi() }
    }
    fun importConfig(json: String) = enqueue {
        if (withTimeoutOrNull(20_000) { connection.first { it.connected } } == null) {
            throw IOException("连接超时，请检查 Root 授权后重试")
        }
        repository.importConfig(json)
    }
    fun exportConfig(write: suspend (String) -> Unit) = enqueue {
        write(repository.exportConfig())
    }
    private fun enqueue(onRejected: () -> Unit = {}, action: suspend () -> Unit) {
        if (changes.trySend(action).isFailure) {
            onRejected()
            repository.notice("操作过于频繁，请稍后重试")
        }
    }
    override fun onCleared() { repository.stop() }
}
