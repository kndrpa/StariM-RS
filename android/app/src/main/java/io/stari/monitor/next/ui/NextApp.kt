package io.stari.monitor.next.ui

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.SideEffect
import androidx.core.view.WindowCompat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.view.SoundEffectConstants
import android.content.res.Configuration
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Speed
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.stari.monitor.next.data.ConnectionStatus
import io.stari.monitor.next.data.MonitorState
import io.stari.monitor.next.protocol.Monitor
import io.stari.monitor.next.diagnostics.DiagnosticBundle
import io.stari.monitor.next.layout.DisplayProfiles
import io.stari.monitor.next.systemui.AppPreviewStrip
import java.io.IOException
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.NavigationBar
import top.yukonga.miuix.kmp.basic.NavigationBarItem
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController
import top.yukonga.miuix.kmp.window.WindowDialog

@Composable
fun NextApp(model: MonitorViewModel) {
    val context = LocalContext.current
    val view = LocalView.current
    val preferences = remember(context) { context.getSharedPreferences("appearance", Context.MODE_PRIVATE) }
    var theme by remember(preferences) {
        val saved = preferences.getString("theme", null)
        mutableStateOf(AppThemeMode.entries.firstOrNull { it.name == saved } ?: AppThemeMode.SYSTEM)
    }
    var clickSounds by remember(preferences) { mutableStateOf(preferences.getBoolean("click_sounds", false)) }
    val onClickSoundsChange: (Boolean) -> Unit = { enabled ->
        clickSounds = enabled
        preferences.edit().putBoolean("click_sounds", enabled).apply()
    }
    val playClick = remember(view) {
        { view.playSoundEffect(SoundEffectConstants.CLICK) }
    }
    val onThemeChange: (AppThemeMode) -> Unit = { selected ->
        theme = selected
        preferences.edit().putString("theme", selected.name).apply()
    }
    val dark = when (theme) {
        AppThemeMode.SYSTEM -> isSystemInDarkTheme()
        AppThemeMode.LIGHT -> false
        AppThemeMode.DARK -> true
    }
    val controller = remember(dark) { ThemeController(if (dark) ColorSchemeMode.Dark else ColorSchemeMode.Light) }
    SideEffect {
        view.isSoundEffectsEnabled = clickSounds
        (context as? Activity)?.window?.let { window ->
            WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
    }
    StariTheme(controller, playClick) {
        val state by model.state.collectAsStateWithLifecycle()
        val connection by model.connection.collectAsStateWithLifecycle()
        val diagnosticBusy by model.diagnosticBusy.collectAsStateWithLifecycle()
        val preview by model.preview.collectAsStateWithLifecycle()
        val layoutPreview by model.layoutPreview.collectAsStateWithLifecycle()
        var previewCharging by rememberSaveable { mutableStateOf(false) }
        val config = preview ?: state.snapshot?.config
        val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
        val stripConfig = preview?.takeIf { it.enabled && (if (landscape) it.showLandscape else it.showPortrait) }
        val stripProfile = stripConfig?.let {
            val profile = layoutPreview?.takeIf { update -> update.landscape == landscape }?.profile
                ?: DisplayProfiles.stored(it, landscape)
            DisplayProfiles.resolveCharging(it, profile, previewCharging)
                .takeIf { layout -> DisplayProfiles.displayRows(it, layout).isNotEmpty() }
        }
        val simulating = preview != null
        var tab by rememberSaveable { mutableIntStateOf(0) }
        var settingsPage by rememberSaveable { mutableIntStateOf(0) }
        var restartSystemUi by rememberSaveable { mutableStateOf(false) }
        var reset by remember { mutableStateOf(false) }
        var imported by remember { mutableStateOf<String?>(null) }
        val simulated = previewSamples(preview, stripProfile, tab == 0 && preview?.homeEnabled == true, previewCharging)
        val now = SystemClock.elapsedRealtime()
        val scope = rememberCoroutineScope()
        val diagnosticPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
            val archive = model.pendingDiagnostic
            model.pendingDiagnostic = null
            if (uri != null) scope.launch {
                runCatching {
                    withContext(Dispatchers.IO) {
                        check(archive?.isFile == true) { "日志文件已失效，请重新导出" }
                        context.contentResolver.openOutputStream(uri, "wt")?.use { output -> archive.inputStream().use { it.copyTo(output) } }
                            ?: throw IOException("无法写入所选位置")
                    }
                }.onSuccess { model.notice("诊断日志已保存") }.onFailure { model.notice(it.message ?: "导出失败") }
            }
        }
        val exportPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
            val backup = model.pendingBackup
            model.pendingBackup = null
            if (uri != null && backup != null) scope.launch {
                runCatching {
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openOutputStream(uri, "wt")?.bufferedWriter(Charsets.UTF_8)?.use { it.write(backup) }
                            ?: throw IOException("无法写入所选位置")
                    }
                }.onSuccess { model.notice("配置备份已保存") }.onFailure { model.notice(it.message ?: "导出失败") }
            }
        }
        val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) scope.launch {
                runCatching {
                    withContext(Dispatchers.IO) {
                        val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
                            val output = ByteArrayOutputStream()
                            val buffer = ByteArray(8192)
                            while (output.size() <= 131_072) {
                                val size = input.read(buffer, 0, minOf(buffer.size, 131_073 - output.size()))
                                if (size < 0) break
                                output.write(buffer, 0, size)
                            }
                            output.toByteArray()
                        } ?: throw IOException("无法读取备份")
                        if (bytes.size > 131_072) throw IOException("备份超过 128 KiB 限制")
                        bytes.toString(Charsets.UTF_8)
                    }
                }.onSuccess { imported = it }.onFailure { model.notice(it.message ?: "读取失败") }
            }
        }
        val aboutSubpage = tab == 2 && settingsPage >= 2
        val backToSettings = {
            settingsPage = when (settingsPage) {
                4, 5 -> 3
                3 -> 2
                else -> 0
            }
        }
        BackHandler(enabled = tab == 2 && settingsPage != 0, onBack = backToSettings)
        LaunchedEffect(tab, simulating) { model.showDashboard(tab == 0 && !simulating) }
        val titles = listOf("主页", "状态栏", "设置")
        val icons = remember { (0..2).map(::tabIcon) }
        Scaffold(
            topBar = {
                val title = when {
                    tab == 0 -> androidx.compose.ui.res.stringResource(io.stari.monitor.next.R.string.app_name)
                    tab == 1 -> "状态栏"
                    settingsPage == 1 -> "诊断"
                    settingsPage == 2 -> "关于"
                    settingsPage == 3 -> "开源许可"
                    settingsPage == 4 -> "项目许可证"
                    settingsPage == 5 -> "第三方许可全文"
                    else -> "设置"
                }
                if (aboutSubpage || (stripConfig != null && stripProfile != null)) {
                    Column(Modifier.windowInsetsPadding(WindowInsets.statusBars.only(WindowInsetsSides.Top))) {
                        if (stripConfig != null && stripProfile != null) {
                            val tint = if (stripConfig.autoTint) MiuixTheme.colorScheme.onBackground.toArgb() else stripConfig.textColor
                            AppPreviewStrip(stripConfig, stripProfile, tint, simulated, Modifier.fillMaxWidth())
                        }
                        if (aboutSubpage) {
                            Row(Modifier.fillMaxWidth().heightIn(min = 54.dp).padding(horizontal = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    IconButton(onClick = { playClick(); backToSettings() }) {
                                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回",
                                        tint = MiuixTheme.colorScheme.onBackground)
                                }
                                Text(title, fontSize = 23.sp, fontWeight = FontWeight.SemiBold)
                            }
                        } else SmallTopAppBar(title = title)
                    }
                } else {
                    SmallTopAppBar(title = title)
                }
            },
            bottomBar = {
                Column(Modifier.fillMaxWidth()) {
                    if (simulating) Text("模拟数据", fontSize = 11.sp,
                        color = MiuixTheme.colorScheme.onSurfaceContainerVariant,
                        modifier = Modifier.align(Alignment.End).padding(end = 16.dp, bottom = 4.dp))
                    if (!aboutSubpage) {
                        NavigationBar {
                            titles.forEachIndexed { index, title -> NavigationBarItem(
                                selected = tab == index, onClick = {
                                    playClick()
                                    tab = index
                                    if (index == 2) settingsPage = 0
                                },
                                icon = icons[index], label = title
                            ) }
                        }
                    } else Spacer(Modifier.windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom)))
                }
            }
        ) { padding ->
            Column(Modifier.fillMaxSize().padding(padding)) {
                state.notice?.let { message ->
                    Card(modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp), insideMargin = PaddingValues(12.dp)) {
                        Text(message, fontSize = 14.sp)
                        TextButton(text = "知道了", onClick = model::clearNotice)
                    }
                }
                if (tab == 2 && settingsPage == 1) {
                    TextButton(text = "‹ 设置",
                        onClick = backToSettings, modifier = Modifier.padding(start = 16.dp, top = 4.dp))
                }
                when {
                    tab == 2 && settingsPage == 2 -> AboutPage { settingsPage = 3 }
                    tab == 2 && settingsPage == 3 -> LicenseListPage(
                        onOpenProjectLicense = { settingsPage = 4 }, onOpenNotices = { settingsPage = 5 })
                    tab == 2 && settingsPage >= 4 -> LicenseTextPage(thirdParty = settingsPage == 5)
                    config == null -> SetupPage(connection, model::retry,
                        model::setPreview.takeIf { model.supportsPreview },
                        onRestartSystemUi = if (tab == 0) ({ restartSystemUi = true }) else null,
                        settings = if (tab == 2) ({
                            AppearanceSettings(theme, onThemeChange, clickSounds, onClickSoundsChange)
                        }) else null,
                        onOpenAbout = if (tab == 2) ({ settingsPage = 2 }) else null)
                    tab == 0 -> {
                        val dashboardState = if (preview == null) state else state.copy(
                            snapshot = Monitor.State.newBuilder().setConfig(config).build(),
                            samples = simulated, receivedAt = simulated.values.maxOfOrNull { it.boottimeMs } ?: 0)
                        Dashboard(
                            dashboardState, connection, now, previewShowing = preview?.let { stripProfile != null },
                            onRestartSystemUi = { restartSystemUi = true }, dark = dark
                        )
                    }
                    tab == 1 -> DisplayPage(config, connection.connected || preview != null, model)
                    else -> when (settingsPage) {
                        1 -> DiagnosticsPage(state, connection, now, model, diagnosticBusy,
                            onCopy = {
                                (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                                    .setPrimaryClip(ClipData.newPlainText("Stari 诊断", Metrics.diagnostic(state, connection.message)))
                                model.notice("诊断信息已复制")
                            }, onExport = {
                                model.diagnostics { archive -> model.pendingDiagnostic = archive; diagnosticPicker.launch(archive.name) }
                            }, onShare = {
                                model.diagnostics { archive -> context.startActivity(Intent.createChooser(DiagnosticBundle.shareIntent(context, archive), "分享诊断日志")) }
                            })
                        else -> SettingsPage(config, connection.connected || preview != null, model,
                            onExport = { model.exportConfig { json -> model.pendingBackup = json; withContext(Dispatchers.Main) { exportPicker.launch("starim-rs.json") } } },
                            onImport = { importPicker.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) },
                            onReset = { reset = true }, onRestartSystemUi = model::restartSystemUi,
                            onOpenDiagnostics = { settingsPage = 1 }, onOpenAbout = { settingsPage = 2 },
                            preview = preview != null, onPreviewChange = model::setPreview.takeIf { model.supportsPreview },
                            previewCharging = previewCharging, onPreviewChargingChange = { previewCharging = it },
                            appearanceSettings = {
                                AppearanceSettings(theme, onThemeChange, clickSounds, onClickSoundsChange)
                            })
                    }
                }
            }
        }
        WindowDialog(show = restartSystemUi, title = "重启 SystemUI？", onDismissRequest = { restartSystemUi = false }) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TextButton(text = "取消", onClick = { restartSystemUi = false }, modifier = Modifier.weight(1f))
                TextButton(text = "重启", onClick = {
                    restartSystemUi = false
                    model.restartSystemUi()
                }, modifier = Modifier.weight(1f))
            }
        }
        WindowDialog(show = reset, title = "恢复默认设置？", summary = "重置全部设置。", onDismissRequest = { reset = false }) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TextButton(text = "取消", onClick = { reset = false }, modifier = Modifier.weight(1f))
                TextButton(text = "恢复默认", onClick = { reset = false; model.reset() }, modifier = Modifier.weight(1f))
            }
        }
        WindowDialog(show = imported != null, title = "导入此配置？", summary = "将替换当前设置。", onDismissRequest = { imported = null }) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TextButton(text = "取消", onClick = { imported = null }, modifier = Modifier.weight(1f))
                TextButton(text = "导入", onClick = { imported?.let(model::importConfig); imported = null }, modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
internal fun Panel(title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(18.dp)) {
        if (title != null) { Text(title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold); Spacer(Modifier.height(10.dp)) }
        content()
    }
}

