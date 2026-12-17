package io.stari.monitor.next.ui

import android.os.Build
import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Feedback
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Share
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.stari.monitor.next.BuildConfig
import io.stari.monitor.next.data.ConnectionStatus
import io.stari.monitor.next.data.MonitorState
import io.stari.monitor.next.diagnostics.DiagnosticReading
import io.stari.monitor.next.diagnostics.DiagnosticSnapshot
import io.stari.monitor.next.diagnostics.RecordingContent
import io.stari.monitor.next.diagnostics.RecordingSettings
import io.stari.monitor.next.diagnostics.SystemUiModuleStatus
import io.stari.monitor.next.diagnostics.displayContext
import io.stari.monitor.next.diagnostics.displayModeName
import io.stari.monitor.next.diagnostics.metricNames
import io.stari.monitor.next.diagnostics.samplingLabel
import io.stari.monitor.next.protocol.Monitor
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import top.yukonga.miuix.kmp.preference.WindowDropdownPreference

@Composable
internal fun rememberDiagnosticSnapshot(
    state: MonitorState,
    connection: ConnectionStatus,
    previewEnabled: Boolean,
): DiagnosticSnapshot {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val hasTimestamps = state.snapshot != null || state.samples.isNotEmpty() || state.host != null
    val now by produceState(SystemClock.elapsedRealtime(), lifecycle, hasTimestamps) {
        if (hasTimestamps) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (isActive) {
                value = SystemClock.elapsedRealtime()
                delay(1_000)
            }
        }
    }
    return remember(state, connection, now, previewEnabled) {
        DiagnosticSnapshot(state, connection, maxOf(now, SystemClock.elapsedRealtime()), previewEnabled)
    }
}

