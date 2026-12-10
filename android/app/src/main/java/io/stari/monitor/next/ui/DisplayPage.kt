package io.stari.monitor.next.ui

import android.content.res.Configuration
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlin.math.roundToInt
import io.stari.monitor.next.layout.ClockPatterns
import io.stari.monitor.next.layout.DisplayProfiles
import io.stari.monitor.next.layout.MonitorBackplates
import io.stari.monitor.next.layout.DisplaySlot
import io.stari.monitor.next.protocol.Monitor
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.IconButton as MiuixIconButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun DisplayPage(
    config: Monitor.Configuration, connected: Boolean, model: MonitorViewModel,
) {
    val actualLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    var landscape by rememberSaveable(actualLandscape) { mutableStateOf(actualLandscape) }
    var expanded by rememberSaveable { mutableStateOf<String?>(null) }
    var section by rememberSaveable { mutableStateOf<String?>(null) }
    var savedSceneIndex by rememberSaveable { mutableStateOf(0) }
    var layoutActions by rememberSaveable { mutableStateOf<String?>(null) }
    val scenes = DisplaySlot.editableScenes
    val sceneIndex = savedSceneIndex.takeIf { it in scenes.indices } ?: 0
    val slot = DisplaySlot(landscape, scenes[sceneIndex])
    val panel = DisplayProfiles.panel(config, slot)
    val canEdit = DisplayProfiles.isEditable(config, slot)
    val profile = DisplayProfiles.stored(config, slot)
    LaunchedEffect(slot) { model.setEditedDisplaySlot(slot) }
    val sorted = remember(profile.itemsList) { profile.itemsList.sortedBy { it.order } }
    val savedOrder by rememberUpdatedState(remember(sorted) { sorted.map { it.id } })
    val fixedIds by rememberUpdatedState(remember(sorted) { sorted.filter { it.freePositioned }.mapTo(hashSetOf()) { it.id } })
    val layouts = remember(sorted) { sorted.associateBy { it.id } }
    val list = rememberLazyListState()
    val density = LocalDensity.current
    val edge = with(density) { 56.dp.toPx() }
    val shape = if (LocalAppUiStyle.current == AppUiStyle.MATERIAL) MaterialTheme.shapes.large else RoundedCornerShape(16.dp)
    val haptic = LocalHapticFeedback.current
    val lockPageSwipe = LocalPageSwipeLock.current
    val reorder = remember(list, slot, edge) { MetricReorder(list, edge) }
    val dragging = reorder.draggedId
    val saveOrder by rememberUpdatedState<(List<String>, () -> Unit) -> Unit> { ids, settled ->
        model.reorderProfile(slot, ids, settled)
    }
    LaunchedEffect(reorder, connected, dragging) {
        if (!connected) reorder.cancel()
        else if (dragging != null) reorder.trackDrag()
    }
    val configuredItems = remember(config.itemsList) { config.itemsList.associateBy { it.id } }
    val rowCount = remember(config, profile) {
        listOf(false, true).maxOf { charging ->
            DisplayProfiles.displayRows(config, DisplayProfiles.resolveCharging(config, profile, charging)).size
        }.coerceAtLeast(1)
    }

    LayoutActions(layoutActions, config, slot, model) { layoutActions = it }
    LazyColumn(state = list, modifier = Modifier.fillMaxSize().padding(LocalAppPagePadding.current).appPageScroll(),
        contentPadding = PaddingValues(start = 16.dp, top = 4.dp, end = 16.dp, bottom = LocalAppBottomPadding.current + 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp), overscrollEffect = appOverscrollEffect()) {
        item("layout-controls") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    ModeSelector(listOf("横屏", "竖屏"), if (landscape) 0 else 1, Modifier.weight(1f)) {
                        val nextLandscape = it == 0
                        if (landscape == nextLandscape) return@ModeSelector
                        reorder.cancel()
                        model.cancelLayoutPreview()
                        landscape = nextLandscape
                        expanded = null
                    }
                    TextButton(text = "布局操作", enabled = connected && reorder.order == null,
                        onClick = { layoutActions = "actions" })
                }
                ModeSelector(listOf("普通", "通知中心"), sceneIndex, Modifier.fillMaxWidth()) { next ->
                    if (sceneIndex == next) return@ModeSelector
                    reorder.cancel()
                    model.cancelLayoutPreview()
                    savedSceneIndex = next
                    expanded = null
                    list.requestScrollToItem(0)
                }
                if (slot.isPanel) {
                    PreferenceGroup {
                        choice("面板显示", listOf("跟随普通布局", "独立设置", "隐藏监视条"), panel.modeValue, connected) {
                            model.cancelLayoutPreview()
                            model.changePanelMode(slot, Monitor.PanelMode.forNumber(it))
                        }
                    }
                }
                if (canEdit) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SettingsGroupButton("布局设置", section == "layout", Modifier.weight(1f)) {
                            section = if (section == "layout") null else "layout"
                            list.requestScrollToItem(0)
                        }
                        SettingsGroupButton("显示样式", section == "style", Modifier.weight(1f)) {
                            section = if (section == "style") null else "style"
                            list.requestScrollToItem(0)
                        }
                    }
                }
            }
        }
        if (!canEdit) return@LazyColumn
        if (section == "layout") item("layout-settings") { Panel() {
            var fineScale by rememberSaveable(landscape) { mutableStateOf(false) }
            if (!slot.isPanel) Choice("全局显示位置", listOf("悬浮窗", "状态栏"), if (config.displayMode == "status_bar") 1 else 0, connected) {
                model.change { setDisplayMode(if (it == 0) "overlay" else "status_bar") }
            }
            ProfileSlider(model, slot, "整体缩放", scalePercent(profile.scalePercent), connected, 50f, 200f, suffix = "%") {
                setScalePercent(it.roundToInt().takeUnless { percent -> percent == 100 } ?: 0)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(if (fineScale) "收起细调" else "缩放细调", onClick = { fineScale = !fineScale })
                TextButton("恢复整体缩放", enabled = connected && profile.scalePercent != 0, onClick = {
                    model.finishProfileEdit(slot) { clearScalePercent() }
                })
            }
            if (fineScale) {
                ProfileSlider(model, slot, "文字缩放", scalePercent(profile.textScalePercent), connected, 50f, 200f, suffix = "%") {
                    setTextScalePercent(it.roundToInt().takeUnless { percent -> percent == 100 } ?: 0)
                }
                ProfileSlider(model, slot, "图形缩放", scalePercent(profile.graphicsScalePercent), connected, 50f, 200f, suffix = "%") {
                    setGraphicsScalePercent(it.roundToInt().takeUnless { percent -> percent == 100 } ?: 0)
                }
                ProfileSlider(model, slot, "间距缩放", scalePercent(profile.spacingScalePercent), connected, 50f, 200f, suffix = "%") {
                    setSpacingScalePercent(it.roundToInt().takeUnless { percent -> percent == 100 } ?: 0)
                }
                val scales = listOf(profile.textScalePercent, profile.graphicsScalePercent, profile.spacingScalePercent)
                TextButton("重置细调", enabled = connected && scales.any { it != 0 && it != 100 }, onClick = {
                    model.finishProfileEdit(slot) {
                        clearTextScalePercent()
                        clearGraphicsScalePercent()
                        clearSpacingScalePercent()
                    }
                })
            }
            ProfileSlider(model, slot, "左侧安全区", profile.safeLeftDp.toFloat(), connected, 0f, 80f) {
                setSafeLeftDp(it.roundToInt())
            }
            ProfileSlider(model, slot, "右侧安全区", profile.safeRightDp.toFloat(), connected, 0f, 80f) {
                setSafeRightDp(it.roundToInt())
            }
            ProfileSlider(model, slot, "整体水平偏移（dp）", profile.offsetXDp.toFloat(), connected, -100f, 100f) {
                setOffsetXDp(it.roundToInt())
            }
            ProfileSlider(model, slot, "整体垂直偏移（dp）", profile.offsetYDp.toFloat(), connected, -100f, 100f) {
                setOffsetYDp(it.roundToInt())
            }
            ProfileSlider(model, slot, "行间距（dp）", profile.rowSpacingDp, connected, -20f, 40f, decimals = 1) {
                setRowSpacingDp(it)
            }
        } }
        if (section == "layout") {
            item("row-heading") {
                Text("分行布局", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp, top = 4.dp))
            }
            items(rowCount, key = { "row-$it" }) { index ->
                Panel("第 ${index + 1} 行") {
                    val row = DisplayProfiles.rowStyle(profile, index)
                    val limit = DisplayProfiles.rowLimit(profile, index)
                    Choice("对齐方式", listOf("居中", "靠左", "靠右"), row.alignment, connected) {
                        model.changeProfile(slot) { DisplayProfiles.editRow(this, index) { setAlignment(it) } }
                    }
                    ProfileSlider(model, slot, "最多显示项目数", limit.toFloat(), connected, 1f, profile.itemsCount.toFloat(), suffix = "项") {
                        DisplayProfiles.editRow(this, index) { setItemsPerRow(it.roundToInt()) }
                    }
                    ProfileSlider(model, slot, "水平偏移（dp）", row.offsetXDp.toFloat(), connected, -100f, 100f) {
                        DisplayProfiles.editRow(this, index) { setOffsetXDp(it.roundToInt()) }
                    }
                    ProfileSlider(model, slot, "行内项目间距", row.itemSpacingDp, connected, -20f, 40f, decimals = 1) {
                        DisplayProfiles.editRow(this, index) { setItemSpacingDp(it) }
                    }
                }
            }
        }
        if (section == "style") {
            item("display-style") { Panel {
                    DisplaySwitch(title = "竖屏显示", checked = config.showPortrait, enabled = connected,
                        onCheckedChange = { model.change { setShowPortrait(it) } })
                    DisplaySwitch(title = "横屏显示", checked = config.showLandscape, enabled = connected,
                        onCheckedChange = { model.change { setShowLandscape(it) } })
                    DisplaySwitch(title = "息屏显示", checked = config.showScreenOff, enabled = connected,
                        onCheckedChange = { model.change { setShowScreenOff(it) } })
                    MonitorTextColorPreference(config, slot, connected) { colors ->
                        model.change { setTextColors(colors) }
                    }
                    DisplaySwitch(title = "文字阴影", checked = DisplayProfiles.textShadow(config, profile), enabled = connected) {
                        model.changeProfile(slot) { setTextShadow(it) }
                    }
                    if (DisplayProfiles.textShadow(config, profile)) {
                        ProfileSlider(model, slot, "阴影强度", DisplayProfiles.textShadowStrength(profile).toFloat(),
                            connected, 0f, DisplayProfiles.MAX_TEXT_SHADOW_STRENGTH.toFloat(), suffix = "%", steps = 0) {
                            setTextShadowStrength(it.roundToInt())
                        }
                    }
                    DisplaySwitch(title = "粗体文字", checked = config.bold, enabled = connected,
                        onCheckedChange = { model.change { setBold(it) } })
            } }
            item("monitor-backplate") {
                Panel("监视器底板") { BackplateSettings(MonitorBackplates.of(profile), connected, model, slot) }
            }
        }
        item("items-heading") { Text("显示项目", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp, top = 4.dp)) }
        val ordered = reorder.order ?: savedOrder
        itemsIndexed(ordered, key = { _, id -> id }) { index, id ->
            val item = configuredItems[id] ?: return@itemsIndexed
            val layout = layouts[id] ?: return@itemsIndexed
            val active = dragging == id
            val movable = connected && !reorder.saving && !layout.freePositioned
            val actions = if (movable && dragging == null) buildList {
                if (ordered.subList(0, index).any { it !in fixedIds }) {
                    add(CustomAccessibilityAction("上移") { reorder.moveAccessible(savedOrder, fixedIds, id, -1, saveOrder) })
                }
                if (ordered.subList(index + 1, ordered.size).any { it !in fixedIds }) {
                    add(CustomAccessibilityAction("下移") { reorder.moveAccessible(savedOrder, fixedIds, id, 1, saveOrder) })
                }
            } else emptyList()
            val card = if (active) Modifier.zIndex(1f).graphicsLayer {
                translationY = reorder.translation(id)
                shadowElevation = 8.dp.toPx()
                this.shape = shape
                clip = true
            }
            else Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null)
            ItemCard(item, layout, connected && dragging == null, expanded == item.id, card, movable, active, actions,
                dragHandle = { modifier, gripOffset ->
                    if (movable) with(reorder) {
                        modifier.lockPageSwipe(lockPageSwipe).dragHandle(
                            id, { savedOrder }, { fixedIds }, gripOffset, haptic, { expanded = null },
                        ) { ids, settled -> saveOrder(ids, settled) }
                    } else modifier
                },
                onToggle = { expanded = if (expanded == item.id) null else item.id },
                onEnabled = { enabled -> model.changeProfileItem(slot, item.id) { setEnabled(enabled) } },
                editor = {
                    ItemEditor(item, layout, config, connected, model, slot,
                        onReset = { model.resetProfileItem(slot, item.id) },
                        updateLayout = { transform -> model.changeProfileItem(slot, item.id, transform) })
                })
        }
    }
}

