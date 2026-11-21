package io.stari.monitor.next.ui

import io.stari.monitor.next.protocol.Monitor
import org.junit.Assert.*
import org.junit.Test

class MetricsTest {
    private val now = 100_000L
    private val config = Monitor.Configuration.getDefaultInstance()
    private fun item(id: String, unit: String) = Monitor.Item.newBuilder().setId(id).setUnit(unit)
        .setIntervalMs(1000).setDecimals(1).build()
    private fun sample(value: Double) = Monitor.Sample.newBuilder().setValue(value)
        .setQuality(Monitor.Quality.VALID).setBoottimeMs(now).build()

    @Test fun legalZeroAndUnavailableAreDifferent() {
        assertEquals("0.0A", Metrics.value(item("battery_current", "A"), sample(0.0), config, now))
        assertEquals("—", Metrics.value(item("battery_current", "A"), sample(0.0).toBuilder()
            .setQuality(Monitor.Quality.UNAVAILABLE).build(), config, now))
    }
    @Test fun staleValueIsNeverShownAsLive() {
        assertEquals("—", Metrics.value(item("battery_power", "W"), sample(-4.5), config, now + 10_000))
        assertFalse(Metrics.isFresh(sample(1.0).toBuilder().setBoottimeMs(now + 1).build(), 1000, now))
    }
    @Test fun fixedBatteryUnitsPreserveDischargeDirection() {
        assertEquals("-1500.0mA", Metrics.value(item("battery_current", "mA"), sample(-1.5), config, now))
        assertEquals("4100.0mV", Metrics.value(item("battery_voltage", "mV"), sample(4.1), config, now))
    }
    @Test fun cpuSubmetricsNeedExplicitAvailabilityFlags() {
        val cpu = item("cpu", "%").toBuilder().setShowUsage(true).setShowFrequency(true).build()
        val s = sample(0.0).toBuilder().setHasUsage(true).setHasFrequency(false).build()
        assertEquals("0.0% · — MHz", Metrics.value(cpu, s, config, now))
    }
}