@Composable
private fun StariTheme(controller: ThemeController, playClick: () -> Unit, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalClickSound provides playClick) {
        MiuixTheme(controller = controller, content = content)
    }
}

@Composable
internal fun Hint(text: String) { Text(text, fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceContainerVariant) }

@Composable
private fun SetupPage(connection: ConnectionStatus, retry: () -> Unit, onPreviewChange: ((Boolean) -> Unit)?,
    settings: (@Composable () -> Unit)?,
    onRestartSystemUi: (() -> Unit)?, onOpenAbout: (() -> Unit)?) {
    val playClick = LocalClickSound.current
    LazyColumn(contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (settings != null) item { settings() }
        item {
            Card(modifier = Modifier.fillMaxWidth()
                .then(if (onRestartSystemUi == null) Modifier else Modifier.clickable(
                    onClickLabel = "重启 SystemUI", role = Role.Button,
                    onClick = { playClick(); onRestartSystemUi() }
                )), insideMargin = PaddingValues(18.dp)) {
                Text("等待连接", fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(10.dp))
                Text(connection.message)
            }
            Spacer(Modifier.height(12.dp))
            Panel {
                Button(onClick = { playClick(); retry() }) { Text("重试") }
                if (onPreviewChange != null) {
                    SwitchPreference(title = "应用内预览", checked = false, onCheckedChange = onPreviewChange)
                }
                if (onOpenAbout != null) TextButton(text = "关于", onClick = onOpenAbout)
            }
        }
    }
}