private fun scalePercent(percent: Int) = if (percent == 0) 100f else percent.toFloat()

@Composable
private fun LayoutActions(
    action: String?, config: Monitor.Configuration, slot: DisplaySlot, model: MonitorViewModel,
    onAction: (String?) -> Unit,
) {
    when (action) {
        "actions" -> WindowDialog(show = true, title = "布局操作", onDismissRequest = { onAction(null) }) {
            TextButton("复制其他布局", onClick = { onAction("copy") })
            TextButton(if (slot.isPanel) "清除面板布局" else "重置当前布局", onClick = { onAction("reset") })
        }
        "copy" -> WindowDialog(show = true, title = "复制到 ${slot.label}", onDismissRequest = { onAction(null) }) {
            for (source in DisplaySlot.editableSlots) {
                if (source == slot || (source.isPanel && !DisplayProfiles.panel(config, source).hasProfile())) continue
                TextButton(source.label, onClick = { model.copyProfile(source, slot); onAction(null) })
            }
        }
        "reset" -> WindowDialog(show = true, title = if (slot.isPanel) "清除面板布局" else "重置当前布局",
            summary = if (slot.isPanel) "清除 ${slot.label} 的独立布局，并恢复跟随普通布局。" else "恢复 ${slot.label} 的默认布局。",
            onDismissRequest = { onAction(null) }, confirmText = if (slot.isPanel) "清除" else "重置",
            onConfirm = { model.resetProfile(slot); onAction(null) })
    }
}

