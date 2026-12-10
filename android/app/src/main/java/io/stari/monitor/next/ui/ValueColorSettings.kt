package io.stari.monitor.next.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import io.stari.monitor.next.layout.ValueColors
import io.stari.monitor.next.protocol.Monitor

@Composable
internal fun ValueColorSettings(
    item: Monitor.Item,
    enabled: Boolean,
    update: (Monitor.Item.Builder.() -> Unit) -> Unit,
) {
    val unit = ValueColors.unit(item.id) ?: return
    val rules = item.valueColorRulesList
    var expanded by rememberSaveable(item.id) { mutableStateOf(false) }
    var editing by rememberSaveable(item.id) { mutableStateOf(false) }
    var originalRuleBytes by rememberSaveable(item.id) { mutableStateOf<ByteArray?>(null) }
    SwitchPreference(title = "按数值变色", checked = item.valueColorsEnabled, enabled = enabled, toggleOnRow = false) {
        update { setValueColorsEnabled(it) }
    }
    if (!item.valueColorsEnabled) return
    TextButton(if (expanded) "收起颜色规则" else "颜色规则（${rules.size}）", onClick = { expanded = !expanded })
    if (!expanded) return

    SwitchPreference(title = "连标签一起变色", checked = item.colorLabel, enabled = enabled, toggleOnRow = false) {
        update { setColorLabel(it) }
    }
    for (rule in rules) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(16.dp).background(Color(rule.color), CircleShape))
            TextButton(describe(rule, unit), modifier = Modifier.weight(1f), enabled = enabled,
                onClick = { originalRuleBytes = rule.toByteArray(); editing = true })
            TextButton("删除", enabled = enabled, onClick = {
                update {
                    val currentIndex = valueColorRulesList.indexOf(rule)
                    if (currentIndex >= 0) removeValueColorRules(currentIndex)
                }
            })
        }
    }
    TextButton("添加范围", enabled = enabled && rules.size < ValueColors.MaxRules,
        onClick = { originalRuleBytes = null; editing = true })
    if (rules.isEmpty()) example(item.id)?.let { example ->
        TextButton("填入示例", enabled = enabled, onClick = {
            update { if (valueColorRulesCount == 0) addAllValueColorRules(example) }
        })
    }
    if (enabled && editing) {
        val previous = originalRuleBytes?.let(Monitor.ValueColorRule::parseFrom)
        if (previous != null && previous !in rules) {
            WindowDialog(show = true, title = "颜色规则已更新", summary = "请重新选择要编辑的范围。",
                onDismissRequest = { editing = false }, dismissText = "知道了")
            return
        }
        ValueColorRuleDialog(item.id, unit, previous, rules.filterNot { it == previous },
            onDismiss = { editing = false }) { next ->
            update {
                val updated = valueColorRulesList.toMutableList()
                if (previous == null || updated.remove(previous)) {
                    updated.add(next)
                    updated.sortBy { if (it.hasMinimum()) it.minimum else Double.NEGATIVE_INFINITY }
                    clearValueColorRules().addAllValueColorRules(updated)
                }
            }
            editing = false
        }
    }
}

private const val Red = 0xffe53935.toInt()
private const val Orange = 0xffe57c00.toInt()

private fun example(id: String): List<Monitor.ValueColorRule>? = when (id) {
    "battery_level" -> listOf(
        Monitor.ValueColorRule.newBuilder().setMaximum(10.0).setColor(Red).build(),
        Monitor.ValueColorRule.newBuilder().setMinimum(10.0).setExcludeMinimum(true).setMaximum(20.0).setColor(Orange).build(),
    )
    "cpu_temperature" -> heatExample(75.0, 85.0)
    "battery_temperature" -> heatExample(40.0, 45.0)
    "battery_power" -> listOf(Monitor.ValueColorRule.newBuilder().setMinimum(8.0).setColor(Red).build())
    else -> null
}

private fun heatExample(warm: Double, hot: Double) = listOf(
    Monitor.ValueColorRule.newBuilder().setMinimum(warm).setMaximum(hot).setExcludeMaximum(true).setColor(Orange).build(),
    Monitor.ValueColorRule.newBuilder().setMinimum(hot).setColor(Red).build(),
)

private fun describe(rule: Monitor.ValueColorRule, unit: String): String {
    fun bound(value: Double) = value.toString().removeSuffix(".0")
    val minimum = "${if (rule.excludeMinimum) ">" else "≥"} ${bound(rule.minimum)}"
    val maximum = "${if (rule.excludeMaximum) "<" else "≤"} ${bound(rule.maximum)}"
    val range = when {
        !rule.hasMinimum() -> maximum
        !rule.hasMaximum() -> minimum
        else -> "$minimum 至 $maximum"
    }
    val direction = when (rule.direction) {
        Monitor.PowerDirection.DISCHARGING -> " · 放电"
        Monitor.PowerDirection.CHARGING -> " · 充电"
        else -> ""
    }
    return "$range $unit$direction"
}

