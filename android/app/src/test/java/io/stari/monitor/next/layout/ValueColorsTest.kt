package io.stari.monitor.next.layout

import io.stari.monitor.next.protocol.Monitor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class ValueColorsTest {
    @Test
    fun touchingRangesUseOneColorForTheBoundaryAndHandleZero() {
        val low = Monitor.ValueColorRule.newBuilder().setMaximum(10.0).setColor(1).build()
        val higher = Monitor.ValueColorRule.newBuilder().setMinimum(10.0).setExcludeMinimum(true)
            .setMaximum(20.0).setColor(2).setDarkColor(3).build()
        val item = Monitor.Item.newBuilder().setId("battery_level").setValueColorsEnabled(true)
            .addValueColorRules(low).addValueColorRules(higher).build()
        val sample = Monitor.Sample.newBuilder()
        assertFalse(ValueColors.overlaps(low, higher))
        assertEquals(1, ValueColors.tint(item, sample.build(), false))
        assertEquals(1, ValueColors.tint(item, sample.setValue(10.0).build(), true))
        assertEquals(3, ValueColors.tint(item, sample.setValue(10.1).build(), true))
        assertNull(ValueColors.tint(item, sample.setValue(20.1).build(), false))
    }

    @Test
    fun powerRulesUseMagnitudeAndOnlyMatchKnownDirections() {
        val rule = Monitor.ValueColorRule.newBuilder().setMinimum(8.0).setColor(1)
            .setDirection(Monitor.PowerDirection.DISCHARGING).build()
        val item = Monitor.Item.newBuilder().setId("battery_power").setValueColorsEnabled(true)
            .addValueColorRules(rule).build()
        val sample = Monitor.Sample.newBuilder().setValue(-8.0)
        assertNull(ValueColors.tint(item, sample.build(), false))
        assertNull(ValueColors.tint(item, sample.setBatteryCharging(true).build(), false))
        assertEquals(1, ValueColors.tint(item, sample.setBatteryCharging(false).build(), false))
    }
}
