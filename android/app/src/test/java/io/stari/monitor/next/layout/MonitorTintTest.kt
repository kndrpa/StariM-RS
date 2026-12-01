package io.stari.monitor.next.layout

import io.stari.monitor.next.protocol.Monitor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MonitorTintTest {
    @Test fun lightAndDarkColorsResolveIndependently() {
        val config = Monitor.Configuration.newBuilder()
            .setTextColors(Monitor.MonitorTextColors.newBuilder().setLight(0).setDark(0xFFABCDEF.toInt()))
        assertEquals(0, config.build().customTextColor(dark = false))
        assertEquals(0xFFABCDEF.toInt(), config.build().customTextColor(dark = true))

        config.setTextColors(config.textColors.toBuilder().clearDark())
        assertNull(config.build().customTextColor(dark = true))
        assertEquals(0, config.build().customTextColor(dark = false))

        config.setTextColors(Monitor.MonitorTextColors.getDefaultInstance())
        assertNull(config.build().customTextColor(dark = false))
        assertNull(config.build().customTextColor(dark = true))
    }

    @Test fun defaultColorsFollowSystemInBothModes() {
        val config = Monitor.Configuration.getDefaultInstance()
        assertNull(config.customTextColor(dark = false))
        assertNull(config.customTextColor(dark = true))
    }
}