@Composable
internal fun DiagnosticsPage(
    snapshot: DiagnosticSnapshot,
    module: SystemUiModuleStatus,
    reloading: Boolean,
    restarting: Boolean,
    reloadNeedsRecovery: Boolean,
    readingsExpanded: Boolean,
    onReadingsExpanded: (Boolean) -> Unit,
    loadFpsSummary: suspend () -> List<FpsSummary>,
    settings: RecordingSettings,
    incidentAt: Long,
    collecting: Boolean,
    captureBusy: Boolean,
    onCapture: (Boolean, RecordingSettings?) -> Unit,
    onMarkIncident: (String, Long, Long) -> Unit,
    onCopy: () -> Unit,
    onExport: () -> Unit,
    onShare: () -> Unit,
    onOpenFeedback: () -> Unit,
    onRestartSystemUi: () -> Unit,
    onUseAutomaticFps: () -> Unit,
    onRefresh: () -> Unit,
    onRetry: () -> Unit,
) {
    val backend = snapshot.backend
    val connection = snapshot.connection
    val restartRequired = module.restartSuggested || reloadNeedsRecovery
    val moduleLabel = when {
        restarting -> "正在重启系统界面"
        reloading -> "正在重新加载"
        reloadNeedsRecovery -> "重新加载未完成，可重启系统界面"
        module.canReload -> "${module.label} · 等待自动重载"
        else -> module.label
    }
    val recording = backend?.takeIf {
        connection.connected && it.fpsCaptureActive &&
            (it.fpsCaptureDeadlineBoottimeMs == 0L || it.fpsCaptureDeadlineBoottimeMs > snapshot.now)
    }
    var showCosts by rememberSaveable { mutableStateOf(false) }
    var showStatus by rememberSaveable { mutableStateOf(false) }
    var selectedMetric by rememberSaveable { mutableStateOf<String?>(null) }
    var captureDraft by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var showFpsSummary by rememberSaveable { mutableStateOf(false) }
    var incidentDraft by rememberSaveable { mutableStateOf<String?>(null) }
    var incidentWall by rememberSaveable { mutableLongStateOf(0L) }
    var incidentBoot by rememberSaveable { mutableLongStateOf(0L) }

    LazyColumn(
        modifier = Modifier.appPageScroll(), contentPadding = preferenceListPadding(),
        verticalArrangement = Arrangement.spacedBy(14.dp), overscrollEffect = appOverscrollEffect(),
    ) {
        item("logs") {
            PreferenceGroup {
                arrow("保存日志", summary = if (collecting) "正在准备…" else null,
                    icon = Icons.Rounded.Save, enabled = !collecting, onClick = onExport)
                arrow("分享日志", icon = Icons.Rounded.Share, enabled = !collecting, onClick = onShare)
                arrow("复制摘要", icon = Icons.Rounded.ContentCopy, onClick = onCopy)
                arrow("GitHub 反馈", summary = "报告问题时可附上诊断日志",
                    icon = Icons.Rounded.Feedback, onClick = onOpenFeedback)
            }
        }
        item("records-content") {
            DiagnosticRecords(
                snapshot, recording, incidentAt, captureBusy,
                onStartCapture = { captureDraft = it }, onStopCapture = { onCapture(it, null) },
                onSummary = { showFpsSummary = true },
                onMarkIncident = {
                    incidentWall = System.currentTimeMillis()
                    incidentBoot = SystemClock.elapsedRealtime()
                    incidentDraft = ""
                },
            )
        }
        item("status") {
            Panel("运行状态") {
                DiagnosticStatusLines(snapshot, moduleLabel)
                Row(
                    Modifier.fillMaxWidth().padding(top = 10.dp).height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    TextButton("状态详情", { showStatus = true }, modifier = Modifier.weight(1f).fillMaxHeight())
                    if (restartRequired || restarting) {
                        TextButton("重启 SystemUI", onClick = onRestartSystemUi,
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                            enabled = connection.connected && !reloading && !restarting)
                    }
                }
            }
        }
        item("costs") {
            PreferenceGroup {
                arrow("采集性能", expanded = showCosts) {
                    showCosts = !showCosts
                    if (showCosts && connection.connected) onRefresh()
                }
            }
        }
        if (showCosts) {
            item("costs-content") { SamplingCosts(snapshot, onRefresh) }
        }
        item("readings") {
            PreferenceGroup {
                arrow("实时读数", expanded = readingsExpanded) { onReadingsExpanded(!readingsExpanded) }
            }
        }
        if (readingsExpanded) {
            item("readings-content") {
                DiagnosticReadings(snapshot) { selectedMetric = it }
            }
        }
    }

    if (showFpsSummary) {
        FpsSummaryDialog(loadFpsSummary) { showFpsSummary = false }
    }
    if (showStatus) {
        DiagnosticStatusDialog(snapshot, moduleLabel, onDismiss = { showStatus = false },
            onRefresh = onRefresh, refreshEnabled = !reloading) {
            if (!connection.connected) {
                ConnectionActionButton("重试连接", onClick = onRetry,
                    connecting = connection.connecting)
            }
        }
    }
    selectedMetric?.let {
        DiagnosticReadingDialog(it, snapshot, { selectedMetric = null }, onUseAutomaticFps)
    }
    captureDraft?.let { detailed ->
        DiagnosticCaptureDialog(detailed, settings, connection.connected && recording == null && !captureBusy,
            onDismiss = { captureDraft = null }) { selection ->
            onCapture(detailed, selection)
            captureDraft = null
        }
    }
    incidentDraft?.let { draft ->
        WindowDialog(show = true, title = "标记问题", onDismissRequest = { incidentDraft = null },
            confirmText = "保存", confirmEnabled = draft.isNotBlank(), onConfirm = {
                onMarkIncident(draft, incidentWall, incidentBoot)
                incidentDraft = null
            }) {
            TextField(draft, { incidentDraft = it.take(1000) }, "具体发生了什么？",
                modifier = Modifier.fillMaxWidth().heightIn(max = 150.dp), singleLine = false)
        }
    }
}

