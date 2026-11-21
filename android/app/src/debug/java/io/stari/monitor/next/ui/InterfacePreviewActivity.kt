package io.stari.monitor.next.ui

import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.stari.monitor.next.data.ConnectionStatus
import io.stari.monitor.next.data.MonitorState
import io.stari.monitor.next.layout.DisplayProfiles
import io.stari.monitor.next.protocol.Monitor
import top.yukonga.miuix.kmp.basic.NavigationBar
import top.yukonga.miuix.kmp.basic.NavigationBarItem
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController

/** Debug-only preview of production pages with local drag ordering. */
class InterfacePreviewActivity : ComponentActivity() {
    private val model: MonitorViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val config = assets.open("preview-state.pb").use { Monitor.Response.parseFrom(it).state.config }
            .toBuilder().setEnabled(true).setHomeEnabled(true).setGpuProfile("mtk").build()
        val now = SystemClock.elapsedRealtime()
        val state = MonitorState(
            snapshot = Monitor.State.newBuilder().setConfig(config).setDevice("界面预览").setBackendVersion("preview").build(),
            host = Monitor.HostReport.newBuilder().setAttached(true).setBoottimeMs(now).build(),
            samples = mapOf(
                "cpu" to Monitor.Sample.newBuilder().setMetricId("cpu").setQuality(Monitor.Quality.VALID).setValue(42.0)
                    .setHasUsage(true).setHasFrequency(true).setMinimum(700.0).setMaximum(2000.0).setText("8 cores")
                    .addAllValues(listOf(100.0, 96.0, 92.0, 88.0, 83.0, 80.0, 76.0, 28.0)).setBoottimeMs(now).build(),
                "gpu" to Monitor.Sample.newBuilder().setMetricId("gpu").setQuality(Monitor.Quality.VALID).setValue(94.0)
                    .setHasUsage(true).setHasFrequency(true).setMinimum(130.0).setMaximum(130.0).setBoottimeMs(now).build(),
                "ram" to previewMetric("ram", 77.0, "%", now),
                "swap" to previewMetric("swap", 69.0, "%", now),
                "battery_temperature" to previewMetric("battery_temperature", 43.0, "°C", now),
                "battery_power" to previewMetric("battery_power", -3.1, "W", now),
                "battery_voltage" to previewMetric("battery_voltage", 3.92, "V", now),
                "battery_current" to previewMetric("battery_current", -0.8, "A", now),
                "cpu_temperature" to previewMetric("cpu_temperature", 36.7, "°C", now),
                "fps" to previewMetric("fps", 118.0, "fps", now),
                "network" to previewMetric("network", 1024.0, "auto", now)
            ),
            receivedAt = now
        )
        val connection = ConnectionStatus(connected = true, message = "界面预览")
        val initialPage = intent.getIntExtra("page", 0).coerceIn(0, 2)
        setContent {
            val controller = remember { ThemeController(ColorSchemeMode.System) }
            MiuixTheme(controller = controller) {
                var page by rememberSaveable { mutableIntStateOf(initialPage) }
                var display by remember { mutableStateOf(config) }
                val titles = listOf("主页", "状态栏", "设置")
                Scaffold(
                    topBar = { SmallTopAppBar(title = if (page == 0) androidx.compose.ui.res.stringResource(io.stari.monitor.next.R.string.app_name) else titles[page]) },
                    bottomBar = {
                        NavigationBar {
                            titles.forEachIndexed { index, title ->
                                NavigationBarItem(selected = page == index, onClick = { page = index },
                                    icon = tabIcon(index), label = title)
                            }
                        }
                    }
                ) { padding ->
                    Column(Modifier.fillMaxSize().padding(padding)) {
                        when (page) {
                            0 -> Dashboard(state, connection, now, previewShowing = true)
                            1 -> DisplayPage(display, true, model) { landscape, ids, settled ->
                                val profile = DisplayProfiles.stored(display, landscape).toBuilder()
                                DisplayProfiles.reorder(profile, ids)
                                display = display.toBuilder().apply {
                                    if (landscape) setLandscapeProfile(profile) else setPortraitProfile(profile)
                                }.build()
                                settled()
                            }
                            2 -> SettingsPage(config, true, model, {}, {}, {}, {}, {}, {})
                        }
                    }
                }
            }
        }
    }
}

private fun previewMetric(id: String, value: Double, unit: String, now: Long) =
    Monitor.Sample.newBuilder().setMetricId(id).setValue(value).setUnit(unit)
        .setQuality(Monitor.Quality.VALID).setBoottimeMs(now).build()
