package io.stari.monitor.next.ui

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DragIndicator
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlin.math.roundToInt
import io.stari.monitor.next.layout.DisplayProfiles
import io.stari.monitor.next.protocol.Monitor
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun DisplayPage(
    config: Monitor.Configuration, connected: Boolean, model: MonitorViewModel,
    onReorder: (Boolean, List<String>, () -> Unit) -> Unit = model::reorderProfile
) {
    val actualLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    var landscape by rememberSaveable(actualLandscape) { mutableStateOf(actualLandscape) }
    var expanded by rememberSaveable { mutableStateOf<String?>(null) }
    var section by rememberSaveable { mutableStateOf<String?>(null) }
    val profile = DisplayProfiles.stored(config, landscape)
    val sorted = profile.itemsList.sortedBy { it.order }
    val savedOrder by rememberUpdatedState(sorted.map { it.id })
    val layouts = sorted.associateBy { it.id }
    val list = rememberLazyListState()
    val density = LocalDensity.current
    val edge = with(density) { 56.dp.toPx() }
    val gripTop = with(density) { 5.dp.roundToPx().toFloat() }
    val haptic = LocalHapticFeedback.current
    val reorder = remember(list, landscape, edge) { MetricReorder(list, edge) }
    val dragging = reorder.draggedId
    val saveOrder by rememberUpdatedState<(List<String>, () -> Unit) -> Unit> { ids, settled ->
        onReorder(landscape, ids, settled)
    }
    LaunchedEffect(reorder, connected, dragging) {
        if (!connected) reorder.cancel()
        else if (dragging != null) reorder.scrollWhileDragging()
    }
    val configuredItems = config.itemsList.associateBy { it.id }
    val rowCount = remember(config, profile) {
        listOf(false, true).maxOf { charging ->
            DisplayProfiles.displayRows(config, DisplayProfiles.resolveCharging(config, profile, charging)).size
        }.coerceAtLeast(1)
    }

    Column {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            ModeSelector(listOf("横屏", "竖屏"), if (landscape) 0 else 1, Modifier.weight(1f)) {
                val nextLandscape = it == 0
                if (landscape == nextLandscape) return@ModeSelector
                reorder.cancel()
                model.cancelLayoutPreview()
                landscape = nextLandscape
                expanded = null
            }
            TextButton(text = if (landscape) "复制竖屏布局" else "复制横屏布局", enabled = connected && reorder.order == null,
                onClick = { model.copyProfile(landscape) })
        }
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SettingsGroupButton("布局设置", section == "layout", Modifier.weight(1f)) {
                section = if (section == "layout") null else "layout"
                list.requestScrollToItem(0)
            }
            SettingsGroupButton("显示样式", section == "style", Modifier.weight(1f)) {
                section = if (section == "style") null else "style"
                list.requestScrollToItem(0)
            }
        }
        LazyColumn(state = list, modifier = Modifier.weight(1f), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (section == "layout") item("layout-settings") { Panel() {
                Choice("显示位置", listOf("悬浮窗", "状态栏"), if (config.displayMode == "status_bar") 1 else 0, connected) {
                    model.change { setDisplayMode(if (it == 0) "overlay" else "status_bar") }
                }
                ProfileSlider(model, landscape, "左侧安全区", profile.safeLeftDp.toFloat(), connected, 0f, 80f) {
                    setSafeLeftDp(it.roundToInt())
                }
                ProfileSlider(model, landscape, "右侧安全区", profile.safeRightDp.toFloat(), connected, 0f, 80f) {
                    setSafeRightDp(it.roundToInt())
                }
                ProfileSlider(model, landscape, "整体水平偏移（dp）", profile.offsetXDp.toFloat(), connected, -100f, 100f) {
                    setOffsetXDp(it.roundToInt())
                }
                ProfileSlider(model, landscape, "整体垂直偏移（dp）", profile.offsetYDp.toFloat(), connected, -100f, 100f) {
                    setOffsetYDp(it.roundToInt())
                }
                ProfileSlider(model, landscape, "行间距（dp）", profile.rowSpacingDp, connected, -20f, 40f, decimals = 1) {
                    setRowSpacingDp(it)
                }
                TextButton(text = if (landscape) "重置横屏布局" else "重置竖屏布局", enabled = connected,
                    onClick = { model.resetProfile(landscape) })
            } }
            if (section == "layout") {
                item("row-heading") {
                    Text("分行布局", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp, top = 4.dp))
                }
                items(rowCount, key = { "row-$it" }) { index ->
                    Panel("第 ${index + 1} 行") {
                        val row = DisplayProfiles.rowStyle(profile, index)
                        val limit = DisplayProfiles.rowLimit(profile, index)
                        ProfileSlider(model, landscape, "最多显示项目数", limit.toFloat(), connected, 1f, 13f, suffix = "项") {
                            DisplayProfiles.editRow(this, index) { setItemsPerRow(it.roundToInt()) }
                        }
                        ProfileSlider(model, landscape, "水平偏移（dp）", row.offsetXDp.toFloat(), connected, -100f, 100f) {
                            DisplayProfiles.editRow(this, index) { setOffsetXDp(it.roundToInt()) }
                        }
                        ProfileSlider(model, landscape, "行内项目间距", row.itemSpacingDp, connected, -20f, 40f, decimals = 1) {
                            DisplayProfiles.editRow(this, index) { setItemSpacingDp(it) }
                        }
                    }
                }
            }
            if (section == "style") item("display-style") { Panel() {
                SwitchPreference(title = "竖屏显示", checked = config.showPortrait, enabled = connected,
                    onCheckedChange = { model.change { setShowPortrait(it) } })
                SwitchPreference(title = "横屏显示", checked = config.showLandscape, enabled = connected,
                    onCheckedChange = { model.change { setShowLandscape(it) } })
                SwitchPreference(title = "息屏显示", checked = config.showScreenOff, enabled = connected,
                    onCheckedChange = { model.change { setShowScreenOff(it) } })
                SwitchPreference(title = "跟随系统颜色", checked = config.autoTint, enabled = connected,
                    onCheckedChange = { model.change { setAutoTint(it) } })
                if (!config.autoTint) DraftField("文字颜色 ARGB", "%08X".format(config.textColor), connected,
                    valid = { it.matches(Regex("[0-9a-fA-F]{8}")) }, summary = "8 位十六进制") {
                    model.change { setTextColor(it.toLong(16).toInt()) }
                }
                SwitchPreference(title = "粗体文字", checked = config.bold, enabled = connected,
                    onCheckedChange = { model.change { setBold(it) } })
            } }
            item("items-heading") { Text("显示项目", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp, top = 4.dp)) }
            val ordered = reorder.order ?: savedOrder
            itemsIndexed(ordered, key = { _, id -> id }) { index, id ->
                val item = configuredItems[id] ?: return@itemsIndexed
                val layout = layouts[id] ?: return@itemsIndexed
                val active = dragging == id
                val movable = connected && !reorder.saving
                val handle = if (movable) with(reorder) {
                    Modifier.dragHandle(id, { savedOrder }, gripTop, haptic, { expanded = null }) { ids, settled ->
                        saveOrder(ids, settled)
                    }
                } else Modifier
                val actions = if (movable && dragging == null) buildList {
                    if (index > 0) add(CustomAccessibilityAction("上移") { reorder.moveAccessible(savedOrder, id, -1, saveOrder) })
                    if (index < ordered.lastIndex) add(CustomAccessibilityAction("下移") { reorder.moveAccessible(savedOrder, id, 1, saveOrder) })
                } else emptyList()
                val card = if (active) Modifier.zIndex(1f).graphicsLayer { translationY = reorder.translation(id) }
                    .shadow(8.dp, RoundedCornerShape(16.dp))
                else Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null)
                ItemCard(item, layout, connected && dragging == null, expanded == item.id, card, handle, movable, active, actions,
                    onToggle = { expanded = if (expanded == item.id) null else item.id },
                    onEnabled = { enabled -> model.changeProfileItem(landscape, item.id) { setEnabled(enabled) } },
                    editor = {
                        ItemEditor(item, layout, config, connected, model, landscape,
                            onReset = { model.resetProfileItem(landscape, item.id) },
                            updateLayout = { transform -> model.changeProfileItem(landscape, item.id, transform) })
                    })
            }
        }
    }
}

