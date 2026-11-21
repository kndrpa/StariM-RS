package io.stari.monitor.next.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.stari.monitor.next.BuildConfig
import io.stari.monitor.next.data.ConnectionStatus
import io.stari.monitor.next.data.MonitorState
import io.stari.monitor.next.protocol.Monitor
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun Dashboard(state: MonitorState, connection: ConnectionStatus, now: Long,
    previewShowing: Boolean? = null, onRestartSystemUi: (() -> Unit)? = null,
    dark: Boolean = isSystemInDarkTheme()) {
    val tick = now
    val playClick = LocalClickSound.current
    val config = state.snapshot?.config
    val byId = remember(config?.itemsList) { config?.itemsList?.associateBy { it.id }.orEmpty() }
    val hasDataSource = previewShowing != null || connection.connected
    val samples = if (hasDataSource) state.samples else emptyMap()
    val cpu = samples["cpu"].takeIf { Metrics.isFresh(it, byId["cpu"]?.intervalMs ?: 1000, tick) }
    val gpu = samples["gpu"].takeIf { Metrics.isFresh(it, byId["gpu"]?.intervalMs ?: 1000, tick) }
    val host = state.host
    val hostFresh = host != null && host.boottimeMs in (tick - 30_000).coerceAtLeast(1)..tick
    val hostCurrent = hostFresh && host.version == "${BuildConfig.VERSION_NAME}+${BuildConfig.VERSION_CODE}"
    val working = config?.enabled == true && (previewShowing ?: (connection.connected && hostCurrent && host.attached))
    val disabled = config?.enabled == false
    val waitingForHost = previewShowing == null && config?.enabled == true && connection.connected && !hostCurrent
    val title = when {
        working -> "工作中"
        disabled -> "已关闭"
        waitingForHost -> "等待 SystemUI"
        hostCurrent || previewShowing == false -> "未显示"
        else -> "等待连接"
    }
    val colors = MiuixTheme.colorScheme
    val statusBackground = if (dark) when {
        working -> Color(0xFF36D167).copy(alpha = .17f).compositeOver(colors.surfaceContainer)
        disabled -> Color(0xFFF72727).copy(alpha = .16f).compositeOver(colors.surfaceContainer)
        else -> colors.surfaceContainer
    } else when {
        working -> Color(0xFFDFFAE4)
        disabled -> Color(0xFFF8E8E5)
        else -> Color(0xFFF0F0F0)
    }
    val statusText = if (dark) colors.onSurface else Color(0xFF111111)
    val statusIcon = when {
        working -> Icons.Rounded.CheckCircleOutline
        disabled -> Icons.Rounded.Cancel
        else -> Icons.Rounded.Schedule
    }
    val statusTint = when {
        working -> Color(0x3636D167)
        disabled -> Color(0x33F72727)
        else -> Color(0x226D7177)
    }

    LazyColumn(contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
                Card(modifier = Modifier.weight(2f).height(164.dp)
                    .then(if (onRestartSystemUi == null) Modifier else Modifier.clickable(
                        onClickLabel = "重启 SystemUI", role = Role.Button,
                        onClick = { playClick(); onRestartSystemUi() }
                    )),
                    colors = CardDefaults.defaultColors(color = statusBackground)) {
                    Box(Modifier.fillMaxSize()) {
                        Box(Modifier.matchParentSize().offset(x = 50.dp, y = 30.dp), contentAlignment = Alignment.BottomEnd) {
                            Icon(
                                imageVector = statusIcon,
                                contentDescription = null,
                                tint = statusTint,
                                modifier = Modifier.size(120.dp)
                            )
                        }
                        Column(Modifier.fillMaxSize().padding(start = 20.dp, top = 18.dp, end = 16.dp, bottom = 16.dp),
                            verticalArrangement = Arrangement.SpaceBetween) {
                            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                Text(title, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = statusText, maxLines = 2)
                                Box(Modifier.background(statusText.copy(alpha = .08f), RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 3.dp)) {
                                    Text(when (config?.gpuProfile) { "mtk" -> "MTK 模式"; "qualcomm" -> "高通模式"; else -> "GPU 自动模式" },
                                        fontSize = 12.sp, fontWeight = FontWeight.Bold, color = statusText, maxLines = 1)
                                }
                            }
                            Text("版本：${BuildConfig.VERSION_NAME}", fontSize = 12.sp, fontWeight = FontWeight.Bold,
                                color = statusText.copy(alpha = .72f), maxLines = 1)
                        }
                    }
                }
                Column(Modifier.weight(1f).height(164.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    StatusTile("Root", if (connection.connected) "可用" else "未连接", Modifier.weight(1f))
                    StatusTile("LSP", if (connection.connected && hostCurrent) "可用" else "未连接", Modifier.weight(1f))
                }
            }
        }
        if (config?.homeEnabled != true) {
            item {
                Card(modifier = Modifier.fillMaxWidth().height(160.dp)) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("主页监视器已关闭\n可在设置中开启", fontSize = 14.sp,
                            color = MiuixTheme.colorScheme.onSurfaceContainerVariant)
                    }
                }
            }
        } else {
            item { CpuCard(cpu) }
            item { GpuCard(gpu) }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    MetricTile("内存占用", metricValue(byId["ram"], samples["ram"], config, tick), Modifier.weight(1f))
                    MetricTile("ZRAM", metricValue(byId["swap"], samples["swap"], config, tick), Modifier.weight(1f))
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    MetricTile("电池温度", metricValue(byId["battery_temperature"], samples["battery_temperature"], config, tick), Modifier.weight(1f))
                    MetricTile("功耗", metricValue(byId["battery_power"], samples["battery_power"], config, tick), Modifier.weight(1f))
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    val source = when {
                        previewShowing != null -> "模拟"
                        connection.connected -> "Root 后端"
                        else -> "未连接"
                    }
                    MetricTile("数据源", source, Modifier.weight(1f))
                    val age = (now - state.receivedAt).takeIf { hasDataSource && state.receivedAt in 1..now }
                    MetricTile("同步", age?.let { if (it < 1000) "刚刚" else "${it / 1000} 秒前" } ?: "等待中", Modifier.weight(1f))
                }
            }
        }
        item { Spacer(Modifier.height(8.dp)) }
    }
}

