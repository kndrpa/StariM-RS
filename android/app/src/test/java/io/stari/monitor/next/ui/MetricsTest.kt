package io.stari.monitor.next.ui

import io.stari.monitor.next.protocol.Monitor
import org.junit.Assert.*
import org.junit.Test

class MetricsTest {
    private val now = 100_000L
    private fun item(id: String, unit: String) = Monitor.Item.newBuilder().setId(id).setUnit(unit)
        .setIntervalMs(1000).setDecimals(1).build()
    private fun sample(value: Double) = Monitor.Sample.newBuilder().setValue(value)
        .setQuality(Monitor.Quality.VALID).setBoottimeMs(now).build()

    @Test fun dashboardSamplingFollowsVisibleMetricCards() {
        val defaults = HomeLayout()
        assertEquals(setOf("cpu", "gpu", "ram", "swap", "battery_temperature", "battery_power"),
            defaults.visibleMetrics())
        val gpuOnly = HomeCard.entries.filter { it.metricId != null && it != HomeCard.GPU }.toSet()
        assertEquals(setOf("gpu"), defaults.copy(hidden = gpuOnly).visibleMetrics())
        assertTrue(defaults.copy(hidden = gpuOnly + HomeCard.GPU).visibleMetrics().isEmpty())
    }

    @Test fun legalZeroAndUnavailableAreDifferent() {
        assertEquals("0.0A", MetricFormat.value(item("battery_current", "A"), sample(0.0), "—"))
        assertFalse(Metrics.isFresh(sample(0.0).toBuilder().setQuality(Monitor.Quality.UNAVAILABLE).build(), 1000, now))
    }
    @Test fun staleValueIsNeverShownAsLive() {
        assertFalse(Metrics.isFresh(sample(-4.5), 1000, now + 10_000))
        assertFalse(Metrics.isFresh(sample(1.0).toBuilder().setBoottimeMs(now + 1).build(), 1000, now))
    }
    @Test fun fixedBatteryUnitsPreserveDischargeDirection() {
        assertEquals("-1500.0mA", MetricFormat.value(item("battery_current", "mA"), sample(-1.5), "—"))
        assertEquals("4100.0mV", MetricFormat.value(item("battery_voltage", "mV"), sample(4.1), "—"))
        assertEquals("+4.5W", MetricFormat.value(item("battery_power", "W"), sample(4.5), "--"))
    }
    @Test fun cpuSubmetricsNeedExplicitAvailabilityFlags() {
        val cpu = item("cpu", "%")
        val s = sample(0.0).toBuilder().setHasUsage(true).setHasFrequency(false).build()
        assertEquals("0.0%", MetricFormat.usage(cpu, s, "—"))
        assertFalse(MetricFormat.hasFrequency(s))
        assertFalse(MetricFormat.hasFrequency(s.toBuilder().setHasFrequency(true).setMaximum(Double.NaN).build()))
    }

    @Test fun customUnitsChangeTextWhilePreservingScale() {
        val temperature = item("cpu_temperature", "°C").toBuilder().setUnitSuffix("°").build()
        val power = item("battery_power", "W").toBuilder().setUnitSuffix("w").build()
        val voltage = item("battery_voltage", "mV").toBuilder().setUnitSuffix("").build()
        val fps = item("fps", "fps").toBuilder().setUnitSuffix(" FPS").build()
        assertEquals("42.0°", MetricFormat.value(temperature, sample(42.0), "--"))
        assertEquals("-4.5w", MetricFormat.value(power, sample(-4.5), "--"))
        assertEquals("4100.0", MetricFormat.value(voltage, sample(4.1), "--"))
        assertEquals("60.0 FPS", MetricFormat.value(fps, sample(60.0), "--"))
    }

    @Test fun freshnessUsesMetricAndIntervalWithoutChangingReportedErrors() {
        val gpu = sample(0.0).toBuilder().setMetricId("gpu").build()
        val fps = gpu.toBuilder().setMetricId("fps").build()

        assertEquals(Monitor.Quality.VALID, MetricFormat.quality(gpu, 1000, now + 5000))
        assertEquals(Monitor.Quality.STALE, MetricFormat.quality(gpu, 1000, now + 5001))
        assertEquals(Monitor.Quality.VALID, MetricFormat.quality(gpu, 4000, now + 12_000))
        assertEquals(Monitor.Quality.VALID, MetricFormat.quality(fps, 1000, now + 3000))
        assertEquals(Monitor.Quality.STALE, MetricFormat.quality(fps, 1000, now + 3001))
        assertEquals(Monitor.Quality.VALID, MetricFormat.quality(fps, 10_000, now + 12_000))
        assertEquals(Monitor.Quality.STALE, MetricFormat.quality(fps, 10_000, now + 12_001))
        assertEquals(Monitor.Quality.STALE, MetricFormat.quality(gpu, 1000, now - 1))
        assertEquals(Monitor.Quality.STALE, MetricFormat.quality(gpu.toBuilder().setBoottimeMs(0).build(), 1000, now))
        for (quality in listOf(Monitor.Quality.ERROR, Monitor.Quality.WARMING_UP, Monitor.Quality.UNAVAILABLE)) {
            assertEquals(quality, MetricFormat.quality(gpu.toBuilder().setQuality(quality).build(), 1000, now + 10_000))
        }
    }

    @Test fun fpsFormattingOmitsSourceAndKeepsValidZeroAndDecimals() {
        val fps = item("fps", "fps").toBuilder().setDecimals(6).build()
        val task = sample(0.0).toBuilder().setMetricId("fps").setSource("framework.task:42:app.panel.game").build()
        val panel = task.toBuilder().setSource("panel:/sys/measured_fps").setValue(59.9).build()
        assertEquals("0.0", MetricFormat.value(fps, task, "--"))
        assertEquals("59.9", MetricFormat.value(fps, panel, "--"))
        assertEquals("100", MetricFormat.value(fps, task.toBuilder().setValue(100.0).build(), "--"))
    }

    @Test fun networkScalesEachDirectionAndKeepsItsOwnPlaceholder() {
        val auto = item("network", "auto")
        val traffic = sample(2_097_152.0).toBuilder().addValues(512.0).build()
        assertEquals("↓2.0 MB/s ↑512.0 B/s", MetricFormat.value(auto, traffic, "--"))
        assertEquals("↓2048.0 KB/s ↑0.5 KB/s", MetricFormat.value(item("network", "KB/s"), traffic, "--"))
        val noPerSecond = auto.toBuilder().setUnitSuffix("").build()
        assertEquals("↓2.0 MB ↑512.0 B", MetricFormat.value(noPerSecond, traffic, "--"))
        assertEquals("↓2048.0 KB ↑0.5 KB", MetricFormat.value(noPerSecond.toBuilder().setUnit("KB/s").build(), traffic, "--"))
        val missingTx = traffic.toBuilder().setValues(0, Double.NaN).build()
        assertEquals("↓2.0 MB/s ↑--", MetricFormat.value(auto, missingTx, "--"))
        assertEquals("↓2.0 MB/s ↑—", MetricFormat.value(auto, missingTx, "—"))
    }
}