@Composable
private fun DiagnosticStatusLines(snapshot: DiagnosticSnapshot, moduleLabel: String) {
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text("Root · ${snapshot.connection.message}")
        Text("SystemUI · $moduleLabel")
        Text("监视条 · ${snapshot.hostStatus.label}")
    }
}

@Composable
private fun DiagnosticStatusDialog(
    snapshot: DiagnosticSnapshot,
    moduleLabel: String,
    onDismiss: () -> Unit,
    onRefresh: () -> Unit,
    refreshEnabled: Boolean,
    actions: @Composable () -> Unit,
) {
    WindowDialog(show = true, title = "状态详情", onDismissRequest = onDismiss,
        dismissText = "关闭", confirmText = "刷新状态", confirmEnabled = refreshEnabled, onConfirm = onRefresh) {
        Column(
            Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            DiagnosticStatusLines(snapshot, moduleLabel)
            snapshot.host?.let { report ->
                Text(listOfNotNull(displayModeName(report.mode), report.version.takeIf(String::isNotBlank),
                    snapshot.hostAge?.let(::ageText)).joinToString(" · "))
                if (report.detail.isNotBlank()) Hint(report.detail)
            }
            snapshot.display?.let { display ->
                Hint(displayContext(display))
                val label = if (snapshot.hostStatus.current) "已显示" else "上次显示"
                Text("$label · ${metricNames(display.displayedItemsList)}")
                if (snapshot.displayMissingItems.isNotEmpty()) {
                    Hint("未显示 · ${metricNames(snapshot.displayMissingItems)}")
                }
                val revision = snapshot.backend?.revision
                if (revision != null && display.appliedRevision != revision) {
                    Hint("监视条配置 #${display.appliedRevision} · 已保存配置 #$revision")
                }
            }
            snapshot.configNotice?.let { Hint(it) }
            Hint("${Build.MODEL} · Android ${Build.VERSION.RELEASE} · v${BuildConfig.VERSION_NAME}")
            if (snapshot.previewEnabled) Hint("应用内预览已开启 · 本页显示实际采样状态")
            actions()
        }
    }
}

@Composable
private fun SamplingCosts(snapshot: DiagnosticSnapshot, refresh: () -> Unit) {
    val costs = snapshot.backend?.samplingCostsList.orEmpty()
    val source = when (snapshot.fps.source?.substringBefore(':')) {
        "framework.task" -> "系统任务"
        "surfaceflinger.latency" -> "单图层时间戳"
        "surfaceflinger.timestats" -> "多图层统计"
        "mtk.fpsgo" -> "联发科 FPSGO"
        "panel" -> "屏幕节奏"
        else -> "暂无读数"
    }
    Panel("最近 60 秒 · 刷新时统计") {
        Text("帧率 · $source · ${snapshot.fps.status}")
        if (snapshot.systemUiFps.source?.startsWith("framework.task") == true) {
            snapshot.systemUiFps.detail?.let { Hint(it) }
        }
        if (costs.isEmpty()) Hint(if (snapshot.connection.connected) "暂无采集记录" else "等待 Root 连接")
        for (cost in costs) {
            Text(samplingLabel(cost.operation) + " · ${cost.count} 次" +
                if (cost.failures > 0) " · 失败 ${cost.failures} 次" else "")
            Hint("最近 ${millis(cost.lastUs)} · 平均 ${millis(cost.averageUs)} · 峰值 ${millis(cost.maxUs)} ms")
        }
        Hint("耗时包含等待系统返回数据的时间。展开本栏不会启动额外采集。")
        TextButton("刷新统计", refresh, enabled = snapshot.connection.connected)
    }
}

private fun millis(us: Long) = MetricFormat.number(us / 1000.0, 2)

