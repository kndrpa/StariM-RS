package io.stari.monitor.next.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Info
import androidx.compose.foundation.clickable
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.stari.monitor.next.protocol.Monitor
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun SettingsPage(config: Monitor.Configuration, connected: Boolean, model: MonitorViewModel,
    onExport: () -> Unit, onImport: () -> Unit, onReset: () -> Unit, onRestartSystemUi: () -> Unit,
    onOpenDiagnostics: () -> Unit, onOpenAbout: () -> Unit,
    preview: Boolean = false, onPreviewChange: ((Boolean) -> Unit)? = null,
    previewCharging: Boolean = false, onPreviewChargingChange: (Boolean) -> Unit = {},
    appearanceSettings: (@Composable () -> Unit)? = null) {
    val playClick = LocalClickSound.current
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item { SettingsSection("显示控制") {
            Button(onClick = { playClick(); onRestartSystemUi() }, enabled = connected && !preview,
                modifier = Modifier.fillMaxWidth()) { Text("重启 SystemUI") }
            Spacer(Modifier.height(8.dp))
            SwitchPreference(title = "开启监视器", summary = "关闭后状态栏或悬浮窗监视器立即隐藏",
                checked = config.enabled, enabled = connected,
                onCheckedChange = { model.change { setEnabled(it) } })
            SwitchPreference(title = "主页监视器", summary = "开启后主页持续采集并显示性能数据",
                checked = config.homeEnabled, enabled = connected,
                onCheckedChange = { model.change { setHomeEnabled(it) } })
            if (onPreviewChange != null) {
                SwitchPreference(title = "应用内预览", checked = preview, onCheckedChange = onPreviewChange)
                if (preview) SwitchPreference(title = "模拟充电", checked = previewCharging,
                    onCheckedChange = onPreviewChargingChange)
            }
        } }
        if (appearanceSettings != null) item { appearanceSettings() }
        item { SettingsSection("硬件设置") {
            val profiles = listOf("auto", "mtk", "qualcomm")
            Choice("GPU 数据源", listOf("自动", "联发科", "高通"), profiles.indexOf(config.gpuProfile).coerceAtLeast(0), connected) { model.change { setGpuProfile(profiles[it]) } }
        } }
        item { SettingsSection("电池") {
            DraftField("电池功耗倍率", config.powerMultiplier.toString(), connected, numeric = true,
                valid = { it.toDoubleOrNull()?.let { value -> value in 0.1..4.0 } == true },
                invalidMessage = "范围 0.1～4.0") { model.change { setPowerMultiplier(it.toDouble()) } }
        } }
        item { SettingsSection("备份与恢复") {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TextButton(text = "导出备份", onClick = onExport, enabled = connected && !preview, modifier = Modifier.weight(1f))
                    TextButton(text = "导入备份", onClick = onImport, enabled = connected && !preview, modifier = Modifier.weight(1f))
                }
                TextButton(text = "恢复默认设置", onClick = onReset, enabled = connected, modifier = Modifier.fillMaxWidth())
            }
        } }
        item { SettingsSection("更多") {
            SettingsLink("诊断信息", "查看连接、宿主状态和数据源", onOpenDiagnostics)
        } }
        item { AboutTile("关于", Icons.Rounded.Info, onClick = onOpenAbout) }
    }
}

internal enum class AppThemeMode(val label: String) {
    SYSTEM("跟随系统"), LIGHT("浅色"), DARK("深色")
}

@Composable
internal fun AppearanceSettings(theme: AppThemeMode, onThemeChange: (AppThemeMode) -> Unit,
    clickSounds: Boolean, onClickSoundsChange: (Boolean) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        SettingsSection("主题") {
            ModeSelector(AppThemeMode.entries.map { it.label }, theme.ordinal, Modifier.fillMaxWidth()) {
                onThemeChange(AppThemeMode.entries[it])
            }
        }
        SettingsSection("音效") {
            SwitchPreference(title = "点击音效", checked = clickSounds, onCheckedChange = onClickSoundsChange)
        }
    }
}

@Composable
private fun SettingsLink(title: String, summary: String, onClick: () -> Unit) {
    val playClick = LocalClickSound.current
    Row(Modifier.fillMaxWidth().clickable { playClick(); onClick() }.padding(vertical = 12.dp),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            Hint(summary)
        }
        Text("›", fontSize = 24.sp, color = MiuixTheme.colorScheme.onSurfaceContainerVariant)
    }
}

@Composable
private fun SettingsSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
            color = MiuixTheme.colorScheme.onSurfaceContainerVariant, modifier = Modifier.padding(start = 8.dp))
        Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            content = content)
    }
}
