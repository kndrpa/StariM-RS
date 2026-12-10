package io.stari.monitor.next.ui

import android.app.Application
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.stari.monitor.next.data.BackendException
import io.stari.monitor.next.data.MonitorRepository
import io.stari.monitor.next.data.MonitorState
import io.stari.monitor.next.diagnostics.AppTimeline
import io.stari.monitor.next.diagnostics.DiagnosticBundle
import io.stari.monitor.next.diagnostics.DiagnosticLog
import io.stari.monitor.next.diagnostics.DiagnosticSnapshot
import io.stari.monitor.next.diagnostics.RecordingSettings
import io.stari.monitor.next.diagnostics.SystemUiModule
import io.stari.monitor.next.diagnostics.SystemUiModuleStatus
import io.stari.monitor.next.diagnostics.confirmsReload
import io.stari.monitor.next.diagnostics.isReloadBackendReady
import io.stari.monitor.next.layout.DisplayProfiles
import io.stari.monitor.next.layout.DisplaySlot
import io.stari.monitor.next.protocol.Monitor
import io.stari.monitor.next.root.RootBackendManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.io.File
import java.time.LocalDate
import java.util.UUID
import org.json.JSONException
import org.json.JSONObject

internal data class LocalSettings(val appearance: AppAppearance, val home: HomeLayout)

internal data class BackupDialogState(
    val action: BackupAction,
    val imported: AppBackup? = null,
    val saving: Boolean = false,
    val failure: String? = null,
)

internal data class BackupExport(val name: String, val text: String)

internal data class ReloadRequest(
    val pid: Int,
    val token: String,
    val requestedAt: Long,
) {
    fun confirmedBy(current: MonitorState): Boolean =
        current.snapshot?.let {
            confirmsReload(it, current.host, token, requestedAt, SystemClock.elapsedRealtime())
        } == true
}

private const val MAX_BACKUP_BYTES = 192 * 1024

class MonitorViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = MonitorRepository(viewModelScope, application)
    val state = repository.state
    val connection = repository.connection
    private val _releaseUpdate = MutableStateFlow<ReleaseUpdate?>(null)
    internal val releaseUpdate = _releaseUpdate.asStateFlow()
    private var checkedForUpdate = false
    private val _checkingUpdate = MutableStateFlow(false)
    internal val checkingUpdate = _checkingUpdate.asStateFlow()
    private val _showReleasePageFallback = MutableStateFlow(false)
    internal val showReleasePageFallback = _showReleasePageFallback.asStateFlow()
    private var manualUpdateRequested = false
    private val changes = Channel<suspend () -> Unit>(Channel.BUFFERED)
    private val appearancePreferences = application.getSharedPreferences("appearance", 0)
    private val _localSettings = MutableStateFlow(LocalSettings(
        readLocalSettings("options", AppAppearance::fromJson) ?: AppAppearance(),
        readLocalSettings("home", HomeLayout::fromJson) ?: HomeLayout(),
    ))
    internal val localSettings = _localSettings.asStateFlow()
    private val _backupDialog = MutableStateFlow<BackupDialogState?>(null)
    internal val backupDialog = _backupDialog.asStateFlow()
    private val _readingBackup = MutableStateFlow(false)
    internal val readingBackup = _readingBackup.asStateFlow()
    private val _backupExport = MutableStateFlow<BackupExport?>(null)
    internal val backupExport = _backupExport.asStateFlow()
    private var pendingBackup: String? = null
    private val _diagnosticBusy = MutableStateFlow(false)
    val diagnosticBusy = _diagnosticBusy.asStateFlow()
    internal data class DiagnosticDelivery(val archive: File, val share: Boolean)
    private val _diagnosticDelivery = MutableStateFlow<DiagnosticDelivery?>(null)
    internal val diagnosticDelivery = _diagnosticDelivery.asStateFlow()
    private val _fpsCaptureBusy = MutableStateFlow(false)
    val fpsCaptureBusy = _fpsCaptureBusy.asStateFlow()
    private val diagnosticPreferences = application.getSharedPreferences("diagnostic", 0)
    private val _recordingSettings = MutableStateFlow(RecordingSettings.read(diagnosticPreferences))
    internal val recordingSettings = _recordingSettings.asStateFlow()
    private val _incidentAt = MutableStateFlow(diagnosticPreferences.getLong("incident_at", 0L))
    val incidentAt = _incidentAt.asStateFlow()
    val supportsPreview = Build.HARDWARE in setOf("ranchu", "goldfish") ||
        Build.PRODUCT.startsWith("sdk_gphone") || Build.FINGERPRINT.startsWith("generic/")
    private val _preview = MutableStateFlow<Monitor.Configuration?>(null)
    val preview = _preview.asStateFlow()
    private val _layoutPreview = MutableStateFlow<Monitor.LayoutPreview?>(null)
    val layoutPreview = _layoutPreview.asStateFlow()
    private val _editedDisplaySlot = MutableStateFlow<DisplaySlot?>(null)
    internal val editedDisplaySlot = _editedDisplaySlot.asStateFlow()
    private val pendingLayout = Channel<Monitor.LayoutPreview>(Channel.CONFLATED)
    private var layoutGeneration = 0L
    private var remotePreview = false
    private var previousPreview: Monitor.Configuration? = null
    private val pendingMessages = Channel<String>(Channel.CONFLATED)
    internal val operationMessages = pendingMessages.receiveAsFlow()
    private val _systemUiModule = MutableStateFlow(SystemUiModuleStatus())
    internal val systemUiModule = _systemUiModule.asStateFlow()
    private val _reloadingMonitor = MutableStateFlow(false)
    internal val reloadingMonitor = _reloadingMonitor.asStateFlow()
    private val _restartingSystemUi = MutableStateFlow(false)
    internal val restartingSystemUi = _restartingSystemUi.asStateFlow()
    private val _reloadRecovery = MutableStateFlow<ReloadRequest?>(null)
    internal val reloadRecovery = _reloadRecovery.asStateFlow()
    private var confirmedReloadPid: Int? = null
    private val defaults by lazy {
        getApplication<Application>().assets.open("preview-state.pb").use {
            Monitor.Response.parseFrom(it).state.config
        }
    }
    var pendingDiagnostic: File? = null

    init {
        viewModelScope.launch {
            for (layout in pendingLayout) {
                try { repository.sendLayoutPreview(layout) }
                catch (e: CancellationException) { throw e }
                catch (_: IOException) { } // The final save reports connection and validation failures.
                delay(24)
            }
        }
        viewModelScope.launch {
            for (action in changes) {
                try { action() }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { DiagnosticLog.error("app", "Operation failed", e); showError(e.message ?: "操作失败") }
            }
        }
    }

    fun start() = repository.start()

    private fun <T> readLocalSettings(key: String, decode: (JSONObject) -> T): T? =
        appearancePreferences.getString(key, null)?.let { runCatching { decode(JSONObject(it)) }.getOrNull() }

    internal fun saveLocal(options: AppAppearance?, home: HomeLayout?) {
        if (options == null && home == null) return
        appearancePreferences.edit {
            options?.let { putString("options", it.toJson().toString()) }
            home?.let { putString("home", it.toJson().toString()) }
        }
        val current = _localSettings.value
        _localSettings.value = LocalSettings(options ?: current.appearance, home ?: current.home)
    }
    internal fun checkForUpdate(manual: Boolean = false) {
        if (manual) manualUpdateRequested = true
        if (_checkingUpdate.value || (!manual && checkedForUpdate)) return
        _checkingUpdate.value = true
        viewModelScope.launch {
            try {
                val release = withContext(Dispatchers.IO) { readReleaseUpdate() }
                val update = release?.let { withContext(Dispatchers.Default) { it.prepareNotes() } }
                checkedForUpdate = true
                _showReleasePageFallback.value = false
                if (manualUpdateRequested || appearancePreferences.getBoolean(CHECK_UPDATES_PREF, true)) {
                    _releaseUpdate.value = update
                }
                if (manualUpdateRequested && update == null) pendingMessages.trySend("当前已是最新版本")
            } catch (error: Exception) {
                if (error !is IOException && error !is JSONException) throw error
                if (manualUpdateRequested) {
                    _showReleasePageFallback.value = true
                    showError(updateFailureMessage(error))
                }
            } finally {
                manualUpdateRequested = false
                _checkingUpdate.value = false
            }
        }
    }

    internal fun dismissReleaseUpdate() {
        _releaseUpdate.value = null
    }
    fun stop() { cancelLayoutPreview(); repository.stop() }
    internal fun setVisibleReadings(home: Set<String>, diagnostics: Boolean) =
        repository.setVisibleReadings(home, if (diagnostics) Metrics.diagnosticIds else emptySet())
    internal fun showError(message: String) {
        pendingMessages.trySend(message)
    }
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

    internal suspend fun observeSystemUiModule(poll: Boolean, autoReload: Boolean) {
        val statuses = SystemUiModule.observeStatus(getApplication(), poll).onEach(::updateSystemUiModule)
        if (!autoReload) {
            statuses.collect {}
            return
        }
        val sessions = state.map { current ->
            current.snapshot?.takeIf { it.isReloadBackendReady() }?.sessionId
        }.distinctUntilChanged()
        combine(statuses, connection.map { it.connected }.distinctUntilChanged(), sessions) { status, connected, session ->
            status.pid.takeIf { status.canReload && connected && session != null }
        }.collect { pid ->
            if (pid != null) reloadMonitor(pid)
        }
    }

    internal suspend fun refreshSystemUiModule() {
        updateSystemUiModule(SystemUiModule.status(getApplication()))
    }

    private fun updateSystemUiModule(status: SystemUiModuleStatus) {
        _systemUiModule.value = status
        if (status.pid != null && status.pid != confirmedReloadPid) confirmedReloadPid = null
        val recovery = _reloadRecovery.value ?: return
        if (status.pid != null && status.pid != recovery.pid) {
            _reloadRecovery.value = null
        } else if (connection.value.connected && recovery.confirmedBy(state.value)) {
            confirmedReloadPid = recovery.pid
            _reloadRecovery.value = null
        }
    }

    private fun reloadMonitor(pid: Int) {
        val backend = state.value.snapshot ?: return
        val module = _systemUiModule.value
        if (_reloadingMonitor.value || _restartingSystemUi.value || _reloadRecovery.value?.pid == pid ||
            confirmedReloadPid == pid || _preview.value != null ||
            !module.canReload || module.pid != pid || !connection.value.connected ||
            !backend.isReloadBackendReady()
        ) return
        _reloadingMonitor.value = true
        viewModelScope.launch {
            val request = ReloadRequest(pid, UUID.randomUUID().toString(), SystemClock.elapsedRealtime())
            var requested = false
            try {
                val confirmed = withTimeoutOrNull(20_000) {
                    val reloaded = SystemUiModule.reload(
                        getApplication(), pid, request.token,
                        checkBackend = {
                            connection.value.connected && _preview.value == null && state.value.snapshot?.let {
                                it.sessionId == backend.sessionId && it.isReloadBackendReady()
                            } == true
                        },
                        onRequest = { requested = true },
                    )
                    if (!reloaded) return@withTimeoutOrNull false
                    combine(state, connection) { current, root ->
                        root.connected && request.confirmedBy(current)
                    }.first { it }
                } ?: throw IOException("等待新版监视器确认超时")
                if (!confirmed) return@launch
                confirmedReloadPid = pid
                pendingMessages.trySend("监视器已重新加载")
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                DiagnosticLog.error("xposed-service", "Monitor reload failed", error)
                val currentPid = _systemUiModule.value.pid
                if (requested && (currentPid == null || currentPid == pid)) {
                    _reloadRecovery.value = request
                    updateSystemUiModule(_systemUiModule.value)
                    if (_reloadRecovery.value != null) showError("监视器重新加载未完成，可重启 SystemUI 恢复")
                }
            } finally {
                _reloadingMonitor.value = false
            }
        }
    }
    fun markIncident(description: String, wall: Long, boot: Long) {
        val text = description.trim()
        if (text.isEmpty()) return
        diagnosticPreferences.edit {
            putLong("incident_at", wall)
            putString("incident_description", text)
        }
        _incidentAt.value = wall
        AppTimeline.record(wall, boot, "incident", text, failure = false)
    }

    internal fun setFpsCapture(detailed: Boolean, settings: RecordingSettings?) {
        if (_fpsCaptureBusy.value) return
        _fpsCaptureBusy.value = true
        viewModelScope.launch {
            try {
                settings?.let {
                    it.save(diagnosticPreferences)
                    _recordingSettings.value = it
                }
                val action = when {
                    settings == null -> Monitor.FpsCaptureAction.FPS_CAPTURE_STOP
                    detailed -> Monitor.FpsCaptureAction.FPS_CAPTURE_START_DETAILED
                    else -> Monitor.FpsCaptureAction.FPS_CAPTURE_START
                }
                val result = repository.fpsCapture(action, settings?.options(detailed))
                DiagnosticLog.event("capture", "active=${result.active} detailed=${result.detailed}")
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) {
                DiagnosticLog.error("capture", "Recording request failed", error)
                showError(when (error) {
                    is BackendException -> when (error.code) {
                        "STORAGE" -> "详细记录未开始。已有记录仍可导出，请检查剩余存储空间后重试。"
                        else -> error.message
                    }
                    is IOException -> "记录状态待确认。请刷新状态，连接断开时等重连后再查看。"
                    else -> "记录操作失败"
                })
            } finally { _fpsCaptureBusy.value = false }
        }
    }

    internal suspend fun loadFpsSummary(): List<FpsSummary> = try {
        repository.fpsSummary().map { it.toDisplaySummary() }
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        DiagnosticLog.error("capture", "Failed to read FPS summary", error)
        throw error
    }

    internal fun copyDiagnosticSummary(onCopy: (String) -> Unit) {
        viewModelScope.launch {
            val module = SystemUiModule.status(getApplication())
            val snapshot = DiagnosticSnapshot(state.value, connection.value, SystemClock.elapsedRealtime(), _preview.value != null)
            onCopy(snapshot.summary("${Build.MODEL} · Android ${Build.VERSION.RELEASE}", module.label))
        }
    }

    internal fun diagnostics(share: Boolean) {
        if (_diagnosticBusy.value || _diagnosticDelivery.value != null || pendingDiagnostic != null) return
        _diagnosticBusy.value = true
        viewModelScope.launch {
            try {
                val refreshFailure = if (connection.value.connected) {
                    try {
                        repository.refresh()
                        null
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        DiagnosticLog.error("diagnostic", "State refresh failed", error)
                        error.message ?: error.javaClass.simpleName
                    }
                } else null
                val capturedState = state.value
                val capturedConnection = connection.value
                val previewEnabled = _preview.value != null
                var captureFailure: String? = null
                val capture = if (capturedConnection.connected) {
                    try { repository.fpsCapture(Monitor.FpsCaptureAction.FPS_CAPTURE_GET) }
                    catch (error: CancellationException) { throw error }
                    catch (error: Exception) {
                        captureFailure = error.message ?: error.javaClass.simpleName
                        null
                    }
                } else null
                val marker = _incidentAt.value
                val description = diagnosticPreferences.getString("incident_description", "").orEmpty()
                val moduleStatus = SystemUiModule.status(getApplication()).label
                var pendingArchive: File? = null
                try {
                    val archive = runInterruptible(Dispatchers.IO) {
                        DiagnosticBundle.create(getApplication(), capturedState, capturedConnection, previewEnabled,
                            refreshFailure, capture, captureFailure, incidentAt = marker, incidentDescription = description,
                            moduleStatus = moduleStatus).also { pendingArchive = it }
                    }
                    _diagnosticDelivery.value = DiagnosticDelivery(archive, share)
                    pendingArchive = null
                } finally {
                    pendingArchive?.delete()
                }
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) { DiagnosticLog.error("diagnostic", "Export failed", error); showError(error.message ?: "日志导出失败") }
            finally { _diagnosticBusy.value = false }
        }
    }

    internal fun takeDiagnosticDelivery(delivery: DiagnosticDelivery): Boolean =
        _diagnosticDelivery.compareAndSet(delivery, null)

    internal fun saveDiagnostic(uri: Uri, archive: File?) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    if (archive?.isFile != true) throw IOException("日志文件已失效，请重新导出")
                    val resolver = getApplication<Application>().contentResolver
                    val output = resolver.openOutputStream(uri, "wt") ?: throw IOException("无法写入所选位置")
                    output.use { destination -> archive.inputStream().use { it.copyTo(destination) } }
                }
                DiagnosticLog.event("diagnostic", "export saved")
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                DiagnosticLog.error("diagnostic", "export failed", error)
                showError(error.message ?: "导出失败")
            }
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
    fun changeRefreshIntervals(intervalMs: Int) = change {
        for (index in 0 until itemsCount) {
            val item = getItems(index)
            if (item.id != "time" && item.id != "date" && item.intervalMs != intervalMs) {
                setItems(index, item.toBuilder().setIntervalMs(intervalMs))
            }
        }
    }
    internal fun setEditedDisplaySlot(slot: DisplaySlot) {
        _editedDisplaySlot.value = slot
    }

    internal fun changeProfile(slot: DisplaySlot, transform: Monitor.DisplayProfile.Builder.() -> Unit) = change {
        applyProfileEdit(slot, transform)
    }

    private fun Monitor.Configuration.Builder.applyProfileEdit(slot: DisplaySlot, transform: Monitor.DisplayProfile.Builder.() -> Unit) {
        val current = build()
        if (!DisplayProfiles.isEditable(current, slot)) return
        val updated = DisplayProfiles.stored(current, slot).toBuilder().apply(transform).build()
        DisplayProfiles.saveProfile(this, slot, updated)
    }

    internal fun previewProfile(slot: DisplaySlot, transform: Monitor.DisplayProfile.Builder.() -> Unit) {
        val local = _preview.value
        val state = if (local == null) repository.state.value.snapshot ?: return else null
        val config = local ?: state!!.config
        val update = Monitor.LayoutPreview.newBuilder().setLandscape(slot.landscape).setScene(slot.scene)
            .setProfile(DisplayProfiles.stored(config, slot).toBuilder().apply(transform))
        layoutGeneration++
        if (local != null) _layoutPreview.value = update.build()
        else {
            remotePreview = true
            pendingLayout.trySend(update.setRevision(state!!.revision).build())
        }
    }

    internal fun finishProfileEdit(slot: DisplaySlot, transform: Monitor.DisplayProfile.Builder.() -> Unit) {
        if (_preview.value != null) {
            changeProfile(slot, transform)
            cancelLayoutPreview()
            return
        }
        val generation = layoutGeneration
        val clearWhenDone = { if (generation == layoutGeneration) cancelLayoutPreview() }
        enqueue(onRejected = { message -> clearWhenDone(); showError(message) }) {
            try { repository.update { it.toBuilder().apply { applyProfileEdit(slot, transform) }.build() } }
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
    internal fun copyProfile(from: DisplaySlot, to: DisplaySlot) = change {
        DisplayProfiles.copyProfile(this, from, to)
    }

    internal fun changePanelMode(slot: DisplaySlot, mode: Monitor.PanelMode) = change {
        DisplayProfiles.setPanelMode(this, slot, mode)
    }

    internal fun changeProfileItem(slot: DisplaySlot, id: String, transform: Monitor.ItemLayout.Builder.() -> Unit) =
        changeProfile(slot) { DisplayProfiles.editItem(this, id, transform) }

    internal fun reorderProfile(slot: DisplaySlot, ids: List<String>, settled: () -> Unit) {
        fun reorder(config: Monitor.Configuration): Monitor.Configuration {
            if (!DisplayProfiles.isEditable(config, slot)) return config
            val profile = DisplayProfiles.stored(config, slot).toBuilder()
            DisplayProfiles.reorder(profile, ids)
            return config.toBuilder().apply {
                DisplayProfiles.saveProfile(this, slot, profile.build())
            }.build()
        }
        val local = _preview.value
        if (local != null) {
            _preview.value = reorder(local)
            settled()
        } else enqueue(onRejected = { message -> settled(); showError(message) }) {
            try {
                repository.update(::reorder)
            } finally {
                settled()
            }
        }
    }
    internal fun resetProfile(slot: DisplaySlot) = change {
        if (slot.isPanel) DisplayProfiles.clearPanel(this, slot)
        else DisplayProfiles.saveProfile(this, slot, DisplayProfiles.stored(defaults, slot))
    }
    internal fun resetProfileItem(slot: DisplaySlot, id: String) = change {
        val config = build()
        if (!DisplayProfiles.isEditable(config, slot)) return@change
        when (id) {
            "cpu" -> setCpuBarColored(defaults.cpuBarColored)
            "gpu" -> setGpuBarColored(defaults.gpuBarColored)
            "time" -> clearClockPattern().setClock24H(defaults.clock24H).setClockSeconds(defaults.clockSeconds)
        }
        val index = itemsList.indexOfFirst { it.id == id }
        if (index >= 0) defaults.itemsList.firstOrNull { it.id == id }?.let { item ->
            setItems(index, getItems(index).toBuilder().setLabel(item.label).setLabelSp(item.labelSp)
                .setValueSp(item.valueSp).setIntervalMs(item.intervalMs)
                .setDecimals(item.decimals).setUnit(item.unit)
                .setFrequencyUnit(item.frequencyUnit).setFrequencyUseTilde(item.frequencyUseTilde)
                .setLabelSeparator(item.labelSeparator).setTextWeight(item.textWeight)
                .setValueColorsEnabled(item.valueColorsEnabled).setColorLabel(item.colorLabel)
                .clearValueColorRules().addAllValueColorRules(item.valueColorRulesList).apply {
                    if (item.hasUnitSuffix()) setUnitSuffix(item.unitSuffix) else clearUnitSuffix()
                    if (item.hasFrequencyUnitSuffix()) setFrequencyUnitSuffix(item.frequencyUnitSuffix)
                    else clearFrequencyUnitSuffix()
                })
        }
        val profileDefaults = if (slot.isPanel) DisplayProfiles.stored(config, slot.landscape)
            else DisplayProfiles.stored(defaults, slot)
        val updated = DisplayProfiles.resetItem(DisplayProfiles.stored(config, slot), profileDefaults, id)
        DisplayProfiles.saveProfile(this, slot, updated)
    }

    fun restoreMonitorConfig() {
        val observed = state.value.snapshot
        enqueue { repository.restoreConfig(observed) }
    }
    fun restartSystemUi(onlyIfRequired: Boolean = false) {
        if (_reloadingMonitor.value || _systemUiModule.value.reloading || _restartingSystemUi.value) return
        _restartingSystemUi.value = true
        viewModelScope.launch {
            try {
                if (onlyIfRequired) {
                    refreshSystemUiModule()
                    if ((!_systemUiModule.value.restartSuggested && _reloadRecovery.value == null) ||
                        _systemUiModule.value.reloading || !connection.value.connected
                    ) return@launch
                }
                val previousPid = _systemUiModule.value.pid
                val restarted = withContext(Dispatchers.IO) {
                    RootBackendManager.connect(getApplication(), false).restartSystemUi()
                }
                if (!restarted) throw IOException("未找到可重启的 SystemUI 进程")
                if (previousPid == null) {
                    delay(1_000)
                } else {
                    withTimeoutOrNull(6_000) {
                        systemUiModule.first { it.pid != null && it.pid != previousPid }
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                DiagnosticLog.error("systemui-restart", "Restart failed", error)
                showError(error.message ?: "重启 SystemUI 失败")
            } finally {
                _restartingSystemUi.value = false
            }
        }
    }
    internal fun showBackup(action: BackupAction) {
        if (!_readingBackup.value && _backupDialog.value == null && _backupExport.value == null && pendingBackup == null) {
            _backupDialog.value = BackupDialogState(action)
        }
    }

    internal fun dismissBackup() {
        if (_backupDialog.value?.saving != true) _backupDialog.value = null
    }

    internal fun readBackup(uri: Uri) {
        if (_readingBackup.value || _backupDialog.value != null) return
        _readingBackup.value = true
        viewModelScope.launch {
            try {
                val backup = withContext(Dispatchers.IO) {
                    val resolver = getApplication<Application>().contentResolver
                    val bytes = resolver.openInputStream(uri)?.use { it.readNBytes(MAX_BACKUP_BYTES + 1) }
                        ?: throw IOException("无法读取备份")
                    if (bytes.size > MAX_BACKUP_BYTES) throw IOException("备份超过 192 KiB")
                    AppBackup.decode(bytes.toString(Charsets.UTF_8))
                }
                _backupDialog.value = BackupDialogState(BackupAction.IMPORT, backup)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                DiagnosticLog.error("backup", "Settings backup could not be read", error)
                showError(if (error is JSONException) "备份文件格式无效" else error.message ?: "无法读取备份")
            } finally {
                _readingBackup.value = false
            }
        }
    }

    internal fun confirmBackup(selection: Set<BackupSection>) {
        val dialog = _backupDialog.value ?: return
        if (dialog.saving || selection.isEmpty()) return
        val includesMonitor = BackupSection.MONITOR in selection
        val observed = state.value.snapshot
        val local = _localSettings.value
        _backupDialog.value = dialog.copy(saving = true, failure = null)
        fun fail(message: String) {
            _backupDialog.value = dialog.copy(failure = message)
        }
        enqueue(onRejected = ::fail) {
            try {
                val backup = when (dialog.action) {
                    BackupAction.EXPORT -> AppBackup(
                        appearance = local.appearance.takeIf { BackupSection.APPEARANCE in selection },
                        home = local.home.takeIf { BackupSection.HOME in selection },
                        monitor = if (includesMonitor) repository.exportConfig() else null,
                    )
                    BackupAction.IMPORT -> checkNotNull(dialog.imported).also {
                        if (includesMonitor) repository.importConfig(checkNotNull(it.monitor), observed)
                    }
                    BackupAction.RESET -> {
                        if (includesMonitor) {
                            if (_preview.value != null) _preview.value = defaults
                            else repository.reset(observed)
                        }
                        AppBackup(appearance = AppAppearance(), home = HomeLayout())
                    }
                }
                if (dialog.action == BackupAction.EXPORT) {
                    _backupExport.value = BackupExport("starim-rs-${LocalDate.now()}.json", backup.encode())
                } else {
                    saveLocal(backup.appearance.takeIf { BackupSection.APPEARANCE in selection },
                        backup.home.takeIf { BackupSection.HOME in selection })
                    DiagnosticLog.event("backup", "${dialog.action.name.lowercase()} saved")
                }
                _backupDialog.value = null
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                DiagnosticLog.error("backup", "${dialog.action} failed", error)
                fail(error.message ?: "设置备份操作失败")
            }
        }
    }

    internal fun beginBackupSave(export: BackupExport): Boolean {
        if (!_backupExport.compareAndSet(export, null)) return false
        pendingBackup = export.text
        return true
    }

    internal fun finishBackupSave(uri: Uri?) {
        val backup = pendingBackup
        pendingBackup = null
        if (uri == null) return
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    if (backup == null) throw IOException("备份内容已失效，请重新导出")
                    val resolver = getApplication<Application>().contentResolver
                    val writer = resolver.openOutputStream(uri, "wt")?.bufferedWriter(Charsets.UTF_8)
                        ?: throw IOException("无法写入所选位置")
                    writer.use { it.write(backup) }
                }
                DiagnosticLog.event("backup", "export saved")
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                DiagnosticLog.error("backup", "export failed", error)
                showError(error.message ?: "导出失败")
            }
        }
    }
    private fun enqueue(onRejected: (String) -> Unit = ::showError, action: suspend () -> Unit) {
        if (changes.trySend(action).isFailure) onRejected("操作过于频繁，请稍后重试")
    }
    override fun onCleared() { repository.stop() }
}
