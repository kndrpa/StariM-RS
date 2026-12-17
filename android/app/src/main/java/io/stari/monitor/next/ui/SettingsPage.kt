package io.stari.monitor.next.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.DisplaySettings
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.ScreenshotMonitor
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Update
import androidx.compose.material.icons.rounded.ViewCompact
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.stari.monitor.next.data.ConnectionStatus
import io.stari.monitor.next.protocol.Monitor

internal val RefreshIntervalRange = 250..60_000

@Composable
internal fun SettingsPage(
    config: Monitor.Configuration?,
    connection: ConnectionStatus,
    model: MonitorViewModel,
    style: AppUiStyle,
    onStyleChange: (AppUiStyle) -> Unit,
    onRestartSystemUi: () -> Unit,
    onOpenAppearance: () -> Unit,
    onOpenHomeLayout: () -> Unit,
    onOpenDataSources: () -> Unit,
    onOpenBackup: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onOpenAbout: () -> Unit,
    checkUpdates: Boolean,
    onCheckUpdatesChange: (Boolean) -> Unit,
    preview: Boolean,
    previewCharging: Boolean,
    onPreviewChargingChange: (Boolean) -> Unit,
) {
    val canEdit = config != null && (connection.connected || preview)
    val interval = config?.itemsList
        ?.filter { it.id != "time" && it.id != "date" }
        ?.map { it.intervalMs }?.distinct()?.singleOrNull()
    var intervalDraft by rememberSaveable { mutableStateOf<String?>(null) }
    val groups = buildList<@Composable () -> Unit> {
        add {
            SettingsSearch(listOf(
                SettingsSearchEntry("主题设置", "颜色 字体 Monet Material Miuix 黑暗 深色 底栏 动画 侧滑 返回 缩放", onOpenAppearance),
                SettingsSearchEntry("首页布局", "卡片 排序 紧凑", onOpenHomeLayout),
                SettingsSearchEntry("数据来源与校准", "GPU CPU 帧率 温度 功耗 倍率 电池 日期 时间 FPS", onOpenDataSources),
                SettingsSearchEntry("统一刷新周期", "采样 频率 毫秒 速度") { intervalDraft = interval?.toString().orEmpty() },
                SettingsSearchEntry("备份与恢复", "导入 导出 文件 JSON 重置", onOpenBackup),
                SettingsSearchEntry("诊断信息", "记录 日志 ZIP 排查", onOpenDiagnostics),
                SettingsSearchEntry("关于", "GitHub 更新 许可 酷安 版本 反馈", onOpenAbout),
            ).filter { canEdit || it.title != "统一刷新周期" })
        }
        add {
            PreferenceGroup("监视器") {
                switch("开启监视器", config?.enabled == true, icon = Icons.Rounded.DisplaySettings, enabled = canEdit) {
                    model.change { setEnabled(it) }
                }
                switch(
                    "监视条微移防烧屏", config?.burnInShift == true,
                    summary = "每 30 秒移 1 像素，左右往返。",
                    icon = Icons.Rounded.SwapHoriz, enabled = canEdit,
                ) {
                    model.change { setBurnInShift(it) }
                }
                switch("主页监视器", config?.homeEnabled == true, icon = Icons.Rounded.Dashboard, enabled = canEdit) {
                    model.change { setHomeEnabled(it) }
                }
                arrow("重启 SystemUI", icon = Icons.Rounded.Refresh, enabled = connection.connected && !preview,
                    onClick = onRestartSystemUi)
                arrow("统一刷新周期", summary = "首页和监视条共用", icon = Icons.Rounded.Speed, enabled = canEdit,
                    detail = if (config != null) interval?.let { "$it ms" } ?: "按项目设置" else null) {
                    intervalDraft = interval?.toString().orEmpty()
                }
                if (!connection.connected && !preview) {
                    arrow(if (connection.connecting) "正在连接 Root…" else "重试 Root 连接",
                        summary = connection.message.takeUnless { connection.connecting },
                        enabled = !connection.connecting, onClick = model::retry)
                }
            }
        }
        add {
            PreferenceGroup("外观") {
                choice("界面风格", AppUiStyle.entries.map { it.label }, style.ordinal, icon = Icons.Rounded.Dashboard) {
                    onStyleChange(AppUiStyle.entries[it])
                }
                arrow("主题设置", summary = "自定义配色、手势和界面缩放", icon = Icons.Rounded.Palette,
                    onClick = onOpenAppearance)
                arrow("首页布局", icon = Icons.Rounded.ViewCompact, onClick = onOpenHomeLayout)
            }
        }
        add {
            PreferenceGroup("工具") {
                arrow("数据来源与校准", summary = "GPU、帧率、电池校准", icon = Icons.Rounded.Memory, onClick = onOpenDataSources)
                arrow("备份与恢复", icon = Icons.Rounded.Save, onClick = onOpenBackup)
                arrow("诊断信息", icon = Icons.Rounded.BugReport, onClick = onOpenDiagnostics)
            }
        }
        if (model.supportsPreview) {
            add {
                PreferenceGroup {
                    switch("应用内预览", preview, summary = "用模拟数据预览监视条", icon = Icons.Rounded.ScreenshotMonitor,
                        onCheckedChange = model::setPreview)
                    if (preview) switch("模拟充电", previewCharging, icon = Icons.Rounded.BatteryChargingFull,
                        onCheckedChange = onPreviewChargingChange)
                }
            }
        }
        add {
            PreferenceGroup {
                switch("启动时检查更新", checkUpdates, summary = "发现新正式版或预发布版时弹窗提醒",
                    icon = Icons.Rounded.Update, onCheckedChange = onCheckUpdatesChange)
                arrow("关于", icon = Icons.Rounded.Info, onClick = onOpenAbout)
            }
        }
    }
    val spacing = Arrangement.spacedBy(14.dp)
    if (style == AppUiStyle.MATERIAL) {
        Column(
            modifier = Modifier.fillMaxWidth()
                .padding(LocalAppPagePadding.current)
                .appPageScroll()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = LocalAppBottomPadding.current + 12.dp),
            verticalArrangement = spacing,
        ) {
            groups.forEach { it() }
        }
    } else {
        LazyColumn(
            modifier = Modifier.appPageScroll(),
            contentPadding = preferenceListPadding(),
            verticalArrangement = spacing,
            overscrollEffect = null,
        ) {
            items(groups) { group -> group() }
        }
    }
    intervalDraft?.let { text ->
        val value = text.trim().toIntOrNull()?.takeIf { it in RefreshIntervalRange }
        WindowDialog(
            show = true, title = "统一刷新周期",
            summary = "输入 250～60000 ms，应用到所有采样项目。之后仍可单独调整。",
            onDismissRequest = { intervalDraft = null },
            confirmText = "应用", confirmEnabled = canEdit && value != null,
            onConfirm = {
                if (value != null) model.changeRefreshIntervals(value)
                intervalDraft = null
            },
        ) {
            TextField(
                value = text, onValueChange = { intervalDraft = it }, label = "刷新周期（ms）",
                modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
        }
    }
}