@Composable
internal fun ProfileSlider(model: MonitorViewModel, slot: DisplaySlot, title: String, value: Float, enabled: Boolean,
    min: Float, max: Float, decimals: Int = 0, suffix: String = "dp", steps: Int? = null,
    transform: Monitor.DisplayProfile.Builder.(Float) -> Unit) {
    SliderField(title, value, enabled, min, max, decimals = decimals, suffix = suffix, steps = steps,
        onPreview = { next -> model.previewProfile(slot) { transform(next) } },
        onCancel = model::cancelLayoutPreview) { next -> model.finishProfileEdit(slot) { transform(next) } }
}

@Composable
private fun SettingsGroupButton(title: String, expanded: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val playClick = LocalClickSound.current
    Button(
        onClick = { playClick(); onClick() },
        modifier = modifier.semantics { stateDescription = if (expanded) "已展开" else "已折叠" },
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, fontSize = 14.sp)
            Icon(
                if (expanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = displaySecondaryColor(),
            )
        }
    }
}

@Composable
private fun ItemCard(item: Monitor.Item, layout: Monitor.ItemLayout, connected: Boolean, expanded: Boolean,
    modifier: Modifier, movable: Boolean, dragging: Boolean, actions: List<CustomAccessibilityAction>,
    dragHandle: (Modifier, () -> Float) -> Modifier, onToggle: () -> Unit,
    onEnabled: (Boolean) -> Unit, editor: @Composable () -> Unit) {
    val playClick = LocalClickSound.current
    val name = Metrics.name(item.id)
    val material = LocalAppUiStyle.current == AppUiStyle.MATERIAL
    val change: (Boolean) -> Unit = { playClick(); onEnabled(it) }
    val grip = remember { ReorderGrip() }
    val label = @Composable {
        Text(
            name,
            modifier = Modifier.fillMaxWidth().padding(start = 6.dp, top = 8.dp, bottom = 8.dp),
            fontSize = 16.sp,
            fontWeight = FontWeight.Medium,
        )
    }
    val controls = @Composable {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(layout.enabled, change, connected, name)
            MetricSettingsButton(expanded, connected) { playClick(); onToggle() }
            if (!layout.freePositioned) Box(
                dragHandle(
                    Modifier.size(48.dp).onGloballyPositioned { grip.handle = it }.semantics {
                        contentDescription = "拖动${name}排序"
                        customActions = actions
                    },
                    grip::topInRow,
                ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Rounded.DragIndicator, contentDescription = null, modifier = Modifier.size(22.dp),
                    tint = if (dragging) displayPrimaryColor() else displaySecondaryColor().copy(alpha = if (movable) 1f else .4f),
                )
            }
        }
    }
    Card(modifier = modifier.fillMaxWidth().onGloballyPositioned { grip.row = it }) {
        if (material) {
            ListItem(
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                trailingContent = controls,
                content = label,
            )
        } else {
            BasicComponent(
                insideMargin = PaddingValues(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                endActions = { controls() },
            ) { label() }
        }
        if (expanded) Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) { editor() }
    }
}

