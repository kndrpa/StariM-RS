package io.stari.monitor.next.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import io.stari.monitor.next.layout.DisplaySlot
import io.stari.monitor.next.layout.DisplayProfiles
import io.stari.monitor.next.layout.MonitorBackplates
import io.stari.monitor.next.protocol.Monitor
import kotlin.math.roundToInt

@Composable
internal fun BackplateSettings(plate: Monitor.MonitorBackplate, enabled: Boolean, model: MonitorViewModel,
    slot: DisplaySlot, itemId: String? = null) {
    var colorEditor by rememberSaveable(slot.landscape, slot.scene, itemId) { mutableStateOf<PlateColor?>(null) }
    SwitchPreference("开启底板", plate.enabled, enabled = enabled, toggleOnRow = false) {
        model.changeProfile(slot) { editBackplate(itemId) { setEnabled(it) } }
    }
    if (!plate.enabled) return
    val autoSize = MonitorBackplates.autoSize(plate)
    SwitchPreference("底板自适应", autoSize, summary = "随显示内容调整宽高",
        enabled = enabled, toggleOnRow = false) { fit ->
        model.changeProfile(slot) { editBackplate(itemId) { setAutoSize(fit) } }
    }
    if (!autoSize) {
        PlateSlider(model, slot, itemId, "底板宽度", plate.widthDp.toFloat(), enabled, 2000f) { setWidthDp(it.roundToInt()) }
        PlateSlider(model, slot, itemId, "底板高度", plate.heightDp.toFloat(), enabled, 500f) { setHeightDp(it.roundToInt()) }
        Hint("设为 0 时，该边随内容调整。")
    }
    TextButton("底板颜色", enabled = enabled, onClick = { colorEditor = PlateColor.BACKGROUND })
    val alpha = plate.color ushr 24
    PlateSlider(model, slot, itemId, "透明度", (100 - alpha * 100f / 255).roundToInt().toFloat(), enabled, 100f, "%") {
        setColor((color and 0xFFFFFF) or (((100 - it) * 255 / 100).roundToInt() shl 24))
    }
    SwitchPreference("自定义底板文字颜色", plate.customTextColor, summary = "关闭时根据底板颜色自动选黑字或白字",
        enabled = enabled, toggleOnRow = false) { custom ->
        model.changeProfile(slot) {
            editBackplate(itemId) {
                if (custom && !hasTextColor()) setTextColor(MonitorBackplates.automaticTextColor(color))
                setCustomTextColor(custom)
            }
        }
    }
    if (plate.customTextColor) {
        TextButton("底板文字颜色", enabled = enabled, onClick = { colorEditor = PlateColor.TEXT })
    }
    PlateSlider(model, slot, itemId, "左右留白", plate.horizontalPaddingDp.toFloat(), enabled, 80f) { setHorizontalPaddingDp(it.roundToInt()) }
    PlateSlider(model, slot, itemId, "上下留白", plate.verticalPaddingDp.toFloat(), enabled, 80f) { setVerticalPaddingDp(it.roundToInt()) }
    PlateSlider(model, slot, itemId, "圆角", plate.cornerRadiusDp.toFloat(), enabled, 250f) { setCornerRadiusDp(it.roundToInt()) }
    TextButton("重置底板", enabled = enabled, onClick = {
        model.finishProfileEdit(slot) {
            editBackplate(itemId) { clear().mergeFrom(MonitorBackplates.defaults).setEnabled(true) }
        }
    })
    val editing = colorEditor
    if (enabled && editing != null) PlateColorDialog(plate, editing, onDismiss = { colorEditor = null }) { selected ->
        model.changeProfile(slot) {
            editBackplate(itemId) {
                when (editing) {
                    PlateColor.BACKGROUND -> setColor((color and 0xFF000000.toInt()) or (selected and 0xFFFFFF))
                    PlateColor.TEXT -> setTextColor(selected)
                }
            }
        }
        colorEditor = null
    }
}

private fun Monitor.DisplayProfile.Builder.editBackplate(itemId: String?, change: Monitor.MonitorBackplate.Builder.() -> Unit) {
    if (itemId == null) {
        val plate = if (hasBackplate()) backplate else MonitorBackplates.defaults
        setBackplate(plate.toBuilder().apply(change))
    } else {
        DisplayProfiles.editItem(this, itemId) {
            val plate = if (hasFreeBackplate()) freeBackplate else MonitorBackplates.defaults
            setFreeBackplate(plate.toBuilder().apply(change))
        }
    }
}

@Composable
private fun PlateSlider(model: MonitorViewModel, slot: DisplaySlot, itemId: String?, title: String, value: Float,
    enabled: Boolean, max: Float, suffix: String = "dp", change: Monitor.MonitorBackplate.Builder.(Float) -> Unit) {
    ProfileSlider(model, slot, title, value, enabled, 0f, max, suffix = suffix) { next ->
        editBackplate(itemId) { change(next) }
    }
}

@Composable
private fun PlateColorDialog(plate: Monitor.MonitorBackplate, editing: PlateColor, onDismiss: () -> Unit, onApply: (Int) -> Unit) {
    val editingText = editing == PlateColor.TEXT
    val saved = if (editingText) MonitorBackplates.customTextColor(plate) else plate.color or 0xFF000000.toInt()
    var hex by rememberSaveable(editing) { mutableStateOf(formatColor(saved)) }
    var custom by rememberSaveable { mutableStateOf(false) }
    val color = parseColor(hex)
    val preview = color ?: saved
    val background = if (editingText) plate.color else (plate.color and 0xFF000000.toInt()) or (preview and 0xFFFFFF)
    val foreground = when {
        editingText -> preview
        plate.customTextColor -> MonitorBackplates.customTextColor(plate)
        else -> MonitorBackplates.automaticTextColor(background)
    }
    WindowDialog(show = true, title = editing.title, onDismissRequest = onDismiss,
        confirmText = "应用", confirmEnabled = color != null, onConfirm = { color?.let(onApply) }) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.fillMaxWidth().background(Color(background), RoundedCornerShape(8.dp)).padding(12.dp)) {
                Text("底板颜色预览", color = Color(foreground))
            }
            ColorEditor(hex, color ?: saved, color != null, displaySecondaryColor().copy(alpha = .45f),
                custom, { custom = !custom }, onEdit = { hex = it })
            if (!editingText) Hint("底板透明度可单独调整。")
        }
    }
}

private enum class PlateColor(val title: String) { BACKGROUND("底板颜色"), TEXT("底板文字颜色") }