@Composable
private fun ProfileSlider(model: MonitorViewModel, landscape: Boolean, title: String, value: Float, enabled: Boolean,
    min: Float, max: Float, decimals: Int = 0, suffix: String = "dp",
    transform: Monitor.DisplayProfile.Builder.(Float) -> Unit) {
    SliderField(title, value, enabled, min, max, decimals = decimals, suffix = suffix,
        onPreview = { next -> model.previewProfile(landscape) { transform(next) } },
        onCancel = model::cancelLayoutPreview) { next -> model.finishProfileEdit(landscape) { transform(next) } }
}

@Composable
private fun SettingsGroupButton(title: String, expanded: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val playClick = LocalClickSound.current
    Row(modifier.clip(RoundedCornerShape(12.dp))
        .background(MiuixTheme.colorScheme.onSurfaceContainerVariant.copy(alpha = .06f))
        .clickable(role = Role.Button) { playClick(); onClick() }.heightIn(min = 44.dp).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(title, modifier = Modifier.weight(1f), fontSize = 14.sp)
        Icon(if (expanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
            contentDescription = null, modifier = Modifier.size(18.dp), tint = MiuixTheme.colorScheme.onSurfaceContainerVariant)
    }
}

@Composable
private fun ItemCard(item: Monitor.Item, layout: Monitor.ItemLayout, connected: Boolean, expanded: Boolean,
    modifier: Modifier, handle: Modifier, movable: Boolean, dragging: Boolean,
    actions: List<CustomAccessibilityAction>, onToggle: () -> Unit,
    onEnabled: (Boolean) -> Unit, editor: @Composable () -> Unit) {
    val playClick = LocalClickSound.current
    Card(modifier = modifier.fillMaxWidth(), insideMargin = PaddingValues(start = 14.dp, end = 6.dp, top = 5.dp, bottom = 5.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).clickable(enabled = connected) { playClick(); onEnabled(!layout.enabled) }
                .padding(vertical = 8.dp)) {
                Text(Metrics.name(item.id), fontSize = 16.sp, fontWeight = FontWeight.Medium)
            }
            Switch(checked = layout.enabled, onCheckedChange = { playClick(); onEnabled(it) }, enabled = connected)
            IconButton(onClick = { playClick(); onToggle() }, enabled = connected, modifier = Modifier.size(48.dp)) {
                Icon(painter = painterResource(io.stari.monitor.next.R.drawable.ic_settings_24),
                    contentDescription = if (expanded) "收起设置" else "编辑设置",
                    tint = MiuixTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
            }
            val name = Metrics.name(item.id)
            Box(Modifier.size(48.dp).semantics {
                contentDescription = "拖动${name}排序"
                customActions = actions
            }.then(handle), contentAlignment = Alignment.Center) {
                val colors = MiuixTheme.colorScheme
                Icon(Icons.Rounded.DragIndicator, contentDescription = null, modifier = Modifier.size(22.dp),
                    tint = if (dragging) colors.primary else colors.onSurfaceContainerVariant.copy(alpha = if (movable) 1f else .4f))
            }
        }
        if (expanded) editor()
    }
}

