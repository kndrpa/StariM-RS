package io.stari.monitor.next.ui

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.stari.monitor.next.layout.DisplayProfiles
import io.stari.monitor.next.protocol.Monitor
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.roundToInt
import kotlin.math.sin

@Composable
internal fun previewSamples(config: Monitor.Configuration?, profile: Monitor.DisplayProfile?, dashboardMetrics: Set<String>,
    charging: Boolean): State<Map<String, Monitor.Sample>>? {
    if (config == null) return null
    val homeMetrics = if (config.homeEnabled) dashboardMetrics else emptySet()
    if (profile == null && homeMetrics.isEmpty()) return null
    val demands = remember(config.itemsList, profile, homeMetrics) {
        val visible = profile?.let(DisplayProfiles::sampledItems).orEmpty() + homeMetrics
        config.itemsList.filter { it.id in visible }.associate { it.id to it.intervalMs.toLong().coerceAtLeast(250L) }
    }
    if (demands.isEmpty()) return null
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val power = config.powerMultiplier
    val samples = remember(demands, power, charging) { mutableStateOf<Map<String, Monitor.Sample>>(emptyMap()) }
    LaunchedEffect(demands, power, charging, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val latest = mutableMapOf<String, Monitor.Sample>()
            while (isActive) {
                val now = SystemClock.elapsedRealtime()
                val dueAt = demands.minOf { (id, interval) ->
                    val previous = latest[id]
                    val sample = if (previous != null && now < previous.boottimeMs + interval) previous
                    else previewSample(id, now, power, charging).also { latest[id] = it }
                    sample.boottimeMs + interval
                }
                samples.value = latest.toMap()
                delay((dueAt - SystemClock.elapsedRealtime()).coerceAtLeast(1L))
            }
        }
    }
    return samples
}

private fun previewSample(id: String, now: Long, power: Double, charging: Boolean): Monitor.Sample {
    val t = now / 1000.0
    fun wave(low: Double, high: Double, rate: Double, phase: Double = 0.0): Double =
        low + (high - low) * (sin(t * rate + phase) + 1) / 2
    fun batteryCurrent() = wave(.2, 1.5, .44) * if (charging) 1 else -1

    val sample = Monitor.Sample.newBuilder().setMetricId(id).setBoottimeMs(now)
        .setQuality(Monitor.Quality.VALID)
    when (id) {
        "cpu" -> {
            val cores = List(8) { wave(4.0, 97.0, .85 + .07 * it, it * .61).roundToInt().toDouble() }
            val min = wave(500.0, 1250.0, .82).roundToInt().toDouble()
            val max = wave(1700.0, 2900.0, .69).roundToInt().toDouble()
            sample.setValue(cores.average()).setUnit("%").setHasUsage(true).addAllValues(cores)
                .setHasFrequency(true).setMinimum(min).setMaximum(max)
        }
        "gpu" -> {
            val usage = wave(0.0, 95.0, .61, 2.0).roundToInt().toDouble()
            val mhz = wave(130.0, 860.0, .53).roundToInt().toDouble()
            sample.setValue(usage).setUnit("%").setHasUsage(true)
                .setHasFrequency(true).setMinimum(mhz).setMaximum(mhz)
        }
        "ram" -> sample.setValue(wave(42.0, 78.0, .12)).setUnit("%")
        "swap" -> sample.setValue(wave(8.0, 36.0, .08)).setUnit("%")
        "battery_temperature" -> sample.setValue(wave(32.0, 43.0, .15)).setUnit("°C")
        "cpu_temperature" -> sample.setValue(wave(38.0, 72.0, .27)).setUnit("°C")
        "battery_voltage" -> sample.setValue(wave(3.84, 4.19, .11)).setUnit("V")
        "battery_level" -> sample.setValue(if (charging) 76.0 else 68.0).setUnit("%")
        "battery_current" -> sample.setValue(batteryCurrent()).setUnit("A")
        "battery_power" -> sample.setValue(batteryCurrent() * wave(3.84, 4.19, .11) * power).setUnit("W")
            .setBatteryCharging(charging)
        "fps" -> sample.setValue(wave(48.0, 120.0, .77, 1.0)).setUnit("fps")
        "network" -> sample.setValue(wave(0.0, 8_000_000.0, .41)).addValues(wave(0.0, 950_000.0, .93))
    }
    return sample.build()
}
