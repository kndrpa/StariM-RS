// Material row grouping follows KernelSU Style UI Kit (7467e97), GPL-3.0.
@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package io.stari.monitor.next.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.DropdownMenuGroup
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.ListItemShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.SelectableDropdownMenuItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text as MaterialText
import androidx.compose.material3.surfaceColorAtElevation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.stari.monitor.next.ui.kit.material.ExpressiveSwitch
import top.yukonga.miuix.kmp.basic.Card as MiuixCard
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Icon as MiuixIcon
import top.yukonga.miuix.kmp.basic.Text as MiuixText
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.OverlayDropdownPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference as MiuixSwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun preferenceListPadding(vertical: Dp = 12.dp) =
    appListPadding(if (LocalAppUiStyle.current == AppUiStyle.MATERIAL) 16.dp else 12.dp, vertical)

@Composable
internal fun PreferenceGroup(title: String? = null, content: PreferenceGroupScope.() -> Unit) {
    val rows = PreferenceGroupScope().apply(content).rows
    if (rows.isEmpty()) return
    val material = LocalAppUiStyle.current == AppUiStyle.MATERIAL
    Column(Modifier.fillMaxWidth()) {
        if (title != null) {
            val modifier = Modifier.padding(start = 16.dp, bottom = 8.dp)
            if (material) {
                MaterialText(title, modifier, style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary)
            } else {
                MiuixText(title, modifier, fontSize = 13.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            }
        }
        if (material) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                rows.forEachIndexed { index, row ->
                    val defaults = ListItemDefaults.segmentedShapes(index, rows.size)
                    row(if (rows.size == 1) defaults.copy(shape = MaterialTheme.shapes.large) else defaults)
                }
            }
        } else {
            MiuixCard(Modifier.fillMaxWidth()) {
                rows.forEach { it(null) }
            }
        }
    }
}

internal class PreferenceGroupScope {
    internal val rows = mutableListOf<@Composable (ListItemShapes?) -> Unit>()

    fun animatedMiuix(visible: Boolean, content: PreferenceGroupScope.() -> Unit) {
        val children = PreferenceGroupScope().apply(content).rows
        rows += {
            AnimatedVisibility(visible) { Column { children.forEach { it(null) } } }
        }
    }

    fun arrow(
        title: String,
        summary: String? = null,
        icon: ImageVector? = null,
        enabled: Boolean = true,
        detail: String? = null,
        expanded: Boolean? = null,
        onClick: () -> Unit,
    ) {
        rows += { shapes ->
            val playClick = LocalClickSound.current
            val action = {
                playClick()
                onClick()
            }
            val expansionIcon = expanded?.let { if (it) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown }
            val expansionDescription = expanded?.let { if (it) "已展开" else "已收起" }
            if (shapes == null && expansionIcon != null) {
                BasicComponent(
                    title = title, summary = summary, enabled = enabled, onClick = action,
                    startAction = miuixLeading(icon),
                    endActions = {
                        MiuixIcon(expansionIcon, contentDescription = expansionDescription,
                            tint = MiuixTheme.colorScheme.onSurfaceVariantActions)
                    },
                )
            } else if (shapes == null) {
                ArrowPreference(
                    title = title, summary = summary, enabled = enabled, onClick = action,
                    startAction = miuixLeading(icon),
                    endActions = miuixDetail(detail) ?: {},
                )
            } else {
                MaterialPreference(
                    title, summary, icon, shapes, enabled, action,
                    trailing = {
                        if (expansionIcon != null) {
                            Icon(expansionIcon, contentDescription = expansionDescription)
                        } else if (detail != null) {
                            MaterialText(detail, color = MaterialTheme.colorScheme.primary)
                        } else {
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
                        }
                    },
                )
            }
        }
    }