private val gpuProfiles = listOf("auto" to "自动", "mtk" to "联发科", "qualcomm" to "高通")
private val batteryCurrentUnits = listOf(null to "自动", false to "微安（µA）", true to "毫安（mA）")

@Composable
internal fun DataSourcesPage(config: Monitor.Configuration?, canEdit: Boolean, model: MonitorViewModel) {
    LazyColumn(
        modifier = Modifier.appPageScroll(), contentPadding = preferenceListPadding(),
        verticalArrangement = Arrangement.spacedBy(14.dp), overscrollEffect = appOverscrollEffect(),
    ) {
        if (!canEdit) {
            item { Panel { Hint("连接 Root 后可调整数据源和电池校准。") } }
        }
        if (config != null) {
            item {
                PreferenceGroup("数据源") {
                    choice("GPU 数据源", gpuProfiles.map { it.second }, gpuProfiles.indexOfFirst { it.first == config.gpuProfile },
                        enabled = canEdit, icon = Icons.Rounded.Memory) {
                        model.change { setGpuProfile(gpuProfiles[it].first) }
                    }
                    val fpsSources = Metrics.fpsSources.keys.toList()
                    val fpsSummary = when (config.fpsSource) {
                        "task" -> "Android 报告整个任务的帧率，可能与单个应用图层不同"
                        "timestats" -> "当前应用图层实际呈现的帧率"
                        "fpsgo" -> "联发科内核记录的前台应用帧率"
                        "panel" -> "屏幕刷新节奏，游戏帧率请选自动"
                        else -> "优先系统任务和单图层，再尝试 FPSGO 和多图层统计"
                    }
                    choice("帧率数据源", Metrics.fpsSources.values.toList(), fpsSources.indexOf(config.fpsSource),
                        enabled = canEdit, summary = fpsSummary, icon = Icons.Rounded.Speed) { index ->
                        model.change { setFpsSource(fpsSources[index]) }
                    }
                }
            }
            item {
                PreferenceGroup("电池校准") {
                    val currentUnit = config.batteryCurrentMilliamps.takeIf { config.hasBatteryCurrentMilliamps() }
                    choice("电流上报单位", batteryCurrentUnits.map { it.second },
                        batteryCurrentUnits.indexOfFirst { it.first == currentUnit }, enabled = canEdit,
                        summary = if (currentUnit == null) "根据电池读数自动判断" else null) { index ->
                        model.change {
                            val milliamps = batteryCurrentUnits[index].first
                            if (milliamps == null) clearBatteryCurrentMilliamps() else setBatteryCurrentMilliamps(milliamps)
                        }
                    }
                    item {
                        DraftField("电池功耗倍率", config.powerMultiplier.toString(), canEdit, numeric = true,
                            valid = { it.toDoubleOrNull()?.let { value -> value in 0.1..4.0 } == true },
                            summary = "只用于电池功耗计算",
                            invalidMessage = "范围 0.1～4.0") { model.change { setPowerMultiplier(it.toDouble()) } }
                    }
                }
            }
        }
    }
}