@Composable
private fun DiagnosticReadings(snapshot: DiagnosticSnapshot, onOpenMetric: (String) -> Unit) {
    val samples = snapshot.state.samples
    val capabilities = snapshot.backend?.capabilitiesList.orEmpty().associateBy { it.metricId }
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        PreferenceGroup("硬件与系统") {
            Metrics.diagnosticIds.filter { it != "fps" }.forEach { id ->
                val capability = capabilities[id]
                val reading = snapshot.reading(samples[id])
                val status = if (reading.sample != null) reading.description else when {
                    !snapshot.connection.connected -> "等待 Root 连接"
                    capability?.available == false -> "数据源不可用"
                    else -> "等待采样"
                }
                arrow(Metrics.name(id), summary = status) { onOpenMetric(id) }
            }
        }
        PreferenceGroup("帧率") {
            arrow("采样读数", summary = snapshot.fps.description) { onOpenMetric("fps") }
            arrow("监视条读数", summary = snapshot.displayedFps.description) { onOpenMetric("displayed_fps") }
            arrow("SystemUI 探测", summary = snapshot.systemUiFps.description) { onOpenMetric("systemui_fps") }
        }
    }
}

@Composable
private fun DiagnosticRecords(
    snapshot: DiagnosticSnapshot,
    recording: Monitor.State?,
    incidentAt: Long,
    captureBusy: Boolean,
    onStartCapture: (Boolean) -> Unit,
    onStopCapture: (Boolean) -> Unit,
    onSummary: () -> Unit,
    onMarkIncident: () -> Unit,
) {
    val connected = snapshot.connection.connected
    val deadline = recording?.fpsCaptureDeadlineBoottimeMs ?: 0L
    val detailed = recording?.detailedCapture == true
    val quick = recording != null && !detailed
    val remaining = (deadline - snapshot.now + 999).coerceAtLeast(0) / 1_000
    val countdown = if (deadline == 0L) "正在记录" else if (remaining < 60) {
        "剩余 $remaining 秒"
    } else {
        "剩余 ${remaining / 60} 分 ${remaining % 60} 秒"
    }
    val marker = remember(incidentAt) {
        incidentAt.takeIf { it > 0 }?.let {
            DateTimeFormatter.ofPattern("MM-dd HH:mm:ss").withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(it))
        }
    }
    PreferenceGroup("记录") {
        arrow(if (detailed) "停止详细记录" else "开始详细记录",
            summary = when {
                detailed -> "${RecordingContent.fromWire(recording.captureContent).label} · $countdown"
                captureBusy -> "正在确认记录状态…"
                quick -> "帧率记录进行中"
                !connected -> "等待 Root 连接"
                else -> null
            }, enabled = connected && !captureBusy && !quick) {
            if (detailed) onStopCapture(true) else onStartCapture(true)
        }
        arrow(if (quick) "停止帧率记录" else "开始帧率记录",
            summary = when {
                quick -> countdown
                captureBusy -> "正在确认记录状态…"
                detailed -> "详细记录进行中"
                !connected -> "等待 Root 连接"
                else -> null
            }, enabled = connected && !captureBusy && !detailed) {
            if (quick) onStopCapture(false) else onStartCapture(false)
        }
        arrow("帧率记录摘要", enabled = connected && recording == null && !captureBusy, onClick = onSummary)
        arrow("标记问题", summary = marker?.let { "最近一次 · $it" }, onClick = onMarkIncident)
    }
}

