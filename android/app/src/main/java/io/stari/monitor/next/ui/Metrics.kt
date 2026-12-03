package io.stari.monitor.next.ui

import android.os.SystemClock
import io.stari.monitor.next.protocol.Monitor

object Metrics {
    val names = linkedMapOf("cpu" to "CPU", "gpu" to "GPU", "ram" to "内存", "swap" to "交换空间",
        "battery_temperature" to "电池温度", "battery_power" to "电池功率", "battery_voltage" to "电池电压",
        "battery_current" to "电池电流", "battery_level" to "电池电量", "fps" to "应用帧率", "cpu_temperature" to "CPU 温度", "network" to "网络速率",
        "time" to "时间", "date" to "日期")
    internal val diagnosticIds = names.keys - setOf("time", "date")
    fun name(id: String) = names[id] ?: id
    internal val fpsSources = linkedMapOf("" to "自动", "task" to "系统任务", "timestats" to "应用图层",
        "fpsgo" to "联发科 FPSGO", "panel" to "屏幕节奏")
    internal fun fpsSourceName(id: String) = fpsSources[id] ?: id
    fun isFresh(sample: Monitor.Sample?, interval: Int = 1000, now: Long = SystemClock.elapsedRealtime()): Boolean =
        sample != null && sample.value.isFinite() && MetricFormat.quality(sample, interval, now) == Monitor.Quality.VALID
}
