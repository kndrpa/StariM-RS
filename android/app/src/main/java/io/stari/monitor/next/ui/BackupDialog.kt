package io.stari.monitor.next.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue

internal enum class BackupAction(val title: String, val button: String) {
    EXPORT("导出备份", "导出"),
    IMPORT("导入备份", "导入"),
    RESET("恢复默认设置", "恢复默认"),
}

@Composable
internal fun BackupDialog(
    action: BackupAction,
    listed: Set<BackupSection>,
    available: Set<BackupSection>,
    saving: Boolean,
    failure: String?,
    onDismiss: () -> Unit,
    onConfirm: (Set<BackupSection>) -> Unit,
) {
    var selected by rememberSaveable(action, listed) {
        val defaults = when (action) {
            BackupAction.RESET -> emptySet()
            BackupAction.IMPORT -> listed
            BackupAction.EXPORT -> available
        }
        mutableIntStateOf(defaults.sumOf { 1 shl it.ordinal })
    }
    val eligibleSelection = available.filterTo(mutableSetOf()) { selected and (1 shl it.ordinal) != 0 }
    WindowDialog(
        show = true,
        title = action.title,
        summary = when {
            failure != null -> failure
            BackupSection.MONITOR in listed && BackupSection.MONITOR !in available ->
                "监视器配置当前不可用，将跳过。连接 Root 并退出应用内预览后可操作。"
            action == BackupAction.IMPORT -> "替换所选设置。"
            else -> null
        },
        onDismissRequest = onDismiss,
        confirmText = when {
            !saving -> action.button
            action == BackupAction.EXPORT -> "正在准备…"
            else -> "正在应用…"
        },
        confirmEnabled = !saving && eligibleSelection.isNotEmpty(),
        dismissEnabled = !saving,
        onConfirm = { onConfirm(eligibleSelection) },
    ) {
        BackupSection.entries.filter { it in listed }.forEach { section ->
            SwitchPreference(
                section.label,
                checked = section in eligibleSelection,
                enabled = section in available && !saving,
                onCheckedChange = { checked ->
                    val bit = 1 shl section.ordinal
                    selected = if (checked) selected or bit else selected and bit.inv()
                },
            )
        }
    }
}
