package io.stari.monitor.next.ui

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.CheckCircleOutline
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.ScreenshotMonitor
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.stari.monitor.next.BuildConfig
import io.stari.monitor.next.data.ConnectionStatus
import io.stari.monitor.next.data.MonitorState
import io.stari.monitor.next.diagnostics.HostStatus
import io.stari.monitor.next.diagnostics.SystemUiModuleStatus
import io.stari.monitor.next.protocol.Monitor
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.Card as MiuixCard
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.PressFeedbackType

@Composable
internal fun Dashboard(
    config: Monitor.Configuration, state: State<MonitorState>, connection: ConnectionStatus,
    visible: Boolean, simulated: State<Map<String, Monitor.Sample>>?,
    module: SystemUiModuleStatus, reloadNeedsRecovery: Boolean, backendReady: Boolean, reloading: Boolean, restarting: Boolean,
    onOpenSystemUiAction: () -> Unit,
    previewShowing: Boolean? = null,
    dark: Boolean = isSystemInDarkTheme(), layout: HomeLayout = HomeLayout(),
    onOpenPermissions: () -> Unit,
) {
    val now = SystemClock.elapsedRealtime()
    val simulating = previewShowing != null
    val hasDataSource = simulating || connection.connected
    val rows = remember(layout) {
        buildList<List<HomeCard>> {
            for (card in layout.order) {
                if (card in layout.hidden) continue
                val last = lastOrNull()
                if (!card.wide && last?.size == 1 && !last.first().wide) set(lastIndex, last + card)
                else add(listOf(card))
            }
        }
    }
    val hasMetricCards = rows.any { row -> row.any { it.metricId != null } }
    var lastReadings by remember(simulating, connection.connected) { mutableStateOf(DashboardReadings()) }
    val readings = if (visible && config.homeEnabled && hasDataSource && hasMetricCards) {
        val current = if (simulating) {
            val samples = simulated?.value.orEmpty()
            DashboardReadings(samples, now, samples.values.maxOfOrNull { it.boottimeMs } ?: 0)
        } else {
            state.value.let { DashboardReadings(it.samples, now, it.receivedAt) }
        }
        SideEffect { lastReadings = current }
        current
    } else lastReadings
    val byId = remember(config.itemsList) { config.itemsList.associateBy { it.id } }
    val (samples, sampleTime, receivedAt) = readings
    val cpu = samples["cpu"].takeIf { Metrics.isFresh(it, byId["cpu"]?.intervalMs ?: 1000, sampleTime) }
    val gpu = samples["gpu"].takeIf { Metrics.isFresh(it, byId["gpu"]?.intervalMs ?: 1000, sampleTime) }
    val liveHost by remember(state) { derivedStateOf(structuralEqualityPolicy()) { state.value.host } }
    var lastHost by remember(connection.connected, simulating) { mutableStateOf<Monitor.HostReport?>(null) }
    val host = if (visible && connection.connected && !simulating) liveHost.also { current ->
        SideEffect { lastHost = current }
    } else lastHost
    val reportedAt = host?.boottimeMs ?: 0L
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var hostExpired by remember(reportedAt) { mutableStateOf(false) }
    LaunchedEffect(reportedAt, visible, lifecycle) {
        if (visible && reportedAt in 1..now) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                delay((reportedAt + HostStatus.MAX_AGE_MS + 1 - SystemClock.elapsedRealtime()).coerceAtLeast(0))
                hostExpired = true
            }
        }
    }
    val hostStatus = HostStatus.resolve(host, connection.connected, now)
    val hostCurrent = !hostExpired && hostStatus.current
    val status = when {
        !simulating && reloading -> DashboardStatus.RELOADING
        !simulating && restarting -> DashboardStatus.RESTARTING
        !simulating && (reloadNeedsRecovery || module.restartSuggested) -> DashboardStatus.RESTART_REQUIRED
        !simulating && module.canReload -> DashboardStatus.RELOAD_REQUIRED
        !config.enabled -> DashboardStatus.OFF
        previewShowing == true -> DashboardStatus.PREVIEW
        previewShowing == false -> DashboardStatus.HIDDEN
        hostCurrent && hostStatus == HostStatus.ATTACHED -> DashboardStatus.WORKING
        connection.connected && !hostCurrent -> DashboardStatus.WAITING_HOST
        hostCurrent -> DashboardStatus.HIDDEN
        else -> DashboardStatus.WAITING_CONNECTION
    }
    val actionLabel = when (status) {
        DashboardStatus.RELOAD_REQUIRED, DashboardStatus.RELOADING -> "重新加载"
        DashboardStatus.RESTART_REQUIRED, DashboardStatus.RESTARTING -> "重启 SystemUI"
        else -> null
    }
    val compact = layout.compact
    val material = LocalAppUiStyle.current == AppUiStyle.MATERIAL
    val spacing = if (compact) 8.dp else if (material) 16.dp else 12.dp
    val cardHeight = when {
        actionLabel != null -> if (compact) 152.dp else 164.dp
        compact -> 120.dp
        else -> 156.dp
    }
    val statusHeight = cardHeight * LocalDensity.current.fontScale.coerceAtLeast(1f)
    val contentMargin = if (material && !compact) 16.dp else 12.dp
    LazyColumn(modifier = Modifier.appPageScroll(),
        contentPadding = appListPadding(contentMargin, if (compact) 4.dp else 8.dp),
        verticalArrangement = Arrangement.spacedBy(spacing), overscrollEffect = appOverscrollEffect()) {
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(spacing), verticalAlignment = Alignment.Top) {
                DashboardStatusCard(
                    status = status,
                    gpuMode = when (config.gpuProfile) {
                        "mtk" -> "MTK 模式"
                        "qualcomm" -> "高通模式"
                        else -> "GPU 自动模式"
                    },
                    dark = dark,
                    compact = compact,
                    actionLabel = actionLabel,
                    actionEnabled = connection.connected && (status == DashboardStatus.RESTART_REQUIRED ||
                        (status == DashboardStatus.RELOAD_REQUIRED && backendReady)),
                    onOpenAction = onOpenSystemUiAction,
                    modifier = Modifier.weight(2f).height(statusHeight),
                )
                Column(Modifier.weight(1f).height(statusHeight).clickable(onClickLabel = "权限与设备", onClick = onOpenPermissions),
                    verticalArrangement = Arrangement.spacedBy(spacing)) {
                    StatusTile("Root", if (connection.connected) "可用" else "未连接", Modifier.weight(1f), compact)
                    StatusTile("LSP", if (connection.connected && hostCurrent) "可用" else "未连接", Modifier.weight(1f), compact)
                }
            }
        }
        if (!config.homeEnabled) {
            item {
                Card(modifier = Modifier.fillMaxWidth().height(if (compact) 92.dp else 160.dp)) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("主页监视器已关闭", fontSize = 14.sp, color = dashboardSecondaryColor())
                    }
                }
            }
        } else {
            rows.forEach { row ->
                item(key = row.first().name) {
                    when (row.first()) {
                        HomeCard.CPU -> CpuCard(cpu, compact, dark)
                        HomeCard.GPU -> GpuCard(gpu, compact, dark)
                        else -> Row(horizontalArrangement = Arrangement.spacedBy(spacing)) {
                            for (card in row) {
                                val id = card.metricId
                                val value = when (card) {
                                    HomeCard.SOURCE -> when {
                                        previewShowing != null -> "模拟"
                                        connection.connected -> "Root 后端"
                                        else -> "未连接"
                                    }
                                    HomeCard.SYNC -> {
                                        val age = (sampleTime - receivedAt).takeIf { hasDataSource && receivedAt in 1..sampleTime }
                                        when {
                                            !hasMetricCards -> "无监视项"
                                            age == null -> "等待中"
                                            age < 1000 -> "刚刚"
                                            else -> "${age / 1000} 秒前"
                                        }
                                    }
                                    else -> metricValue(byId[id], samples[id], sampleTime)
                                }
                                MetricTile(card.label, value, Modifier.weight(1f), compact)
                            }
                        }
                    }
                }
            }
        }
        item { Spacer(Modifier.height(8.dp)) }
    }
}

