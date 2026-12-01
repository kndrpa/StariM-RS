package io.stari.monitor.next.systemui

import android.hardware.display.DisplayManager
import android.os.SystemClock
import android.view.Display
import io.stari.monitor.next.protocol.Monitor
import java.io.FileReader
import java.io.IOException

/** Reads the measured panel rate, or the active display mode if the device exposes no node. */
internal class ScreenFpsProbe(private val displays: DisplayManager?) {
    private val buffer = CharArray(160)
    private var panelPath: String? = null
    private var nextPanelProbe = 0L
    private var panelDetail = "暂无可用面板节点"
    private var panelEvidence: Monitor.FpsEvidence? = null
    fun inspect(interactive: Boolean, displayId: Int, capture: Boolean, rootHasPanel: Boolean): Monitor.Sample {
        if (!interactive) {
            stop()
            return sample(Monitor.Quality.UNAVAILABLE, "熄屏，暂停读取屏幕节奏")
        }
        if (displayId != Display.DEFAULT_DISPLAY) {
            stop()
            return sample(Monitor.Quality.UNAVAILABLE, "当前屏幕没有独立的面板节奏探测")
        }

        readPanel(displayId, capture)?.let { return it }

        if (rootHasPanel) {
            return sample(Monitor.Quality.UNAVAILABLE, "已使用 Root 读取的面板数据", evidence = panelEvidence)
        }
        val now = SystemClock.elapsedRealtime()
        val mode = displays?.getDisplay(displayId)?.mode
        val rate = mode?.refreshRate?.toDouble() ?: 0.0
        val evidence = if (capture) Monitor.FpsEvidence.newBuilder()
            .setWindowStartBoottimeMs(now).setWindowEndBoottimeMs(now)
            .setObservedId("display=$displayId mode=${mode?.modeId}")
            .also { builder ->
                panelEvidence?.let { builder.setRaw(it.observedId + " · " + it.raw) }
            }.build()
        else null
        return if (rate > 0.0 && rate < MAX_FPS) {
            sample(Monitor.Quality.VALID, "Android 当前显示模式刷新率，$panelDetail", rate, stamp = now, evidence = evidence)
        } else {
            sample(Monitor.Quality.UNAVAILABLE, "未取得当前显示模式刷新率，$panelDetail", stamp = now, evidence = evidence)
        }
    }

    fun stop() {
        panelPath = null
        nextPanelProbe = 0
        panelDetail = "暂无可用面板节点"
        panelEvidence = null
    }

    private fun readPanel(displayId: Int, capture: Boolean): Monitor.Sample? {
        val preferred = panelPath
        if (preferred != null) {
            readPanelNode(preferred, displayId, capture)?.let { return it }
            panelPath = null
            nextPanelProbe = 0
        }
        val now = SystemClock.elapsedRealtime()
        if (now < nextPanelProbe) return null
        nextPanelProbe = now + 5_000
        if (preferred == null) {
            panelDetail = "尝试 " + PANEL_PATHS.size + " 个面板节点，暂无有效读数"
            panelEvidence = null
        }
        for (path in PANEL_PATHS) {
            if (path == preferred) continue
            readPanelNode(path, displayId, capture)?.let {
                panelPath = path
                return it
            }
        }
        return null
    }

    private fun readPanelNode(path: String, displayId: Int, capture: Boolean): Monitor.Sample? {
        val start = SystemClock.elapsedRealtime()
        val line = try {
            FileReader(path).use { node ->
                val size = node.read(buffer)
                if (size <= 0) return null
                String(buffer, 0, size).lineSequence().first().trim()
            }
        } catch (_: IOException) {
            return null
        } catch (_: SecurityException) {
            return null
        }
        val end = SystemClock.elapsedRealtime()
        val rate = parsePanelRate(line)
        val evidence = if (capture) Monitor.FpsEvidence.newBuilder()
            .setWindowStartBoottimeMs(start).setWindowEndBoottimeMs(end)
            .setObservedId("display=$displayId $path").setRaw(line).build()
        else null
        if (rate == null || rate == 0.0) {
            panelDetail = if (rate == 0.0) "面板节点读到 0" else "面板节点格式未识别"
            panelEvidence = evidence
            return null
        }
        return sample(Monitor.Quality.VALID, path, rate, PANEL_SOURCE, end, evidence)
    }

    companion object {
        private const val MAX_FPS = 1000.0
        private const val PANEL_SOURCE = "panel:systemui.node"
        private const val DISPLAY_MODE_SOURCE = "panel:framework.mode"
        private val PANEL_PATHS = listOf(
            "/sys/class/drm/sde-crtc-0/measured_fps",
            "/sys/class/graphics/fb0/measured_fps",
            "/sys/class/drm/res_info_fps",
            "/sys/devices/platform/soc/ae00000.qcom,mdss_mdp/drm/card0/card0-DSI-1/measured_fps",
        )
        private val decimal = Regex("""[0-9]+(?:\.[0-9]+)?""")
        private val fpsField = Regex("""\bfps\s*[:=]\s*([0-9]+(?:\.[0-9]+)?)(?![0-9A-Za-z_.+-])""", RegexOption.IGNORE_CASE)

        internal fun isRootPanelReading(sample: Monitor.Sample): Boolean =
            sample.quality == Monitor.Quality.VALID && sample.value > 0 && sample.source.startsWith("panel:/")

        internal fun parsePanelRate(line: String): Double? {
            val value = line.trim()
            val token = fpsField.find(value)?.groupValues?.get(1) ?: value.takeIf(decimal::matches)
            return token?.toDoubleOrNull()?.takeIf { it >= 0.0 && it < MAX_FPS }
        }

        private fun sample(
            quality: Monitor.Quality,
            detail: String,
            rate: Double = 0.0,
            source: String = DISPLAY_MODE_SOURCE,
            stamp: Long = SystemClock.elapsedRealtime(),
            evidence: Monitor.FpsEvidence? = null,
        ): Monitor.Sample = Monitor.Sample.newBuilder()
            .setMetricId("fps").setUnit("fps").setSource(source).setQuality(quality).setValue(rate)
            .setDetail(detail).setBoottimeMs(stamp)
            .also { if (evidence != null) it.setFpsEvidence(evidence) }
            .build()
    }
}