@Composable
private fun StatusTile(title: String, value: String, modifier: Modifier = Modifier) {
    Card(modifier = modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.Center) {
            Text(title, fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceContainerVariant)
            Spacer(Modifier.height(2.dp))
            Text(value, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = MiuixTheme.colorScheme.onBackground, maxLines = 1)
        }
    }
}

@Composable
private fun CpuCard(sample: Monitor.Sample?) {
    val cores = sample?.text?.substringBefore(' ')?.toIntOrNull() ?: sample?.valuesCount ?: 0
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("CPU", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.width(8.dp))
                Text("$cores 核心", fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceContainerVariant)
            }
            Spacer(Modifier.height(14.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceAround) {
                SummaryMetric(if (sample?.hasUsage == true) "${number(sample.value)}%" else "—", "占用率",
                    Modifier.weight(1f),
                    if (sample?.hasUsage == true) usageColor(sample.value) else MiuixTheme.colorScheme.onSurfaceContainerVariant)
                val frequency = if (sample?.hasFrequency == true) frequencyText(sample) else "—"
                SummaryMetric(frequency, "频率", Modifier.weight(1f), MiuixTheme.colorScheme.onBackground)
            }
            val values = sample?.takeIf { it.hasUsage }?.valuesList.orEmpty()
            if (values.isNotEmpty()) {
                Spacer(Modifier.height(16.dp))
                Text("核心占用", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.Bottom) {
                    values.forEachIndexed { index, value ->
                        val usage = value.takeIf { it.isFinite() }?.coerceIn(0.0, 100.0)?.toFloat() ?: 0f
                        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("${usage.toInt()}%", fontSize = 9.sp, color = MiuixTheme.colorScheme.onSurfaceContainerVariant, maxLines = 1)
                            Spacer(Modifier.height(4.dp))
                            Box(Modifier.fillMaxWidth().height(60.dp)
                                .background(MiuixTheme.colorScheme.surfaceContainerHighest, RoundedCornerShape(4.dp))) {
                                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(usage / 100f)
                                    .background(usageColor(usage.toDouble()), RoundedCornerShape(4.dp)))
                            }
                            Spacer(Modifier.height(2.dp))
                            Text(index.toString(), fontSize = 9.sp, color = MiuixTheme.colorScheme.onSurfaceContainerVariant)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GpuCard(sample: Monitor.Sample?) {
    val frequency = if (sample?.hasFrequency == true) "${number(sample.maximum)} MHz" else "—"
    val usage = if (sample?.hasUsage == true) "${number(sample.value)}%" else "—"
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 18.dp)) {
            Text("GPU", fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(14.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceAround) {
                SummaryMetric(frequency, "频率", Modifier.weight(1f), MiuixTheme.colorScheme.onBackground)
                SummaryMetric(usage, "占用率", Modifier.weight(1f), if (sample?.hasUsage == true) usageColor(sample.value) else MiuixTheme.colorScheme.onSurfaceContainerVariant)
            }
        }
    }
}

@Composable
private fun SummaryMetric(value: String, label: String, modifier: Modifier = Modifier, color: Color) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(2.dp))
        Text(label, fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceContainerVariant)
    }
}

@Composable
private fun MetricTile(title: String, value: String, modifier: Modifier = Modifier) {
    Card(modifier = modifier) {
        Column(Modifier.fillMaxWidth().padding(vertical = 18.dp, horizontal = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(value, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = MiuixTheme.colorScheme.onBackground,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(4.dp))
            Text(title, fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceContainerVariant, maxLines = 1)
        }
    }
}

private fun metricValue(item: Monitor.Item?, sample: Monitor.Sample?, config: Monitor.Configuration?, now: Long): String {
    if (item == null || config == null) return "—"
    return Metrics.value(item, sample, config, now)
}

private fun frequencyText(sample: Monitor.Sample): String {
    val low = number(sample.minimum)
    val high = number(sample.maximum)
    return if (low == high) "$high MHz" else "$low–$high MHz"
}

private fun number(value: Double): String = if (!value.isFinite()) "—" else String.format(java.util.Locale.US, "%.0f", value)

private fun usageColor(value: Double): Color = when {
    value < 30 -> Color(0xFF36D167)
    value < 70 -> Color(0xFFFF9500)
    else -> Color(0xFFF72727)
}
