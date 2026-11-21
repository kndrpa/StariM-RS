package io.stari.monitor.next.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Alignment
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.TextButton as MiuixTextButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.preference.OverlayDropdownPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference as MiuixSwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowDialog

internal val LocalClickSound = staticCompositionLocalOf<() -> Unit> { {} }

@Composable
internal fun TextButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val playClick = LocalClickSound.current
    MiuixTextButton(text = text, onClick = { playClick(); onClick() }, modifier = modifier, enabled = enabled)
}

@Composable
internal fun SwitchPreference(title: String, checked: Boolean, summary: String? = null, enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit) {
    val playClick = LocalClickSound.current
    MiuixSwitchPreference(title = title, summary = summary, checked = checked, enabled = enabled,
        onCheckedChange = { playClick(); onCheckedChange(it) })
}

/** Drafts remain local until the user applies them; only server echoes mark a value as saved. */
@Composable
internal fun DraftField(title: String, value: String, enabled: Boolean, numeric: Boolean = false,
    valid: (String) -> Boolean = { true }, summary: String? = null,
    invalidMessage: String = "请输入有效值", onApply: (String) -> Unit) {
    var draft by remember(value) { mutableStateOf(value) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        TextField(value = draft, onValueChange = { if (it.length <= 64) draft = it }, label = title,
            enabled = enabled, singleLine = true, modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(keyboardType = if (numeric) KeyboardType.Decimal else KeyboardType.Text))
        if (summary != null) Hint(summary)
        if (draft != value) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TextButton(text = "应用", enabled = enabled && valid(draft), onClick = { onApply(draft) })
                TextButton(text = "还原", onClick = { draft = value })
            }
            if (!valid(draft)) Hint(invalidMessage)
        }
        Spacer(Modifier.height(6.dp))
    }
}

@Composable
internal fun IntField(title: String, value: Int, enabled: Boolean, range: IntRange, onApply: (Int) -> Unit) =
    DraftField(title, value.toString(), enabled, numeric = true,
        valid = { it.toIntOrNull()?.let { n -> n in range } == true }, invalidMessage = "范围 ${range.first}～${range.last}") { onApply(it.toInt()) }

@Composable
internal fun FloatField(title: String, value: Float, enabled: Boolean, minimum: Float, maximum: Float, onApply: (Float) -> Unit) =
    DraftField(title, value.toString(), enabled, numeric = true,
        valid = { it.toFloatOrNull()?.let { n -> n.isFinite() && n in minimum..maximum } == true },
        invalidMessage = "范围 $minimum～$maximum") { onApply(it.toFloat()) }

/** The value opens a dialog for precise edits. */
@Composable
internal fun SliderField(title: String, value: Float, enabled: Boolean, minimum: Float, maximum: Float,
    decimals: Int = 0, steps: Int = (((maximum - minimum) * if (decimals == 0) 1 else 2).roundToInt() - 1).coerceIn(0, 999),
    suffix: String = "dp", onPreview: (Float) -> Unit, onCancel: () -> Unit,
    onChange: (Float) -> Unit) {
    var editing by remember { mutableStateOf(false) }
    var draft by remember(value) { mutableStateOf(value.toString()) }
    var sliderValue by remember { mutableFloatStateOf(value) }
    var dragging by remember { mutableStateOf(false) }
    val cancel by rememberUpdatedState(onCancel)
    DisposableEffect(enabled) {
        onDispose {
            if (dragging) { dragging = false; cancel() }
        }
    }
    LaunchedEffect(value, enabled) { if (!dragging) sliderValue = value }
    val shown = if (decimals == 0) sliderValue.roundToInt().toString() else "% .${decimals}f".format(java.util.Locale.US, sliderValue).trim()
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(title, modifier = Modifier.weight(1f))
        TextButton(text = "$shown $suffix", enabled = enabled, onClick = { draft = shown; editing = true })
    }
    Spacer(Modifier.height(18.dp))
    Slider(value = sliderValue.coerceIn(minimum, maximum), onValueChange = {
        sliderValue = it
        dragging = true
        onPreview(it)
    }, onValueChangeFinished = {
        if (dragging) { dragging = false; onChange(sliderValue) }
    }, valueRange = minimum..maximum,
        steps = steps, enabled = enabled, modifier = Modifier.fillMaxWidth())
    Spacer(Modifier.height(14.dp))
    WindowDialog(show = editing, title = title, summary = "范围 ${formatLimit(minimum, decimals)}～${formatLimit(maximum, decimals)} $suffix",
        onDismissRequest = { editing = false }) {
        Column {
            TextField(value = draft, onValueChange = { draft = it }, label = "数值（$suffix）", enabled = true,
                singleLine = true, modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TextButton(text = "取消", onClick = { editing = false }, modifier = Modifier.weight(1f))
                TextButton(text = "应用", enabled = draft.toFloatOrNull()?.let { it.isFinite() && it in minimum..maximum } == true,
                    onClick = { draft.toFloatOrNull()?.let { next -> sliderValue = next; onChange(next) }; editing = false },
                    modifier = Modifier.weight(1f))
            }
        }
    }
}

private fun formatLimit(value: Float, decimals: Int): String =
    if (decimals == 0) value.roundToInt().toString() else "% .${decimals}f".format(java.util.Locale.US, value).trim()

@Composable
internal fun Choice(title: String, values: List<String>, selected: Int, enabled: Boolean, summary: String? = null, choose: (Int) -> Unit) {
    val playClick = LocalClickSound.current
    OverlayDropdownPreference(title = title, summary = summary, items = values, selectedIndex = selected.coerceIn(values.indices),
        enabled = enabled, onSelectedIndexChange = { playClick(); choose(it) })
}

@Composable
internal fun ModeSelector(values: List<String>, selected: Int, modifier: Modifier = Modifier, choose: (Int) -> Unit) {
    val colors = MiuixTheme.colorScheme
    val playClick = LocalClickSound.current
    Row(modifier.selectableGroup().clip(RoundedCornerShape(12.dp))
        .background(colors.onSurfaceContainerVariant.copy(alpha = .10f)).padding(3.dp)) {
        values.forEachIndexed { index, title ->
            val active = selected == index
            Box(Modifier.weight(1f).clip(RoundedCornerShape(9.dp))
                .background(if (active) colors.primary else Color.Transparent)
                .selectable(selected = active, role = Role.RadioButton, onClick = {
                    if (!active) { playClick(); choose(index) }
                })
                .heightIn(min = 44.dp).padding(horizontal = 4.dp), contentAlignment = Alignment.Center) {
                Text(title, color = if (active) colors.onPrimary else colors.onSurfaceContainerVariant,
                    fontWeight = FontWeight.Medium)
            }
        }
    }
}