    fun switch(
        title: String,
        checked: Boolean,
        summary: String? = null,
        icon: ImageVector? = null,
        enabled: Boolean = true,
        onCheckedChange: (Boolean) -> Unit,
    ) {
        rows += { shapes ->
            val playClick = LocalClickSound.current
            val change: (Boolean) -> Unit = {
                playClick()
                onCheckedChange(it)
            }
            if (shapes == null) {
                MiuixSwitchPreference(
                    title = title, checked = checked, summary = summary, startAction = miuixLeading(icon),
                    enabled = enabled, onCheckedChange = change,
                )
            } else {
                val interactionSource = remember { MutableInteractionSource() }
                SegmentedListItem(
                    onClick = { change(!checked) },
                    shapes = shapes,
                    enabled = enabled,
                    modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 56.dp)
                        .semantics {
                            role = Role.Switch
                            toggleableState = ToggleableState(checked)
                        },
                    colors = materialPreferenceColors(),
                    interactionSource = interactionSource,
                    leadingContent = materialLeading(icon),
                    supportingContent = materialSummary(summary),
                    trailingContent = {
                        ExpressiveSwitch(
                            checked, onCheckedChange = null, enabled = enabled,
                            interactionSource = interactionSource,
                        )
                    },
                    verticalAlignment = Alignment.CenterVertically,
                    content = { MaterialText(title) },
                )
            }
        }
    }

    fun choice(
        title: String,
        values: List<String>,
        selected: Int,
        enabled: Boolean = true,
        summary: String? = null,
        icon: ImageVector? = null,
        onSelect: (Int) -> Unit,
    ) {
        if (values.isEmpty()) return
        val current = selected.coerceIn(values.indices)
        rows += { shapes ->
            val playClick = LocalClickSound.current
            val change: (Int) -> Unit = { index ->
                if (index != current) {
                    playClick()
                    onSelect(index)
                }
            }
            if (shapes == null) {
                OverlayDropdownPreference(
                    title = title, summary = summary, items = values, startAction = miuixLeading(icon),
                    selectedIndex = current, enabled = enabled, onSelectedIndexChange = change,
                )
            } else {
                var expanded by remember { mutableStateOf(false) }
                MaterialPreference(
                    title, summary, icon, shapes, enabled, onClick = {
                        playClick()
                        expanded = true
                    },
                    trailing = {
                        Box {
                            MaterialText(values[current], color = if (enabled) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant)
                            DropdownMenuPopup(expanded && enabled, onDismissRequest = { expanded = false }) {
                                DropdownMenuGroup(shapes = MenuDefaults.groupShapes()) {
                                    values.forEachIndexed { index, value ->
                                        SelectableDropdownMenuItem(
                                            text = { MaterialText(value) },
                                            selected = index == current,
                                            onClick = {
                                                expanded = false
                                                change(index)
                                            },
                                            shapes = MenuDefaults.itemShape(index, values.size),
                                            selectedLeadingIcon = {
                                                Icon(Icons.Filled.Check, null, Modifier.size(MenuDefaults.LeadingIconSize))
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    },
                )
            }
        }
    }

    fun item(content: @Composable () -> Unit) {
        rows += { shapes ->
            val modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)
            if (shapes == null) {
                Box(modifier) { content() }
            } else {
                Surface(Modifier.fillMaxWidth(), shape = shapes.shape, color = materialPreferenceColors().containerColor) {
                    Box(modifier) { content() }
                }
            }
        }
    }
}

@Composable
private fun MaterialPreference(
    title: String,
    summary: String?,
    icon: ImageVector?,
    shapes: ListItemShapes,
    enabled: Boolean,
    onClick: () -> Unit,
    trailing: @Composable () -> Unit,
) {
    SegmentedListItem(
        onClick = onClick,
        enabled = enabled,
        shapes = shapes,
        modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 56.dp),
        colors = materialPreferenceColors(),
        leadingContent = materialLeading(icon),
        trailingContent = trailing,
        supportingContent = materialSummary(summary),
        verticalAlignment = Alignment.CenterVertically,
        content = { MaterialText(title) },
    )
}

@Composable
private fun materialPreferenceColors() = ListItemDefaults.segmentedColors().copy(
    containerColor = MaterialTheme.colorScheme.surfaceColorAtElevation(1.dp),
    disabledContainerColor = MaterialTheme.colorScheme.surfaceColorAtElevation(1.dp),
    supportingContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
)

private fun miuixLeading(icon: ImageVector?): (@Composable () -> Unit)? {
    if (icon == null) return null
    return { MiuixIcon(icon, null, Modifier.padding(end = 6.dp).size(24.dp), tint = MiuixTheme.colorScheme.onBackground) }
}

private fun miuixDetail(detail: String?): (@Composable RowScope.() -> Unit)? {
    if (detail == null) return null
    return { MiuixText(detail, color = MiuixTheme.colorScheme.onSurfaceVariantActions) }
}

private fun materialLeading(icon: ImageVector?): (@Composable () -> Unit)? {
    if (icon == null) return null
    return { Icon(icon, null, Modifier.size(24.dp)) }
}

private fun materialSummary(summary: String?): (@Composable () -> Unit)? {
    if (summary == null) return null
    return { MaterialText(summary) }
}
