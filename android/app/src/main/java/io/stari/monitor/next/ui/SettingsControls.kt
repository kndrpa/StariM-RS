package io.stari.monitor.next.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalToggleButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider as MaterialSlider
import androidx.compose.material3.SliderState
import androidx.compose.material3.TextButton as MaterialTextButton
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Alignment
import kotlin.math.roundToInt
import io.stari.monitor.next.ui.kit.material.ExpressiveSwitch
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Button as MiuixButton
import top.yukonga.miuix.kmp.basic.ButtonDefaults as MiuixButtonDefaults
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator as MiuixCircularProgressIndicator
import top.yukonga.miuix.kmp.basic.Icon as MiuixIcon
import top.yukonga.miuix.kmp.basic.Slider as MiuixSlider
import top.yukonga.miuix.kmp.basic.Switch as MiuixSwitch
import top.yukonga.miuix.kmp.basic.TextButton as MiuixTextButton
import top.yukonga.miuix.kmp.preference.OverlayDropdownPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference as MiuixSwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal val LocalClickSound = staticCompositionLocalOf<() -> Unit> { {} }

@Composable
internal fun TextButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val playClick = LocalClickSound.current
    val action = { playClick(); onClick() }
    if (LocalAppUiStyle.current == AppUiStyle.MATERIAL) {
        MaterialTextButton(onClick = action, modifier = modifier, enabled = enabled) { Text(text) }
    } else {
        MiuixTextButton(text = text, onClick = action, modifier = modifier, enabled = enabled)
    }
}

@Composable
internal fun ConnectionActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    connecting: Boolean = false,
    enabled: Boolean = true,
) {
    val playClick = LocalClickSound.current
    val action = { playClick(); onClick() }
    val available = enabled && !connecting
    val label = if (connecting) "连接中…" else text
    val iconModifier = Modifier.size(18.dp)
    if (LocalAppUiStyle.current == AppUiStyle.MATERIAL) {
        FilledTonalButton(
            onClick = action,
            modifier = modifier,
            enabled = available,
            contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
        ) {
            if (connecting) CircularProgressIndicator(iconModifier, strokeWidth = 2.dp)
            else Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = iconModifier)
            Spacer(Modifier.size(ButtonDefaults.IconSpacing))
            Text(label)
        }
    } else {
        MiuixButton(
            onClick = action,
            modifier = modifier,
            enabled = available,
            minHeight = 48.dp,
            colors = MiuixButtonDefaults.buttonColorsPrimary(),
            insideMargin = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        ) {
            if (connecting) MiuixCircularProgressIndicator(strokeWidth = 2.dp, size = 18.dp)
            else MiuixIcon(Icons.Rounded.Refresh, contentDescription = null, modifier = iconModifier)
            Spacer(Modifier.size(8.dp))
            Text(label)
        }
    }
}

@Composable
internal fun SwitchPreference(title: String, checked: Boolean, summary: String? = null, enabled: Boolean = true,
    toggleOnRow: Boolean = true, onCheckedChange: (Boolean) -> Unit) {
    val playClick = LocalClickSound.current
    val change: (Boolean) -> Unit = { playClick(); onCheckedChange(it) }
    if (LocalAppUiStyle.current == AppUiStyle.MATERIAL) {
        ListItem(
            modifier = if (toggleOnRow) {
                Modifier.toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = change)
            } else Modifier,
            content = { Text(title, color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else .38f)) },
            supportingContent = summary?.let { { Hint(it) } },
            trailingContent = {
                if (toggleOnRow) ExpressiveSwitch(checked, onCheckedChange = null, enabled = enabled)
                else Switch(checked, change, enabled, title)
            },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        )
    } else if (toggleOnRow) {
        MiuixSwitchPreference(title = title, summary = summary, checked = checked, enabled = enabled, onCheckedChange = change)
    } else {
        BasicComponent(title = title, summary = summary, enabled = enabled,
            endActions = { Switch(checked, change, enabled, title) })
    }
}

@Composable
internal fun Switch(checked: Boolean, onCheckedChange: (Boolean) -> Unit, enabled: Boolean, label: String) {
    val modifier = Modifier.semantics { contentDescription = label }
    if (LocalAppUiStyle.current == AppUiStyle.MATERIAL) {
        ExpressiveSwitch(checked, onCheckedChange, modifier, enabled = enabled)
    } else {
        MiuixSwitch(checked, onCheckedChange = onCheckedChange, modifier = modifier, enabled = enabled)
    }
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MaterialSettingsSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int,
    enabled: Boolean = true,
    onValueChangeFinished: () -> Unit,
) {
    val state = remember(valueRange, steps) { SliderState(value, steps, valueRange) }
    state.value = value
    MaterialSlider(
        state = state,
        modifier = modifier,
        enabled = enabled,
        onValueChange = onValueChange,
        onValueChangeFinished = onValueChangeFinished,
    )
}

