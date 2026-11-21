package io.stari.monitor.next.ui

import android.os.SystemClock
import io.stari.monitor.next.BuildConfig
import io.stari.monitor.next.data.MonitorState
import io.stari.monitor.next.protocol.Monitor
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

object Metrics {
    val names = linkedMapOf("cpu" to "CPU", "gpu" to "GPU", "ram" to "内存", "swap" to "交换空间",
        "battery_temperature" to "电池温度", "battery_power" to "电池功率", "battery_voltage" to "电池电压",
        "battery_current" to "电池电流", "fps" to "应用帧率", "cpu_temperature" to "CPU 温度", "network" to "网络速率",
        "time" to "时间", "date" to "日期")
    fun name(id: String) = names[id] ?: id
    fun quality(sample: Monitor.Sample?) = when (sample?.quality) {
        Monitor.Quality.VALID -> "有效"
        Monitor.Quality.WARMING_UP -> "预热中"
        Monitor.Quality.STALE -> "已过期"
        Monitor.Quality.ERROR -> "读取失败"
        else -> "暂不可用"
    }
    fun age(sample: Monitor.Sample?, now: Long = SystemClock.elapsedRealtime()): Long? =
        sample?.boottimeMs?.takeIf { it > 0 && it <= now }?.let { now - it }
    fun isFresh(sample: Monitor.Sample?, interval: Int = 1000, now: Long = SystemClock.elapsedRealtime()): Boolean =
        sample?.quality == Monitor.Quality.VALID && sample.value.isFinite() && (age(sample, now)?.let {
            it <= if (sample.metricId == "fps") 3000L else maxOf(5000L, interval * 3L)
        } == true)
    fun value(item: Monitor.Item, sample: Monitor.Sample?, config: Monitor.Configuration, now: Long): String {
        if (item.id == "time") return SimpleDateFormat(if (config.clock24H) "HH:mm${if (config.clockSeconds) ":ss" else ""}" else "hh:mm${if (config.clockSeconds) ":ss" else ""} a", Locale.getDefault()).format(Date())
        if (item.id == "date") {
            val parts = buildList { if (config.dateYear) add("yyyy"); if (config.dateMonth) add("MM"); if (config.dateDay) add("dd") }
            return if (parts.isEmpty()) "—" else SimpleDateFormat(parts.joinToString("/"), Locale.getDefault()).format(Date())
        }
        if (!isFresh(sample, item.intervalMs, now) || sample == null) return "—"
        fun number(value: Double): String {
            val digits = when (item.decimals) {
                0, 1, 2 -> item.decimals
                3 -> if (abs(value) < 10) 2 else 1
                4 -> if (abs(value) < 10) 2 else 0
                6 -> if (value < 100) 1 else 0
                else -> if (abs(value) < 10) 1 else 0
            }
            return String.format(Locale.ROOT, "%.${digits}f", value)
        }
        fun rate(value: Double): String = when (item.unit) {
            "B/s" -> "${number(value)} B/s"
            "KB/s" -> "${number(value / 1024)} KB/s"
            "MB/s" -> "${number(value / (1024 * 1024))} MB/s"
            else -> when {
            abs(value) >= 1024 * 1024 -> "${number(value / (1024 * 1024))} MB/s"
            abs(value) >= 1024 -> "${number(value / 1024)} KB/s"
            else -> "${number(value)} B/s"
            }
        }
        if (item.id == "network") return "↓${rate(sample.value)} ↑${sample.valuesList.firstOrNull()?.takeIf { it.isFinite() }?.let(::rate) ?: "—"}"
        if (item.id == "cpu" || item.id == "gpu") {
            return buildList {
                if (item.showUsage) add(if (sample.hasUsage) "${number(sample.value)}${item.unit}" else "—")
                if (item.showFrequency) add(if (sample.hasFrequency) "${number(sample.minimum)}–${number(sample.maximum)} MHz" else "— MHz")
            }.joinToString(" · ").ifEmpty { "—" }
        }
        val scaled = if (item.unit == "mA" || item.unit == "mV") sample.value * 1000 else sample.value
        val prefix = if (item.id in listOf("battery_current", "battery_power") && scaled > 0) "+" else ""
        return "$prefix${number(scaled)}${item.unit}"
    }
    fun diagnostic(state: MonitorState, connection: String): String = buildString {
        val current = state.snapshot
        appendLine("StariM RS ${BuildConfig.VERSION_NAME} / build ${BuildConfig.VERSION_CODE}")
        appendLine("连接：$connection")
        appendLine("设备：${current?.device ?: "未知"}")
        appendLine("后端：${current?.backendVersion ?: "未握手"} / 协议 ${current?.protocolVersion ?: "未知"}")
        appendLine("会话：${current?.sessionId ?: "—"} / 修订 ${current?.revision ?: "—"}")
        appendLine("客户端：${current?.activeClients ?: 0} / 序列 ${state.sequence}")
        appendLine("显示宿主：${state.host?.attached ?: false} / ${state.host?.mode ?: "—"}")
        appendLine(state.host?.detail ?: "尚无 SystemUI 宿主报告")
        current?.capabilitiesList?.forEach { appendLine("能力 ${it.metricId}：${it.available} / ${it.source} / ${it.detail}") }
        state.samples.values.forEach { appendLine("${it.metricId}：${quality(it)} / ${it.value} ${it.unit} / age=${age(it)}ms / ${it.source} / ${it.detail}") }
    }
}