private data class DashboardReadings(
    val samples: Map<String, Monitor.Sample> = emptyMap(),
    val sampleTime: Long = 0,
    val receivedAt: Long = 0,
)

private enum class DashboardStatus(val title: String) {
    WORKING("工作中"),
    OFF("已关闭"),
    PREVIEW("预览中"),
    HIDDEN("未显示"),
    WAITING_HOST("等待 SystemUI"),
    WAITING_CONNECTION("等待连接"),
    RELOAD_REQUIRED("待重新加载"),
    RELOADING("正在重载"),
    RESTART_REQUIRED("需要重启"),
    RESTARTING("正在重启"),
}

@Composable
private fun DashboardStatusCard(
    status: DashboardStatus,
    gpuMode: String,
    dark: Boolean,
    compact: Boolean,
    actionLabel: String?,
    actionEnabled: Boolean,
    onOpenAction: () -> Unit,
    modifier: Modifier,
) {
    val playClick = LocalClickSound.current
    val openAction = { playClick(); onOpenAction() }
    val material = LocalAppUiStyle.current == AppUiStyle.MATERIAL
    val colors = MiuixTheme.colorScheme
    val materialColors = MaterialTheme.colorScheme
    val surface = if (material) materialColors.surfaceContainerLow else colors.surfaceContainer
    val icon = when (status) {
        DashboardStatus.WORKING -> Icons.Rounded.CheckCircleOutline
        DashboardStatus.OFF -> Icons.Rounded.Cancel
        DashboardStatus.PREVIEW -> Icons.Rounded.ScreenshotMonitor
        else -> Icons.Rounded.Schedule
    }
    val iconColor = when (status) {
        DashboardStatus.WORKING -> if (dark) Color(0xFF36D167) else Color(0xFF168234)
        DashboardStatus.OFF -> if (material) materialColors.error else Color(0xFFF72727)
        else -> if (material) materialColors.onSurfaceVariant else colors.onSurfaceContainerVariant
    }
    val colored = status == DashboardStatus.WORKING || status == DashboardStatus.OFF
    val background = when {
        material && status == DashboardStatus.OFF -> materialColors.errorContainer
        !material && !dark && status == DashboardStatus.WORKING -> Color(0xFFDFFAE4)
        !material && !dark && status == DashboardStatus.OFF -> Color(0xFFF8E2E2)
        colored -> iconColor.copy(alpha = if (dark) .17f else .13f).compositeOver(surface)
        else -> surface
    }
    val foreground = when {
        material && status == DashboardStatus.OFF -> materialColors.onErrorContainer
        material -> materialColors.onSurface
        else -> colors.onSurface
    }
    val content: @Composable () -> Unit = {
        Box(Modifier.fillMaxSize()) {
            Box(
                Modifier.matchParentSize().offset(x = 27.dp, y = 31.dp),
                contentAlignment = Alignment.BottomEnd,
            ) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = iconColor.copy(alpha = if (colored) .26f else .22f),
                    modifier = Modifier.size(if (compact) 88.dp else 110.dp),
                )
            }
            val modeShape = RoundedCornerShape(7.dp)
            Column(Modifier.fillMaxSize()
                .padding(horizontal = if (compact) 12.dp else 16.dp, vertical = if (compact) 10.dp else 14.dp)) {
                Text(status.title, fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold, color = foreground)
                if (gpuMode.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(gpuMode, Modifier.background(foreground.copy(alpha = .055f), modeShape)
                        .border(1.dp, foreground.copy(alpha = .12f), modeShape)
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                        fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium, color = foreground, maxLines = 1)
                }
                Spacer(Modifier.weight(1f))
                if (actionLabel != null) {
                    TextButton(actionLabel, onOpenAction, enabled = actionEnabled)
                } else {
                    Text("版本 v${BuildConfig.VERSION_NAME}", fontSize = 12.sp, lineHeight = 16.sp,
                        fontWeight = FontWeight.Medium, color = foreground.copy(alpha = .75f),
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
    if (material) {
        Surface(
            onClick = openAction,
            modifier = modifier,
            shape = MaterialTheme.shapes.large,
            color = background,
            content = content,
        )
    } else {
        MiuixCard(
            modifier = modifier,
            colors = CardDefaults.defaultColors(color = background),
            onClick = openAction,
            showIndication = true,
            pressFeedbackType = PressFeedbackType.Tilt,
        ) { content() }
    }
}

@Composable
private fun StatusTile(title: String, value: String, modifier: Modifier, compact: Boolean) {
    Card(modifier = modifier.fillMaxWidth()) {
        Column(
            Modifier.fillMaxSize().padding(horizontal = if (compact) 8.dp else 14.dp, vertical = if (compact) 5.dp else 8.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(title, fontSize = 12.sp, lineHeight = 16.sp, color = dashboardSecondaryColor(), maxLines = 1)
            Spacer(Modifier.height(2.dp))
            Text(value, fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold,
                color = dashboardContentColor(), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun CpuCard(sample: Monitor.Sample?, compact: Boolean, dark: Boolean) {
    val cores = sample?.text?.substringBefore(' ')?.toIntOrNull() ?: sample?.valuesCount ?: 0
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = if (compact) 12.dp else 20.dp, vertical = if (compact) 10.dp else 18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("CPU", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.width(8.dp))
                Text("$cores 核心", fontSize = 13.sp, color = dashboardSecondaryColor())
            }
            Spacer(Modifier.height(if (compact) 6.dp else 14.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceAround) {
                SummaryMetric(if (sample?.hasUsage == true) "${number(sample.value)}%" else "—", "占用率",
                    Modifier.weight(1f),
                    if (sample?.hasUsage == true) usageTextColor(sample.value, dark) else dashboardSecondaryColor())
                val frequency = if (sample?.hasFrequency == true) frequencyText(sample) else "—"
                SummaryMetric(frequency, "频率（MHz）", Modifier.weight(1f), dashboardContentColor())
            }
            val values = sample?.takeIf { it.hasUsage }?.valuesList.orEmpty()
            if (values.isNotEmpty()) {
                Spacer(Modifier.height(if (compact) 8.dp else 16.dp))
                Text("核心占用", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(if (compact) 4.dp else 8.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.Bottom) {
                    values.forEachIndexed { index, value ->
                        val usage = value.takeIf { it.isFinite() }?.coerceIn(0.0, 100.0)?.toFloat() ?: 0f
                        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("${usage.toInt()}%", fontSize = 9.sp, color = dashboardSecondaryColor(), maxLines = 1)
                            Spacer(Modifier.height(4.dp))
                            Box(Modifier.fillMaxWidth().height(if (compact) 32.dp else 60.dp)
                                .background(dashboardTrackColor(), RoundedCornerShape(4.dp))) {
                                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(usage / 100f)
                                    .background(usageColor(usage.toDouble()), RoundedCornerShape(4.dp)))
                            }
                            Spacer(Modifier.height(2.dp))
                            Text(index.toString(), fontSize = 9.sp, color = dashboardSecondaryColor())
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GpuCard(sample: Monitor.Sample?, compact: Boolean, dark: Boolean) {
    val frequency = if (sample?.hasFrequency == true) "${number(sample.maximum)} MHz" else "—"
    val usage = if (sample?.hasUsage == true) "${number(sample.value)}%" else "—"
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = if (compact) 12.dp else 20.dp, vertical = if (compact) 10.dp else 18.dp)) {
            Text("GPU", fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(if (compact) 6.dp else 14.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceAround) {
                SummaryMetric(frequency, "频率", Modifier.weight(1f), dashboardContentColor())
                SummaryMetric(usage, "占用率", Modifier.weight(1f),
                    if (sample?.hasUsage == true) usageTextColor(sample.value, dark) else dashboardSecondaryColor())
            }
        }
    }
}

@Composable
private fun SummaryMetric(value: String, label: String, modifier: Modifier = Modifier, color: Color) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(2.dp))
        Text(label, fontSize = 12.sp, color = dashboardSecondaryColor())
    }
}

@Composable
private fun MetricTile(title: String, value: String, modifier: Modifier = Modifier, compact: Boolean = false) {
    Card(modifier = modifier) {
        Column(Modifier.fillMaxWidth().padding(vertical = if (compact) 10.dp else 18.dp, horizontal = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(value, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = dashboardContentColor(),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(4.dp))
            Text(title, fontSize = 12.sp, color = dashboardSecondaryColor(), maxLines = 1)
        }
    }
}

@Composable
private fun dashboardContentColor() =
    if (LocalAppUiStyle.current == AppUiStyle.MATERIAL) MaterialTheme.colorScheme.onSurface else MiuixTheme.colorScheme.onSurface

@Composable
private fun dashboardSecondaryColor() =
    if (LocalAppUiStyle.current == AppUiStyle.MATERIAL) MaterialTheme.colorScheme.onSurfaceVariant else MiuixTheme.colorScheme.onSurfaceVariantSummary

@Composable
private fun dashboardTrackColor() =
    if (LocalAppUiStyle.current == AppUiStyle.MATERIAL) MaterialTheme.colorScheme.surfaceContainerHighest else MiuixTheme.colorScheme.surfaceContainerHighest

private fun metricValue(item: Monitor.Item?, sample: Monitor.Sample?, now: Long): String {
    if (item == null || sample == null || !Metrics.isFresh(sample, item.intervalMs, now)) return "—"
    return MetricFormat.value(item, sample, "—")
}

private fun frequencyText(sample: Monitor.Sample): String {
    val low = number(sample.minimum)
    val high = number(sample.maximum)
    return if (low == high) high else "$low–$high"
}

private fun number(value: Double): String = if (value.isFinite()) MetricFormat.number(value, 0) else "—"

private fun usageColor(value: Double): Color = when {
    value < 30 -> Color(0xFF36D167)
    value < 70 -> Color(0xFFFF9500)
    else -> Color(0xFFF72727)
}

private fun usageTextColor(value: Double, dark: Boolean): Color = when {
    dark -> usageColor(value)
    value < 30 -> Color(0xFF177C37)
    value < 70 -> Color(0xFFA95800)
    else -> Color(0xFFB42318)
}