@Composable
private fun ItemEditor(item: Monitor.Item, layout: Monitor.ItemLayout, config: Monitor.Configuration,
    connected: Boolean, model: MonitorViewModel, landscape: Boolean,
    onReset: () -> Unit,
    updateLayout: (Monitor.ItemLayout.Builder.() -> Unit) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        EditorGroup("项目设置")
        SwitchPreference(title = "仅充电时显示", checked = layout.chargingOnly, enabled = connected,
            onCheckedChange = { only -> updateLayout {
                setChargingOnly(only)
                if (!only) clearChargingReplaces()
            } })
        if (layout.chargingOnly) {
            val targets = DisplayProfiles.stored(config, landscape).itemsList
                .filter { it.id != item.id && ((it.enabled && !it.chargingOnly) || it.id == layout.chargingReplaces) }
                .sortedBy { it.order }.map { it.id }
            Choice("充电时", listOf("直接添加") + targets.map { "替换${Metrics.name(it)}" },
                targets.indexOf(layout.chargingReplaces) + 1, connected) { index ->
                updateLayout { setChargingReplaces(targets.getOrNull(index - 1).orEmpty()) }
            }
        }
        DraftField("标签", item.label, connected,
            valid = { it.codePointCount(0, it.length) <= 24 && !it.any(Char::isISOControl) },
            summary = "留空隐藏", invalidMessage = "最多 24 个可见字符") {
            model.changeItem(item.id) { setLabel(it) }
        }
        if (item.id == "time") {
            EditorGroup("时间格式")
            SwitchPreference(title = "24 小时制", checked = config.clock24H,
                enabled = connected, onCheckedChange = { model.change { setClock24H(it) } })
            SwitchPreference(title = "显示秒", checked = config.clockSeconds,
                enabled = connected, onCheckedChange = { model.change { setClockSeconds(it) } })
        } else if (item.id == "date") {
            EditorGroup("日期格式")
            SwitchPreference(title = "显示年份", checked = config.dateYear,
                enabled = connected, onCheckedChange = { model.change { setDateYear(it) } })
            SwitchPreference(title = "显示月份", checked = config.dateMonth,
                enabled = connected, onCheckedChange = { model.change { setDateMonth(it) } })
            SwitchPreference(title = "显示日期", checked = config.dateDay,
                enabled = connected, onCheckedChange = { model.change { setDateDay(it) } })
        } else {
            FloatField("标签字号（sp）", item.labelSp, connected, 5f, 32f) { model.changeItem(item.id) { setLabelSp(it) } }
            FloatField("数值字号（sp）", item.valueSp, connected, 5f, 32f) { model.changeItem(item.id) { setValueSp(it) } }
            IntField("刷新周期（ms）", item.intervalMs, connected, 250..60000) { model.changeItem(item.id) { setIntervalMs(it) } }
            val decimals = listOf("整数", "1 位小数", "2 位小数", "智能 · 完整", "智能 · 适中", "智能 · 简短")
            Choice("小数显示", if (item.id == "fps") decimals + "低于 100 时保留 1 位" else decimals, item.decimals, connected) {
                model.changeItem(item.id) { setDecimals(it) }
            }
            val units = when (item.id) {
                "battery_voltage" -> listOf("V", "mV")
                "battery_current" -> listOf("A", "mA")
                "battery_temperature", "cpu_temperature" -> listOf("°C", "C")
                "network" -> listOf("auto", "B/s", "KB/s", "MB/s")
                else -> listOf(item.unit)
            }
            Choice("单位", units, units.indexOf(item.unit).coerceAtLeast(0), connected) { index ->
                model.changeItem(item.id) { setUnit(units[index]) }
            }
        }
        EditorGroup("独立位置")
        ProfileSlider(model, landscape, "水平偏移（dp）", DisplayProfiles.offsetX(layout).toFloat(), connected, -100f, 100f) { value ->
            DisplayProfiles.editItem(this, item.id) { DisplayProfiles.setOffsetX(this, value.roundToInt()) }
        }
        ProfileSlider(model, landscape, "垂直偏移（dp）", DisplayProfiles.offsetY(layout).toFloat(), connected, -100f, 100f) { value ->
            DisplayProfiles.editItem(this, item.id) { DisplayProfiles.setOffsetY(this, value.roundToInt()) }
        }
        if (item.id == "cpu" || item.id == "gpu") {
            EditorGroup("显示方式")
            val cpu = item.id == "cpu"
            SwitchPreference(title = "彩色柱状图", checked = if (cpu) config.cpuBarColored else config.gpuBarColored,
                enabled = connected, onCheckedChange = { colored ->
                    model.change { if (cpu) setCpuBarColored(colored) else setGpuBarColored(colored) }
                })
            SwitchPreference(title = "占用柱状图", checked = layout.showBar, enabled = connected,
                onCheckedChange = { updateLayout { setShowBar(it) } })
            SwitchPreference(title = "显示占用率", checked = layout.showUsage, enabled = connected,
                onCheckedChange = { updateLayout { setShowUsage(it) } })
            SwitchPreference(title = "显示频率", checked = layout.showFrequency, enabled = connected,
                onCheckedChange = { updateLayout { setShowFrequency(it) } })
            if (layout.showFrequency) SwitchPreference(title = "显示 MHz", checked = layout.showFrequencyUnit, enabled = connected,
                onCheckedChange = { updateLayout { setShowFrequencyUnit(it) } })
            ProfileSlider(model, landscape, "柱状图 ↔ 占用率间距（dp）", layout.barUsageGapDp, connected, -20f, 40f, decimals = 1) { value ->
                DisplayProfiles.editItem(this, item.id) { setBarUsageGapDp(value) }
            }
            ProfileSlider(model, landscape, "占用率 ↔ 频率间距（dp）", layout.usageFrequencyGapDp, connected, -20f, 40f, decimals = 1) { value ->
                DisplayProfiles.editItem(this, item.id) { setUsageFrequencyGapDp(value) }
            }
        }
        TextButton(text = "重置此项全部设置", enabled = connected, onClick = onReset)
    }
}

@Composable
private fun EditorGroup(title: String) {
    Text(title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
        color = MiuixTheme.colorScheme.primary, modifier = Modifier.padding(top = 8.dp, bottom = 2.dp))
}