@Composable
private fun DisplaySwitch(title: String, checked: Boolean, enabled: Boolean, onCheckedChange: (Boolean) -> Unit) {
    SwitchPreference(title, checked, enabled = enabled, toggleOnRow = false, onCheckedChange = onCheckedChange)
}

private class ReorderGrip {
    var row: LayoutCoordinates? = null
    var handle: LayoutCoordinates? = null

    fun topInRow(): Float {
        val row = row ?: return 0f
        val handle = handle ?: return 0f
        if (!row.isAttached || !handle.isAttached) return 0f
        return handle.positionInRoot().y - row.positionInRoot().y
    }
}

@Composable
private fun MetricSettingsButton(expanded: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val modifier = Modifier.size(48.dp)
    val icon = @Composable {
        Icon(
            painter = painterResource(io.stari.monitor.next.R.drawable.ic_settings_24),
            contentDescription = if (expanded) "收起设置" else "编辑设置",
            tint = if (enabled) displayPrimaryColor() else displaySecondaryColor().copy(alpha = .4f),
            modifier = Modifier.size(22.dp),
        )
    }
    if (LocalAppUiStyle.current == AppUiStyle.MATERIAL) {
        IconButton(onClick = onClick, modifier = modifier, enabled = enabled, content = icon)
    } else {
        MiuixIconButton(onClick = onClick, modifier = modifier, enabled = enabled, cornerRadius = 24.dp, content = icon)
    }
}