/** The value opens a dialog for precise edits. */
@Composable
internal fun SliderField(title: String, value: Float, enabled: Boolean, minimum: Float, maximum: Float,
    decimals: Int = 0, steps: Int? = null,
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
    val slide: (Float) -> Unit = {
        sliderValue = it
        dragging = true
        onPreview(it)
    }
    val finish: () -> Unit = {
        if (dragging) { dragging = false; onChange(sliderValue) }
    }
    val sliderModifier = Modifier.fillMaxWidth().lockPageSwipe(LocalPageSwipeLock.current)
    val current = sliderValue.coerceIn(minimum, maximum)
    val sliderSteps = steps ?: (((maximum - minimum) * if (decimals == 0) 1 else 2).roundToInt() - 1).coerceIn(0, 999)
    if (LocalAppUiStyle.current == AppUiStyle.MATERIAL) {
        MaterialSettingsSlider(current, slide, sliderModifier, minimum..maximum, sliderSteps, enabled, finish)
    } else {
        MiuixSlider(current, slide, sliderModifier, enabled, onValueChangeFinished = finish,
            valueRange = minimum..maximum, steps = sliderSteps)
    }
    Spacer(Modifier.height(14.dp))
    val enteredValue = draft.toFloatOrNull()?.takeIf { it.isFinite() && it in minimum..maximum }
    WindowDialog(
        show = editing, title = title, summary = "范围 ${formatLimit(minimum, decimals)}～${formatLimit(maximum, decimals)} $suffix",
        onDismissRequest = { editing = false },
        confirmText = "应用",
        confirmEnabled = enteredValue != null,
        onConfirm = {
            if (enteredValue != null) {
                sliderValue = enteredValue
                onChange(enteredValue)
            }
            editing = false
        },
    ) {
        TextField(value = draft, onValueChange = { draft = it }, label = "数值（$suffix）",
            modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
    }
}

private fun formatLimit(value: Float, decimals: Int): String =
    if (decimals == 0) value.roundToInt().toString() else "% .${decimals}f".format(java.util.Locale.US, value).trim()

@Composable
internal fun Choice(title: String, values: List<String>, selected: Int, enabled: Boolean, summary: String? = null, choose: (Int) -> Unit) {
    val playClick = LocalClickSound.current
    val current = selected.coerceIn(values.indices)
    if (LocalAppUiStyle.current == AppUiStyle.MATERIAL) {
        var expanded by remember { mutableStateOf(false) }
        Row(Modifier.fillMaxWidth().clickable(enabled = enabled, role = Role.Button) { playClick(); expanded = true }
            .heightIn(min = 54.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                Text(title)
                if (!summary.isNullOrBlank()) Hint(summary)
            }
            Box {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(values[current], color = MaterialTheme.colorScheme.primary, maxLines = 1)
                    Icon(Icons.Rounded.ArrowDropDown, null, tint = MaterialTheme.colorScheme.primary)
                }
                DropdownMenu(expanded && enabled, onDismissRequest = { expanded = false }) {
                    values.forEachIndexed { index, value ->
                        DropdownMenuItem(text = { Text(value) }, onClick = {
                            expanded = false
                            if (index != current) { playClick(); choose(index) }
                        })
                    }
                }
            }
        }
    } else {
        OverlayDropdownPreference(title = title, summary = summary, items = values, selectedIndex = current,
            enabled = enabled, onSelectedIndexChange = { playClick(); choose(it) })
    }
}

@Composable
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
internal fun ModeSelector(values: List<String>, selected: Int, modifier: Modifier = Modifier, choose: (Int) -> Unit) {
    val playClick = LocalClickSound.current
    if (LocalAppUiStyle.current == AppUiStyle.MATERIAL) {
        Row(modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
            values.forEachIndexed { index, title ->
                FilledTonalToggleButton(
                    checked = selected == index,
                    onCheckedChange = { if (selected != index) { playClick(); choose(index) } },
                    modifier = Modifier.weight(1f).semantics { role = Role.RadioButton },
                    shapes = when (index) {
                        0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                        values.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                        else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                    },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                ) {
                    Text(title, maxLines = 1)
                }
            }
        }
        return
    }
    val colors = MiuixTheme.colorScheme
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
