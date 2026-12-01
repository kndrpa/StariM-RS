// Theme controls and palette swatches follow KernelSU Style UI Kit (7467e97), GPL-3.0.
@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package io.stari.monitor.next.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Brightness1
import androidx.compose.material.icons.filled.Brightness3
import androidx.compose.material.icons.filled.Brightness4
import androidx.compose.material.icons.filled.Brightness7
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Colorize
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.DesignServices
import androidx.compose.material.icons.rounded.Style
import androidx.compose.material.icons.rounded.Wallpaper
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.ToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.materialkolor.PaletteStyle
import com.materialkolor.dynamiccolor.ColorSpec
import top.yukonga.miuix.kmp.basic.TabRow

private val accentPresets = listOf(
    "系统配色" to "",
    "红色" to "#F44336",
    "粉色" to "#E91E63",
    "紫色" to "#9C27B0",
    "深紫" to "#673AB7",
    "靛青" to "#3F51B5",
    "蓝色" to "#2196F3",
    "青色" to "#00BCD4",
    "青绿" to "#009688",
    "绿色" to "#4FAF50",
    "黄色" to "#FFEB3B",
    "琥珀" to "#FFC107",
    "橙色" to "#FF9800",
    "棕色" to "#795548",
    "灰蓝" to "#607D8F",
    "樱花" to "#FF9CA8",
)

@Composable
internal fun ThemePaletteControls(value: AppAppearance, dark: Boolean, onChange: (AppAppearance) -> Unit) {
    var customDialog by rememberSaveable { mutableStateOf(false) }
    val material = value.uiStyle == AppUiStyle.MATERIAL
    val customSelected = accentPresets.none { it.second == value.accent }
    Column(verticalArrangement = Arrangement.spacedBy(if (material) 10.dp else 12.dp)) {
        ThemePhonePreview(value, dark)
        if (material) {
            MaterialAccentPicker(value, dark, customSelected, onChange)
            MaterialThemeModes(value, onChange)
            PreferenceGroup {
                paletteChoices(value, onChange)
                arrow("自定义强调色", detail = value.accent.takeIf { customSelected }, icon = Icons.Rounded.Colorize) {
                    customDialog = true
                }
            }
        } else {
            MiuixThemeModes(value.theme) { onChange(value.copy(theme = it)) }
            MiuixMonetSettings(value, dark, onChange) { customDialog = true }
        }
    }
    if (customDialog) {
        CustomAccentDialog(if (customSelected) value.accent else value.customAccent, onDismiss = { customDialog = false }) { accent ->
            onChange(value.copy(accent = accent, customAccent = accent))
        }
    }
}

@Composable
private fun MiuixMonetSettings(
    value: AppAppearance,
    dark: Boolean,
    onChange: (AppAppearance) -> Unit,
    onCustomAccent: () -> Unit,
) {
    PreferenceGroup {
        switch("启用 Monet 颜色", value.monetEnabled, icon = Icons.Rounded.Wallpaper) { enabled ->
            onChange(value.copy(monetEnabled = enabled))
        }
        animatedMiuix(value.monetEnabled) {
            val preset = accentPresets.indexOfFirst { (_, hex) -> hex == value.accent }
            val customLabel = if (preset < 0) "自定义" else "自定义…"
            choice("强调色", accentPresets.map { it.first } + customLabel,
                if (preset < 0) accentPresets.size else preset, icon = Icons.Rounded.Colorize) { index ->
                val selected = accentPresets.getOrNull(index)
                if (selected == null) onCustomAccent()
                else onChange(value.copy(accent = selected.second))
            }
            animatedMiuix(value.accent.isNotEmpty()) {
                paletteChoices(value, onChange)
                if (preset < 0) arrow("自定义色值", detail = value.accent, onClick = onCustomAccent)
            }
        }
        if (dark) {
            switch("纯黑背景", value.pureBlack, icon = Icons.Rounded.DarkMode) {
                onChange(value.copy(pureBlack = it))
            }
        }
    }
}

private fun PreferenceGroupScope.paletteChoices(value: AppAppearance, onChange: (AppAppearance) -> Unit) {
    val supportsSpec2025 = value.palette in spec2025Styles
    choice("色彩风格", PaletteStyle.entries.map { it.name }, value.palette.ordinal, icon = Icons.Rounded.Style) {
        onChange(value.copy(palette = PaletteStyle.entries[it]))
    }
    val spec = if (supportsSpec2025) value.colorSpec else ColorSpec.SpecVersion.SPEC_2021
    choice("色彩标准", ColorSpec.SpecVersion.entries.map { it.name }, spec.ordinal,
        enabled = supportsSpec2025, summary = if (supportsSpec2025) null else "此风格仅支持 2021 标准",
        icon = Icons.Rounded.DesignServices) {
        onChange(value.copy(colorSpec = ColorSpec.SpecVersion.entries[it]))
    }
}

// MaterialKolor 5 uses the 2021 spec for the other palette styles.
private val spec2025Styles = setOf(PaletteStyle.TonalSpot, PaletteStyle.Neutral, PaletteStyle.Vibrant, PaletteStyle.Expressive)