@Composable
private fun ItemEditor(item: Monitor.Item, layout: Monitor.ItemLayout, config: Monitor.Configuration,
    connected: Boolean, model: MonitorViewModel, slot: DisplaySlot,
    onReset: () -> Unit,
    updateLayout: (Monitor.ItemLayout.Builder.() -> Unit) -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        EditorGroup("项目设置")
        DisplaySwitch(title = "仅充电时显示", checked = layout.chargingOnly, enabled = connected,
            onCheckedChange = { only -> updateLayout {
                setChargingOnly(only)
                if (!only) clearChargingReplaces()
            } })
        if (layout.chargingOnly && !layout.freePositioned) {
            val targets = DisplayProfiles.stored(config, slot).itemsList
                .filter { it.id != item.id && !it.freePositioned && ((it.enabled && !it.chargingOnly) || it.id == layout.chargingReplaces) }
                .sortedBy { it.order }.map { it.id }
            Choice("充电时", listOf("直接添加") + targets.map { "替换${Metrics.name(it)}" },
                targets.indexOf(layout.chargingReplaces) + 1, connected) { index ->
                updateLayout { setChargingReplaces(targets.getOrNull(index - 1).orEmpty()) }
            }
        }
        LabelSettings(item, layout, connected, changeLayout = updateLayout) { model.changeItem(item.id, it) }
        val valueSizeTitle = when (item.id) {
            "time" -> "时间字号（sp）"
            "date" -> "日期字号（sp）"
            else -> "数值字号（sp）"
        }
        FloatField(valueSizeTitle, item.valueSp, connected, 5f, 32f) { model.changeItem(item.id) { setValueSp(it) } }
        Choice("文字粗细", listOf("跟随整体", "常规", "粗体"), item.textWeight, connected) {
            model.changeItem(item.id) { setTextWeight(it) }
        }
        if (item.id == "time") {
            EditorGroup("时间格式")
            ClockPatternPreference(config, connected) { model.change { setClockPattern(it) } }
            if (config.clockPattern.isEmpty()) {
                DisplaySwitch(title = "24 小时制", checked = config.clock24H,
                    enabled = connected, onCheckedChange = { model.change { setClock24H(it) } })
                DisplaySwitch(title = "显示秒", checked = config.clockSeconds,
                    enabled = connected, onCheckedChange = { model.change { setClockSeconds(it) } })
            }
        } else if (item.id == "date") {
            EditorGroup("日期格式")
            DisplaySwitch(title = "显示年份", checked = config.dateYear,
                enabled = connected, onCheckedChange = { model.change { setDateYear(it) } })
            DisplaySwitch(title = "显示月份", checked = config.dateMonth,
                enabled = connected, onCheckedChange = { model.change { setDateMonth(it) } })
            DisplaySwitch(title = "显示日期", checked = config.dateDay,
                enabled = connected, onCheckedChange = { model.change { setDateDay(it) } })
        } else {
            IntField("刷新周期（ms）", item.intervalMs, connected, RefreshIntervalRange) {
                model.changeItem(item.id) { setIntervalMs(it) }
            }
            val decimals = listOf("整数", "1 位小数", "2 位小数", "智能 · 完整", "智能 · 适中", "智能 · 简短")
            Choice("小数显示", if (item.id == "fps") decimals + "低于 100 时保留 1 位" else decimals, item.decimals, connected) {
                model.changeItem(item.id) { setDecimals(it) }
            }
            val units = when (item.id) {
                "battery_voltage" -> listOf("V", "mV")
                "battery_current" -> listOf("A", "mA")
                "battery_temperature", "cpu_temperature" -> listOf("°C", "C")
                "network" -> listOf("auto", "B/s", "KB/s", "MB/s")
                else -> emptyList()
            }
            if (units.isNotEmpty()) {
                val labels = units.map { if (it == "auto") "自动" else it }
                Choice("计量单位", labels, units.indexOf(item.unit).coerceAtLeast(0), connected) { index ->
                    model.changeItem(item.id) {
                        val nextUnit = units[index]
                        if (unit != nextUnit && (id == "battery_voltage" || id == "battery_current") && unitSuffix.isNotEmpty()) {
                            clearUnitSuffix()
                        }
                        setUnit(nextUnit)
                    }
                }
            }
            val defaultSuffix = when (item.id) {
                "network" -> "/s"
                "fps" -> ""
                else -> item.unit
            }
            val suffixHint = when (item.id) {
                "network" -> "留空可去掉 /s，保留 B、KB 或 MB"
                else -> "留空隐藏单位"
            }
            val suffixTitle = when (item.id) {
                "network" -> "网速后缀"
                "cpu", "gpu" -> "占用率单位"
                else -> "显示单位"
            }
            UnitSuffixField(suffixTitle, MetricFormat.suffix(item, defaultSuffix), suffixHint, connected) { suffix ->
                model.changeItem(item.id) {
                    if (suffix == defaultSuffix) clearUnitSuffix() else setUnitSuffix(suffix)
                }
            }
            ValueColorSettings(item, connected) { model.changeItem(item.id, it) }
        }
        EditorGroup("独立位置")
        DisplaySwitch(title = "自由移动", checked = layout.freePositioned, enabled = connected) {
            updateLayout { setFreePositioned(it) }
        }
        if (layout.freePositioned) {
            Hint("以屏幕顶部中央为起点。正值向右、向下。")
            val screen = LocalConfiguration.current
            val shortSide = minOf(screen.screenWidthDp, screen.screenHeightDp)
            val longSide = maxOf(screen.screenWidthDp, screen.screenHeightDp)
            val halfWidth = ((if (slot.landscape) longSide else shortSide) / 2).coerceIn(1, 1000)
            val height = (if (slot.landscape) shortSide else longSide).coerceIn(1, 1000)
            val xRange = maxOf(halfWidth, kotlin.math.abs(layout.freeXDp)).toFloat()
            val yMin = minOf(-100, layout.freeYDp).toFloat()
            val yMax = maxOf(height, layout.freeYDp).toFloat()
            ProfileSlider(model, slot, "自由水平偏移（dp）", layout.freeXDp.toFloat(), connected, -xRange, xRange) { value ->
                DisplayProfiles.editItem(this, item.id) { setFreeXDp(value.roundToInt()) }
            }
            ProfileSlider(model, slot, "自由垂直偏移（dp）", layout.freeYDp.toFloat(), connected, yMin, yMax) { value ->
                DisplayProfiles.editItem(this, item.id) { setFreeYDp(value.roundToInt()) }
            }
            EditorGroup("独立底板")
            BackplateSettings(MonitorBackplates.of(layout), connected, model, slot, item.id)
        } else {
            ProfileSlider(model, slot, "水平偏移（dp）", layout.offsetXDp.toFloat(), connected, -100f, 100f) { value ->
                DisplayProfiles.editItem(this, item.id) { setOffsetXDp(value.roundToInt()) }
            }
            ProfileSlider(model, slot, "垂直偏移（dp）", layout.offsetYDp.toFloat(), connected, -100f, 100f) { value ->
                DisplayProfiles.editItem(this, item.id) { setOffsetYDp(value.roundToInt()) }
            }
        }
        if (item.id == "cpu" || item.id == "gpu") {
            EditorGroup("显示方式")
            val cpu = item.id == "cpu"
            DisplaySwitch(title = "彩色柱状图", checked = if (cpu) config.cpuBarColored else config.gpuBarColored,
                enabled = connected, onCheckedChange = { colored ->
                    model.change { if (cpu) setCpuBarColored(colored) else setGpuBarColored(colored) }
                })
            DisplaySwitch(title = "占用柱状图", checked = layout.showBar, enabled = connected,
                onCheckedChange = { updateLayout { setShowBar(it) } })
            DisplaySwitch(title = "显示占用率", checked = layout.showUsage, enabled = connected,
                onCheckedChange = { updateLayout { setShowUsage(it) } })
            DisplaySwitch(title = "显示频率", checked = layout.showFrequency, enabled = connected,
                onCheckedChange = { updateLayout { setShowFrequency(it) } })
            if (layout.showFrequency) {
                if (cpu) {
                    Choice("CPU 频率显示", listOf("最低–最高", "仅最高", "仅最低"), layout.cpuFrequencyMode, connected) {
                        updateLayout { setCpuFrequencyMode(it) }
                    }
                    if (layout.cpuFrequencyMode == 0) {
                        Choice("频率范围分隔符", listOf("短横线", "波浪线"), if (item.frequencyUseTilde) 1 else 0, connected) {
                            model.changeItem(item.id) { setFrequencyUseTilde(it == 1) }
                        }
                    }
                }
                DisplaySwitch(title = "频率加括号", checked = !layout.hideFrequencyParentheses, enabled = connected,
                    onCheckedChange = { updateLayout { setHideFrequencyParentheses(!it) } })
                Choice("频率单位格式", listOf("MHz", "GHz", "自动"), item.frequencyUnit, connected) {
                    model.changeItem(item.id) { setFrequencyUnit(it) }
                }
                DisplaySwitch(title = "显示频率单位", checked = layout.showFrequencyUnit, enabled = connected,
                    onCheckedChange = { updateLayout { setShowFrequencyUnit(it) } })
                if (layout.showFrequencyUnit) {
                    val defaultUnit = if (item.frequencyUnit == 1) "GHz" else "MHz"
                    UnitSuffixField("频率后缀", MetricFormat.frequencySuffix(item, defaultUnit), "自定义后缀，留空隐藏", connected) { suffix ->
                        model.changeItem(item.id) {
                            if (suffix == defaultUnit) clearFrequencyUnitSuffix() else setFrequencyUnitSuffix(suffix)
                        }
                    }
                    if (item.hasFrequencyUnitSuffix()) {
                        TextButton("恢复默认频率后缀", enabled = connected, onClick = {
                            model.changeItem(item.id) { clearFrequencyUnitSuffix() }
                        })
                    }
                }
            }
            ProfileSlider(model, slot, "柱状图 ↔ 占用率间距（dp）", layout.barUsageGapDp, connected, -20f, 40f, decimals = 1) { value ->
                DisplayProfiles.editItem(this, item.id) { setBarUsageGapDp(value) }
            }
            ProfileSlider(model, slot, "占用率 ↔ 频率间距（dp）", layout.usageFrequencyGapDp, connected, -20f, 40f, decimals = 1) { value ->
                DisplayProfiles.editItem(this, item.id) { setUsageFrequencyGapDp(value) }
            }
        }
        TextButton(text = "重置此项设置", enabled = connected, onClick = onReset)
    }
}

