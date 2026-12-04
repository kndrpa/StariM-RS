package io.stari.monitor.next.systemui

import io.stari.monitor.next.protocol.Monitor
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MonitorStripTest {
    @Test
    fun onlyDisplayFieldsInvalidateRendering() {
        val item = Monitor.Item.newBuilder()
        val sample = Monitor.Sample.newBuilder().setValue(43.0).setUnit("fps").setBoottimeMs(1)
            .setValidThroughBoottimeMs(3001).setHasFrequency(true).setMaximum(800.0).addValues(64.0)
            .build()
        val next = sample.toBuilder().setBoottimeMs(2).setValidThroughBoottimeMs(3002)
            .setSource("new source").setDetail("new evidence")
        assertTrue(sameStripReading(item.setId("fps").build(), sample, next.build()))
        assertFalse(sameStripReading(item.build(), sample, next.setValue(42.0).build()))
        val unchanged = sample.toBuilder()
        assertFalse(sameStripReading(item.setId("cpu").build(), sample, unchanged.setMaximum(900.0).build()))
        assertFalse(sameStripReading(item.setId("network").build(), sample, unchanged.setValues(0, 65.0).build()))
        assertFalse(sameStripReading(item.setId("battery_power").build(), sample, unchanged.setUnit("W").build()))
    }
}
