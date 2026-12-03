package io.stari.monitor.next.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.stari.monitor.next.protocol.Monitor
import kotlinx.coroutines.CancellationException

internal data class FpsSummary(val app: String, val source: String, val average: Double, val peak: Double)

internal fun summarizeFps(points: List<Monitor.FpsCapturePoint>): List<FpsSummary> {
    val groups = linkedMapOf<Pair<String, String>, MutableMap<Long, Double>>()
    for (point in points) {
        val packageName = point.foreground.packageName
        // Diagnostic sources keep recording even when the monitor's FPS item is off.
        for (candidate in point.candidatesList) {
            val sample = candidate.sample
            if (sample.quality != Monitor.Quality.VALID || sample.source.isBlank() ||
                !sample.value.isFinite() || sample.value < 0
            ) continue
            val app = if (packageName.isNotBlank()) packageName else when (candidate.mode) {
                "panel_root", "panel_systemui" -> "无前台应用"
                else -> continue
            }
            val source = when {
                sample.source == "panel:framework.mode" -> "显示模式刷新率"
                sample.source == "surfaceflinger.latency" -> "应用图层（呈现时间戳）"
                sample.source == "surfaceflinger.timestats" -> "应用图层（TimeStats）"
                candidate.mode == "task" -> "系统任务"
                candidate.mode == "timestats" -> "应用图层"
                candidate.mode == "fpsgo" -> "联发科 FPSGO"
                candidate.mode == "panel_root" -> "面板实测刷新率（Root）"
                candidate.mode == "panel_systemui" -> "面板实测刷新率（SystemUI）"
                else -> sample.source
            }
            groups.getOrPut(app to source, ::linkedMapOf).putIfAbsent(sample.boottimeMs, sample.value)
        }
    }
    return groups.map { (key, samples) ->
        val values = samples.values
        FpsSummary(key.first, key.second, values.average(), values.max())
    }
}

@Composable
internal fun FpsSummaryDialog(load: suspend () -> List<FpsSummary>, onDismiss: () -> Unit) {
    val result by produceState<Result<List<FpsSummary>>?>(null) {
        value = try {
            Result.success(load())
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Result.failure(error)
        }
    }
    var average by rememberSaveable { mutableStateOf(true) }
    var peak by rememberSaveable { mutableStateOf(true) }
    WindowDialog(show = true, title = "帧率记录摘要", dismissText = "关闭", onDismissRequest = onDismiss) {
        val summaries = result?.getOrNull()
        when {
            result == null -> Hint("正在读取记录…")
            summaries == null -> Hint("读取失败，请关闭后重试。")
            summaries.isEmpty() -> Hint("没有可统计的帧率记录。")
            else -> Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState())) {
                SwitchPreference("平均 FPS", checked = average) { average = it }
                SwitchPreference("峰值 FPS", checked = peak) { peak = it }
                if (average || peak) for (summary in summaries) {
                    Hint("${summary.app} · ${summary.source}")
                    Hint(listOfNotNull(
                        if (average) "平均 ${MetricFormat.number(summary.average, 1)} FPS" else null,
                        if (peak) "峰值 ${MetricFormat.number(summary.peak, 1)} FPS" else null,
                    ).joinToString(" · "))
                }
            }
        }
    }
}
