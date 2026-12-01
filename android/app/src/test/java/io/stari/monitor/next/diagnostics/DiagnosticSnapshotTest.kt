package io.stari.monitor.next.diagnostics

import io.stari.monitor.next.BuildConfig
import io.stari.monitor.next.data.ConnectionStatus
import io.stari.monitor.next.data.MonitorState
import io.stari.monitor.next.protocol.Monitor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticSnapshotTest {
    private val now = 40_000L
    private val fps = Monitor.Sample.newBuilder().setMetricId("fps").setValue(0.0).setUnit("fps")
        .setQuality(Monitor.Quality.VALID).setBoottimeMs(now - 200).setSource("framework.task").build()

    @Test
    fun validZeroAndMissingSampleAreDistinct() {
        val report = snapshot()
        assertEquals("0.00 fps", report.fps.value)
        assertEquals(Monitor.Quality.VALID, report.fps.quality)
        assertEquals("暂无样本", report.reading(null).status)
        assertNull(report.reading(null).value)
    }

    @Test
    fun expiredOrDisconnectedValidSampleIsHistorical() {
        val report = snapshot()
        assertEquals(Monitor.Quality.STALE, report.reading(fps.toBuilder().setBoottimeMs(now - 3001).build()).quality)
        assertEquals(Monitor.Quality.STALE, snapshot(connected = false).fps.quality)
        val warming = report.reading(fps.toBuilder().setQuality(Monitor.Quality.WARMING_UP).build())
        assertEquals(Monitor.Quality.WARMING_UP, warming.quality)
        assertNull(warming.value)
    }

    @Test
    fun hostReportUsesItsTimestampAndAppVersion() {
        val host = Monitor.HostReport.newBuilder().setAttached(true).setFps(fps)
            .setVersion("${BuildConfig.VERSION_NAME}+${BuildConfig.VERSION_CODE}").setBoottimeMs(now - 100).build()
        assertEquals(HostStatus.ATTACHED, snapshot(host = host).hostStatus)
        assertEquals(HostStatus.STALE, snapshot(host = host.toBuilder().setBoottimeMs(now - 30_001).build()).hostStatus)
        val mismatch = snapshot(host = host.toBuilder().setVersion("old+1").build())
        assertEquals(HostStatus.VERSION_MISMATCH, mismatch.hostStatus)
        assertEquals(Monitor.Quality.STALE, mismatch.systemUiFps.quality)
    }

    @Test
    fun automaticSwitchAppearsOnlyForUnavailableManualAppSources() {
        val host = Monitor.HostReport.newBuilder().setAttached(true)
            .setVersion("${BuildConfig.VERSION_NAME}+${BuildConfig.VERSION_CODE}").setBoottimeMs(now).build()
        val unavailable = fps.toBuilder().setQuality(Monitor.Quality.UNAVAILABLE).build()
        fun snapshot(mode: String, sample: Monitor.Sample, preview: Boolean = false) = DiagnosticSnapshot(
            MonitorState(
                snapshot = Monitor.State.newBuilder().setHostFpsRequested(true)
                    .setConfig(Monitor.Configuration.newBuilder().setFpsSource(mode)).build(),
                samples = mapOf("fps" to sample), host = host,
            ), ConnectionStatus(connected = true), now, preview,
        )
        assertTrue(snapshot("task", unavailable).canUseAutomaticFps)
        assertTrue(snapshot("fpsgo", unavailable.toBuilder().clearSource().setDetail("No readable FPSGO source").build()).canUseAutomaticFps)
        assertFalse(snapshot("task", unavailable.toBuilder().clearSource().build()).canUseAutomaticFps)
        assertFalse(snapshot("task", unavailable.toBuilder().setBoottimeMs(now - 3001).build()).canUseAutomaticFps)
        assertFalse(snapshot("fpsgo", unavailable).canUseAutomaticFps)
        assertFalse(snapshot("task", fps).canUseAutomaticFps)
        assertFalse(snapshot("task", unavailable.toBuilder().setQuality(Monitor.Quality.WARMING_UP).build()).canUseAutomaticFps)
        assertFalse(snapshot("task", unavailable, preview = true).canUseAutomaticFps)
        assertFalse(snapshot("", unavailable).canUseAutomaticFps)
        assertFalse(snapshot("panel", unavailable).canUseAutomaticFps)
    }

    @Test
    fun captureSummaryCountsDistinctSamplesAndIncludesActivity() {
        val foreground = Monitor.ForegroundTask.newBuilder().setTaskId(7)
            .setPackageName("com.example.game").setActivity("com.example.game/.Main").build()
        fun point(stamp: Long, task: Monitor.ForegroundTask, sample: Monitor.Sample) =
            Monitor.FpsCapturePoint.newBuilder().setBoottimeMs(stamp).setForeground(task)
                .addCandidates(Monitor.FpsCandidate.newBuilder().setMode("task").setSample(sample)).build()
        val active = fps.toBuilder().setBoottimeMs(10_000).setValue(60.0).build()
        val paused = fps.toBuilder().setBoottimeMs(12_000).setValue(0.0).build()
        val capture = Monitor.FpsCapture.newBuilder().setStartedBoottimeMs(10_000)
            .addPoints(point(10_000, foreground, active))
            .addPoints(point(11_000, foreground, active))
            .addPoints(point(12_000, foreground, paused))
            .addPoints(point(13_000, foreground.toBuilder().setActivity("com.example.game/.Settings").build(),
                fps.toBuilder().setQuality(Monitor.Quality.WARMING_UP).build()))
            .build()
        val summary = FpsCaptureExport.summary(capture)
        assertTrue(summary.contains("有效 3/3 · 中位数 30.00 fps · 2 个不同样本"))
        assertTrue(summary.contains("有效 0/1"))
        assertTrue(summary.contains("com.example.game/.Settings"))
    }

    private fun snapshot(connected: Boolean = true, host: Monitor.HostReport? = null) = DiagnosticSnapshot(
        MonitorState(samples = mapOf("fps" to fps), host = host), ConnectionStatus(connected = connected), now, false,
    )
}