@Composable
private fun MiuixThemeModes(selected: AppThemeMode, onSelect: (AppThemeMode) -> Unit) {
    val playClick = LocalClickSound.current
    TabRow(tabs = AppThemeMode.entries.map { it.label }, selectedTabIndex = selected.ordinal, onTabSelected = { index ->
        if (index != selected.ordinal) {
            playClick()
            onSelect(AppThemeMode.entries[index])
        }
    })
}

private enum class MaterialThemeMode(val theme: AppThemeMode, val icon: ImageVector, val label: String, val pureBlack: Boolean = false) {
    SYSTEM(AppThemeMode.SYSTEM, Icons.Filled.Brightness4, "跟随系统"),
    LIGHT(AppThemeMode.LIGHT, Icons.Filled.Brightness7, "浅色"),
    DARK(AppThemeMode.DARK, Icons.Filled.Brightness3, "深色"),
    BLACK(AppThemeMode.DARK, Icons.Filled.Brightness1, "纯黑", pureBlack = true),
}

@Composable
private fun MaterialThemeModes(value: AppAppearance, onChange: (AppAppearance) -> Unit) {
    val playClick = LocalClickSound.current
    Row(Modifier.fillMaxWidth().selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
        MaterialThemeMode.entries.forEachIndexed { index, mode ->
            val selected = mode.theme == value.theme && (mode.theme != AppThemeMode.DARK || mode.pureBlack == value.pureBlack)
            ToggleButton(
                checked = selected,
                onCheckedChange = { checked ->
                    if (checked) {
                        playClick()
                        onChange(value.copy(theme = mode.theme, pureBlack = mode.pureBlack))
                    }
                },
                modifier = Modifier.weight(1f).heightIn(min = 48.dp).semantics { role = Role.RadioButton },
                shapes = when (index) {
                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    MaterialThemeMode.entries.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                },
            ) { Icon(mode.icon, contentDescription = mode.label) }
        }
    }
}

@Composable
private fun MaterialAccentPicker(value: AppAppearance, dark: Boolean, customSelected: Boolean, onChange: (AppAppearance) -> Unit) {
    val playClick = LocalClickSound.current
    val swatches = if (customSelected) listOf("自定义颜色" to value.accent) + accentPresets else accentPresets
    val listState = rememberLazyListState()
    LaunchedEffect(value.accent) {
        if (customSelected) listState.requestScrollToItem(0)
    }
    LazyRow(
        state = listState,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier.fillMaxWidth().selectableGroup(),
        contentPadding = PaddingValues(end = 4.dp),
    ) {
        items(swatches, key = { it.second }) { (name, accent) ->
            MaterialPaletteSwatch(name, accent, accent == value.accent, value, dark) {
                if (accent != value.accent) {
                    playClick()
                    onChange(value.copy(accent = accent))
                }
            }
        }
    }
}

@Composable
private fun MaterialPaletteSwatch(
    label: String, accent: String, selected: Boolean, value: AppAppearance, dark: Boolean, onClick: () -> Unit,
) {
    val colors = materialThemeColors(accent, value.palette, value.colorSpec, dark)
    Surface(
        color = colors.surfaceContainer,
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier.size(72.dp).selectable(selected, role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = label },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(48.dp)) {
                drawArc(colors.primaryContainer, 180f, 180f, useCenter = true)
                drawArc(colors.tertiaryContainer, 0f, 180f, useCenter = true)
            }
            val scale by animateFloatAsState(if (selected) 1.1f else 1f)
            Box(Modifier.size(56.dp).graphicsLayer { scaleX = scale; scaleY = scale },
                contentAlignment = Alignment.Center) {
                val enter = fadeIn() + scaleIn(initialScale = .8f)
                val exit = fadeOut() + scaleOut(targetScale = .8f)
                AnimatedVisibility(selected, enter = enter, exit = exit) {
                    Box(Modifier.size(56.dp).border(2.dp, colors.primary, CircleShape), contentAlignment = Alignment.Center) {
                        Box(Modifier.size(24.dp).background(colors.primary, CircleShape), contentAlignment = Alignment.Center) {
                            Icon(Icons.Rounded.Check, null, Modifier.size(16.dp), tint = colors.onPrimary)
                        }
                    }
                }
                AnimatedVisibility(!selected, enter = enter, exit = exit) {
                    Box(Modifier.size(20.dp).background(colors.primary, CircleShape))
                }
            }
        }
    }
}

@Composable
private fun CustomAccentDialog(accent: String, onDismiss: () -> Unit, onApply: (String) -> Unit) {
    var draft by rememberSaveable(accent) { mutableStateOf(accent) }
    val valid = AppAppearance.accentPattern.matches(draft)
    WindowDialog(
        show = true, title = "自定义色值", onDismissRequest = onDismiss,
        confirmText = "应用", confirmEnabled = valid,
        onConfirm = { onApply(draft.uppercase()); onDismiss() },
    ) {
        TextField(draft, { draft = it.take(7) }, label = "#RRGGBB",
            modifier = Modifier.fillMaxWidth())
    }
}
