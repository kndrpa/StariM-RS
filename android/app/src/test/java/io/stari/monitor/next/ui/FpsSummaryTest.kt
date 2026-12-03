package io.stari.monitor.next.ui

import io.stari.monitor.next.protocol.Monitor
import org.junit.Assert.assertEquals
import org.junit.Test

class FpsSummaryTest {
    @Test
    fun groupsByAppAndSourceAndCountsEachValidSampleOnce() {
        val summary = summarizeFps(listOf(
            point("game", "task", 1, 30.0),
            point("game", "task", 1, 30.0),
            point("game", "task", 2, 60.0),
            point("game", "task", 3, 120.0, Monitor.Quality.STALE),
            point("game", "timestats", 2, 0.0),
            point("launcher", "task", 2, 90.0),
        ))
        assertEquals(listOf(
            FpsSummary("game", "系统任务", 45.0, 60.0),
            FpsSummary("game", "应用图层", 0.0, 0.0),
            FpsSummary("launcher", "系统任务", 90.0, 90.0),
        ), summary)
    }

    @Test
    fun separatesMeasuredPanelRateFromDisplayModeFallback() {
        val summary = summarizeFps(listOf(
            point("game", "panel_systemui", 1, 40.0, source = "panel:systemui.node"),
            point("game", "panel_systemui", 2, 60.0, source = "panel:systemui.node"),
            point("game", "panel_systemui", 3, 120.0, source = "panel:framework.mode"),
            point("game", "panel_systemui", 4, 90.0, source = "panel:framework.mode"),
            point("game", "panel_root", 5, 48.0, source = "panel:/sys/panel/dynamic_fps"),
        ))
        assertEquals(listOf(
            FpsSummary("game", "面板实测刷新率（SystemUI）", 50.0, 60.0),
            FpsSummary("game", "显示模式刷新率", 105.0, 120.0),
            FpsSummary("game", "面板实测刷新率（Root）", 48.0, 48.0),
        ), summary)
    }

    @Test
    fun keepsPanelReadingsWithoutForegroundApp() {
        val summary = summarizeFps(listOf(
            point("", "panel_root", 1, 60.0, source = "panel:/sys/panel/dynamic_fps"),
            point("", "task", 1, 45.0),
        ))
        assertEquals(listOf(FpsSummary("无前台应用", "面板实测刷新率（Root）", 60.0, 60.0)), summary)
    }

    @Test
    fun separatesLayerTimestampsFromTimeStats() {
        val summary = summarizeFps(listOf(
            point("game", "timestats", 1, 30.0, source = "surfaceflinger.latency"),
            point("game", "timestats", 1, 60.0, source = "surfaceflinger.timestats"),
        ))
        assertEquals(listOf(
            FpsSummary("game", "应用图层（呈现时间戳）", 30.0, 30.0),
            FpsSummary("game", "应用图层（TimeStats）", 60.0, 60.0),
        ), summary)
    }

    private fun point(app: String, mode: String, time: Long, fps: Double,
        quality: Monitor.Quality = Monitor.Quality.VALID, source: String = mode): Monitor.FpsCapturePoint =
        Monitor.FpsCapturePoint.newBuilder()
            .setForeground(Monitor.ForegroundTask.newBuilder().setPackageName(app))
            .addCandidates(Monitor.FpsCandidate.newBuilder().setMode(mode).setSample(
                Monitor.Sample.newBuilder().setQuality(quality).setSource(source)
                    .setBoottimeMs(time).setValue(fps),
            )).build()
}