@Composable
private fun DiagnosticsPage(state: MonitorState, connection: ConnectionStatus, now: Long, model: MonitorViewModel,
    diagnosticBusy: Boolean, onCopy: () -> Unit, onExport: () -> Unit, onShare: () -> Unit) {
    var diagnosticNow by remember { mutableLongStateOf(now) }
    LaunchedEffect(Unit) {
        while (isActive) {
            diagnosticNow = SystemClock.elapsedRealtime()
            delay(1000)
        }
    }
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item { Panel {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TextButton(text = if (diagnosticBusy) "收集中…" else "导出日志", enabled = !diagnosticBusy, onClick = onExport)
                TextButton(text = "分享日志", enabled = !diagnosticBusy, onClick = onShare)
            }
            Spacer(Modifier.height(10.dp))
            TextButton(text = "复制摘要", onClick = onCopy)
        } }
        item { Panel("连接与协议") {
            Text(connection.message)
            Hint("重试次数 ${connection.attempts} · 协议 ${state.snapshot?.protocolVersion ?: "尚未握手"}")
            Hint("后端 ${state.snapshot?.backendVersion ?: "—"} · 配置修订 ${state.snapshot?.revision ?: "—"}")
            Hint("会话 ${state.snapshot?.sessionId ?: "—"}")
            Hint("采样序列 ${state.sequence} · 活跃客户端 ${state.snapshot?.activeClients ?: 0}")
            TextButton(text = "刷新完整状态", enabled = connection.connected, onClick = model::refresh)
        } }
        item { Panel("SystemUI 宿主") {
            val host = state.host
            val recentHost = host != null && host.boottimeMs in (diagnosticNow - 30_000).coerceAtLeast(1)..diagnosticNow
            Text(if (host?.attached == true && connection.connected && recentHost) "已附着" else "未确认附着或报告已过期")
            Hint(host?.detail ?: "未收到显示状态。请启用模块、勾选系统界面作用域并重启手机。")
            Hint("模式 ${host?.mode ?: "—"} · 版本 ${host?.version ?: "—"}")
            Hint("报告时间 ${host?.boottimeMs?.takeIf { it in 1..diagnosticNow }?.let { "${(diagnosticNow - it) / 1000} 秒前" } ?: "未知"}")
        } }
        items(state.snapshot?.capabilitiesList ?: emptyList(), key = { it.metricId }) { capability ->
            val sample = state.samples[capability.metricId]
            Panel(Metrics.name(capability.metricId)) {
                Text(if (capability.available) "数据源可用" else "当前设备不可用")
                Hint(capability.source.ifBlank { "无来源" })
                if (capability.detail.isNotBlank()) Hint(capability.detail)
                Hint("样本 ${Metrics.quality(sample)} · ${Metrics.age(sample, diagnosticNow)?.let { "${it / 1000.0} 秒前" } ?: "尚无时间戳"}")
                if (sample?.detail?.isNotBlank() == true) Hint(sample.detail)
                if (sample?.metricId in listOf("cpu", "gpu")) Hint("占用率 ${sample?.hasUsage == true} · 频率 ${sample?.hasFrequency == true}")
            }
        }
    }
}

internal fun tabIcon(index: Int): ImageVector = when (index) {
    0 -> Icons.Rounded.Home
    1 -> Icons.Rounded.Speed
    else -> Icons.Rounded.Settings
}