@Composable
private fun DiagnosticCaptureDialog(
    detailed: Boolean,
    settings: RecordingSettings,
    startEnabled: Boolean,
    onDismiss: () -> Unit,
    onStart: (RecordingSettings) -> Unit,
) {
    val range = if (detailed) RecordingSettings.detailedMinutesRange else RecordingSettings.fpsSecondsRange
    val initialDuration = if (detailed) settings.detailedMinutes else settings.fpsSeconds
    var draft by rememberSaveable(detailed) { mutableStateOf(initialDuration.toString()) }
    var content by rememberSaveable { mutableStateOf(settings.content) }
    val duration = draft.toIntOrNull()?.takeIf { it in range }
    val unit = if (detailed) "分钟" else "秒"
    WindowDialog(
        show = true,
        title = if (detailed) "开始详细记录" else "开始帧率记录",
        onDismissRequest = onDismiss,
        confirmText = "开始",
        confirmEnabled = startEnabled && duration != null,
        onConfirm = {
            duration?.let {
                onStart(if (detailed) settings.copy(detailedMinutes = it, content = content) else settings.copy(fpsSeconds = it))
            }
        },
    ) {
        TextField(draft, { draft = it }, "时长（$unit）", modifier = Modifier.fillMaxWidth(), singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        if (duration == null) Hint("输入 ${range.first}–${range.last} $unit")
        if (detailed) {
            val contents = RecordingContent.entries
            val labels = contents.map { it.label }
            if (LocalAppUiStyle.current == AppUiStyle.MATERIAL) {
                Choice("记录内容", labels, content.ordinal, enabled = true) { content = contents[it] }
            } else {
                val playClick = LocalClickSound.current
                WindowDropdownPreference(
                    items = labels, selectedIndex = content.ordinal, title = "记录内容",
                    insideMargin = PaddingValues(vertical = 12.dp),
                    onSelectedIndexChange = { playClick(); content = contents[it] },
                )
            }
            Hint(when (content) {
                RecordingContent.PASSIVE -> "排查卡顿时选这项。只记录正在运行的采集及耗时。"
                RecordingContent.HARDWARE -> "额外采集硬件读数，便于排查缺失或异常数据。"
                else -> "同时采集多个帧率来源，可能影响流畅度。"
            })
        } else {
            Hint("同时采集多个帧率来源。排查卡顿请用「详细记录 → 日常性能」。")
        }
    }
}

@Composable
private fun DiagnosticReadingDialog(
    id: String,
    snapshot: DiagnosticSnapshot,
    onDismiss: () -> Unit,
    onUseAutomaticFps: () -> Unit,
) {
    val (title, reading) = when (id) {
        "displayed_fps" -> "监视条读数" to snapshot.displayedFps
        "systemui_fps" -> snapshot.systemUiFpsLabel to snapshot.systemUiFps
        else -> Metrics.name(id) to snapshot.reading(snapshot.state.samples[id])
    }
    val capability = snapshot.backend?.capabilitiesList?.find { it.metricId == id }
    WindowDialog(show = true, title = title, dismissText = "关闭", onDismissRequest = onDismiss) {
        Column(verticalArrangement = Arrangement.spacedBy(7.dp), modifier = Modifier.padding(bottom = 6.dp)) {
            ReadingDetails("最近样本", reading, capability)
            if (id == "fps") {
                Hint("帧率来源 · ${snapshot.fpsMode}")
                snapshot.foreground?.let { Hint("前台任务 · ${it.packageName} #${it.taskId}") }
                if (snapshot.canUseAutomaticFps) TextButton("切换到自动", onClick = onUseAutomaticFps)
            }
        }
    }
}

@Composable
private fun ReadingDetails(label: String, reading: DiagnosticReading, capability: Monitor.Capability? = null) {
    Text("$label · ${reading.description}")
    val source = reading.source?.let { "样本来源 · $it" }
        ?: capability?.source?.takeIf(String::isNotBlank)?.let { "数据源 · $it" }
    val meta = listOfNotNull(source, reading.age?.let(::ageText))
    if (meta.isNotEmpty()) Hint(meta.joinToString(" · "))
    reading.detail?.let { Hint(it) }
    capability?.let {
        if (reading.sample == null) Hint(if (it.available) "数据源可用" else "数据源不可用")
        if ((it.metricId != "fps" || reading.sample == null) &&
            it.detail.isNotBlank() && it.detail != reading.sample?.detail) Hint(it.detail)
    }
}

private fun ageText(age: Long) = if (age < 1000) "刚刚" else "${age / 1000} 秒前"
