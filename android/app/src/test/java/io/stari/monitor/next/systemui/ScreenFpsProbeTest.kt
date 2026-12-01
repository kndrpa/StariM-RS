package io.stari.monitor.next.systemui

import io.stari.monitor.next.protocol.Monitor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenFpsProbeTest {
    @Test
    fun onlyRootPanelReadingsSuppressTheDisplayModeFallback() {
        val sample = Monitor.Sample.newBuilder().setQuality(Monitor.Quality.VALID).setValue(120.0)
        assertFalse(ScreenFpsProbe.isRootPanelReading(sample.setSource("panel:framework.mode").build()))
        assertFalse(ScreenFpsProbe.isRootPanelReading(sample.setSource("panel:systemui.node").build()))
        assertTrue(ScreenFpsProbe.isRootPanelReading(sample.setSource("panel:/sys/class/drm/measured_fps").build()))
        assertFalse(ScreenFpsProbe.isRootPanelReading(sample.setQuality(Monitor.Quality.STALE).build()))
    }

    @Test
    fun matchesNodeLayoutsWithoutCombiningUnrelatedCounters() {
        val examples = mapOf(
            "59.8" to 59.8,
            "fps: 59.8 duration:1000000 frame_count:60" to 59.8,
            "FPS=120" to 120.0,
            "fps:59.94, mode:2" to 59.94,
            "fps: 0.0 duration:1000000 frame_count:0" to 0.0,
        )
        examples.forEach { (line, rate) -> assertEquals(line, rate, ScreenFpsProbe.parsePanelRate(line)) }
        listOf(
            "screen2 duration:120",
            "target_fps: 120",
            "fps: -12",
            "fps: 60e1",
            "fps: 59.8.1",
            "fps: 120foo",
            "1000",
        ).forEach { line -> assertNull(line, ScreenFpsProbe.parsePanelRate(line)) }
    }
}