@Composable
private fun ValueColorRuleDialog(
    id: String,
    unit: String,
    rule: Monitor.ValueColorRule?,
    otherRules: List<Monitor.ValueColorRule>,
    onDismiss: () -> Unit,
    onApply: (Monitor.ValueColorRule) -> Unit,
) {
    val hasLower = rule?.hasMinimum() == true
    val hasUpper = rule?.hasMaximum() == true
    var kind by rememberSaveable { mutableIntStateOf(if (hasLower && hasUpper) 1 else if (hasUpper) 0 else 2) }
    var lower by rememberSaveable { mutableStateOf(if (hasLower) rule.minimum.toString() else "") }
    var upper by rememberSaveable { mutableStateOf(if (hasUpper) rule.maximum.toString() else "") }
    var excludeLower by rememberSaveable { mutableStateOf(rule?.excludeMinimum == true) }
    var excludeUpper by rememberSaveable { mutableStateOf(rule?.excludeMaximum == true) }
    var direction by rememberSaveable { mutableIntStateOf(rule?.directionValue ?: 0) }
    var hex by rememberSaveable { mutableStateOf(formatColor(rule?.color ?: Red)) }
    var darkHex by rememberSaveable { mutableStateOf(formatColor(if (rule?.hasDarkColor() == true) rule.darkColor else rule?.color ?: Red)) }
    var separateDark by rememberSaveable { mutableStateOf(rule?.hasDarkColor() == true) }
    var dark by rememberSaveable { mutableStateOf(false) }
    var custom by rememberSaveable { mutableStateOf(false) }
    val min = if (kind != 0) parseLimit(lower) else null
    val max = if (kind != 2) parseLimit(upper) else null
    val color = parseColor(hex)
    val darkColor = if (separateDark) parseColor(darkHex) else color
    val error = when {
        (kind != 0 && min == null) || (kind != 2 && max == null) -> "请输入有效的数值"
        min != null && max != null && (min > max || min == max && (excludeLower || excludeUpper)) -> "范围内至少要有一个数值"
        color == null || darkColor == null -> "请输入有效的色值"
        else -> null
    }
    val candidate = if (error == null) Monitor.ValueColorRule.newBuilder().apply {
        min?.let { setMinimum(it).setExcludeMinimum(excludeLower) }
        max?.let { setMaximum(it).setExcludeMaximum(excludeUpper) }
        setColor(color!!)
        if (separateDark) setDarkColor(darkColor!!)
        setDirectionValue(direction)
    }.build() else null
    val conflict = candidate != null && otherRules.any { ValueColors.overlaps(candidate, it) }
    WindowDialog(show = true, title = if (rule == null) "添加颜色范围" else "编辑颜色范围",
        onDismissRequest = onDismiss, confirmText = "保存", confirmEnabled = candidate != null && !conflict,
        onConfirm = { candidate?.let(onApply) }) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ModeSelector(listOf("不高于", "区间", "不低于"), kind, Modifier.fillMaxWidth()) { kind = it }
            if (kind != 0) {
                TextField(lower, { lower = it.take(20) }, "下限（$unit）", Modifier.fillMaxWidth())
                SwitchPreference(title = "包含下限", checked = !excludeLower, toggleOnRow = false) { excludeLower = !it }
            }
            if (kind != 2) {
                TextField(upper, { upper = it.take(20) }, "上限（$unit）", Modifier.fillMaxWidth())
                SwitchPreference(title = "包含上限", checked = !excludeUpper, toggleOnRow = false) { excludeUpper = !it }
            }
            if (id == "battery_power") {
                Hint("用功耗大小匹配范围，单位为 W")
                ModeSelector(listOf("不限方向", "仅放电", "仅充电"), direction, Modifier.fillMaxWidth()) { direction = it }
            }
            SwitchPreference(title = "深色模式单独配色", checked = separateDark, toggleOnRow = false) {
                separateDark = it
                if (!it) dark = false
                else if (rule?.hasDarkColor() != true) darkHex = hex
            }
            if (separateDark) ModeSelector(listOf("浅色", "深色"), if (dark) 1 else 0, Modifier.fillMaxWidth()) { dark = it == 1 }
            val editable = if (dark) darkColor else color
            Text(candidate?.let { describe(it, unit) } ?: "颜色预览", color = Color(editable ?: Red))
            key(dark) {
                ColorEditor(if (dark) darkHex else hex, editable ?: Red, editable != null,
                    displaySecondaryColor().copy(alpha = .45f), custom, { custom = !custom }) { value ->
                    if (dark) darkHex = value else hex = value
                }
            }
            val warning = if (conflict) "与已有颜色范围重叠" else error
            if (warning != null) Hint(warning)
        }
    }
}

private fun parseLimit(value: String) = value.trim().replace(',', '.').toDoubleOrNull()?.takeIf(Double::isFinite)
