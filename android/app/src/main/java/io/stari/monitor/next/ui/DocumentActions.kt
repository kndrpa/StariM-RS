package io.stari.monitor.next.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import io.stari.monitor.next.diagnostics.DiagnosticBundle
import io.stari.monitor.next.diagnostics.DiagnosticLog

@Composable
internal fun DiagnosticDeliveryHost(model: MonitorViewModel) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val diagnosticPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val archive = model.pendingDiagnostic
        model.pendingDiagnostic = null
        if (uri != null) model.saveDiagnostic(uri, archive)
    }
    LaunchedEffect(model, lifecycle, context, diagnosticPicker) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            model.diagnosticDelivery.collect { delivery ->
                if (delivery == null || !model.takeDiagnosticDelivery(delivery)) return@collect
                try {
                    if (delivery.share) {
                        val intent = DiagnosticBundle.shareIntent(context, delivery.archive)
                        context.startActivity(Intent.createChooser(intent, "分享诊断日志"))
                    } else {
                        model.pendingDiagnostic = delivery.archive
                        diagnosticPicker.launch(delivery.archive.name)
                    }
                } catch (error: ActivityNotFoundException) {
                    model.pendingDiagnostic = null
                    DiagnosticLog.error("diagnostic", "No activity for diagnostic archive", error)
                    model.showError(if (delivery.share) "找不到可分享日志的应用" else "无法打开文件选择器")
                }
            }
        }
    }
}

@Composable
internal fun rememberBackupDocuments(model: MonitorViewModel): () -> Unit {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json"),
        model::finishBackupSave)
    val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) model.readBackup(uri)
    }
    LaunchedEffect(model, lifecycle, picker) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            model.backupExport.collect { export ->
                if (export == null || !model.beginBackupSave(export)) return@collect
                try {
                    picker.launch(export.name)
                } catch (error: ActivityNotFoundException) {
                    model.finishBackupSave(null)
                    DiagnosticLog.error("backup", "Could not open save picker", error)
                    model.showError("无法打开文件保存界面")
                }
            }
        }
    }
    return remember(model, importPicker) {
        {
            try {
                importPicker.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
            } catch (error: ActivityNotFoundException) {
                DiagnosticLog.error("backup", "Could not open backup picker", error)
                model.showError("无法打开文件选择器")
            }
        }
    }
}

@Composable
internal fun BackupPage(
    model: MonitorViewModel,
    canBackUpMonitor: Boolean,
    canResetMonitor: Boolean,
    hasCheckpoint: Boolean,
    onImport: () -> Unit,
) {
    val dialog by model.backupDialog.collectAsStateWithLifecycle()
    val readingBackup by model.readingBackup.collectAsStateWithLifecycle()
    var restoreMonitor by rememberSaveable { mutableStateOf(false) }
    dialog?.let { current ->
        val listed = current.imported?.sections ?: BackupSection.entries.toSet()
        val monitorAvailable = if (current.action == BackupAction.RESET) canResetMonitor else canBackUpMonitor
        BackupDialog(current.action, listed, if (monitorAvailable) listed else listed - BackupSection.MONITOR,
            saving = current.saving, failure = current.failure,
            onDismiss = model::dismissBackup, onConfirm = model::confirmBackup)
    }
    val canRestoreMonitor = canBackUpMonitor && hasCheckpoint
    WindowDialog(
        show = restoreMonitor,
        title = "恢复上一次监视器配置？",
        onDismissRequest = { restoreMonitor = false },
        confirmText = "恢复",
        confirmEnabled = canRestoreMonitor,
        onConfirm = {
            restoreMonitor = false
            model.restoreMonitorConfig()
        },
    )
    LazyColumn(
        modifier = Modifier.appPageScroll(), contentPadding = preferenceListPadding(),
        verticalArrangement = Arrangement.spacedBy(14.dp), overscrollEffect = appOverscrollEffect(),
    ) {
        item {
            PreferenceGroup("备份") {
                arrow("导出备份", icon = Icons.Rounded.Upload, enabled = !readingBackup) {
                    model.showBackup(BackupAction.EXPORT)
                }
                arrow("导入备份", summary = if (readingBackup) "正在读取…" else null,
                    icon = Icons.Rounded.Download, enabled = !readingBackup, onClick = onImport)
            }
        }
        item {
            PreferenceGroup("恢复") {
                if (canRestoreMonitor) arrow("恢复上一次监视器配置", enabled = !readingBackup) { restoreMonitor = true }
                arrow("恢复默认设置", icon = Icons.Rounded.Restore, enabled = !readingBackup) {
                    model.showBackup(BackupAction.RESET)
                }
            }
        }
    }
}