@Composable
private fun UnitSuffixField(title: String, value: String, summary: String, enabled: Boolean, apply: (String) -> Unit) {
    DraftField(title, value, enabled, summary = summary,
        valid = { it.codePointCount(0, it.length) <= 12 && !it.any(Char::isISOControl) },
        invalidMessage = "最多 12 个可见字符", onApply = apply)
}

@Composable
private fun EditorGroup(title: String) {
    Text(title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
        color = displayPrimaryColor(), modifier = Modifier.padding(top = 8.dp, bottom = 2.dp))
}

@Composable
private fun displayPrimaryColor() =
    if (LocalAppUiStyle.current == AppUiStyle.MATERIAL) MaterialTheme.colorScheme.primary else MiuixTheme.colorScheme.primary

@Composable
internal fun displaySecondaryColor() =
    if (LocalAppUiStyle.current == AppUiStyle.MATERIAL) MaterialTheme.colorScheme.onSurfaceVariant else MiuixTheme.colorScheme.onSurfaceVariantSummary

@Composable
private fun ClockPatternPreference(config: Monitor.Configuration, enabled: Boolean, onChange: (String) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    var draft by rememberSaveable { mutableStateOf("") }
    val valid = ClockPatterns.isValid(draft)
    val time = remember(open) { java.util.Date() }
    TextButton("时间显示格式 · " + config.clockPattern.ifEmpty { "跟随开关" }, enabled = enabled, onClick = {
        draft = config.clockPattern
        open = true
    })
    if (open) WindowDialog(
        show = true, title = "时间显示格式", summary = "例如 H:mm:ss 或 HH:mm，留空使用原有开关。",
        onDismissRequest = { open = false },
        confirmText = "应用", confirmEnabled = enabled && valid,
        onConfirm = { onChange(draft); open = false },
    ) {
        TextField(draft, { draft = it.take(32) }, "自定义格式", singleLine = true, modifier = Modifier.fillMaxWidth())
        Hint(if (valid) "预览  " + ClockPatterns.preview(draft.ifEmpty { ClockPatterns.builtIn(config) }, time)
            else "请检查格式，可用 H、h、K、k、m、s 和 a。")
    }
}
