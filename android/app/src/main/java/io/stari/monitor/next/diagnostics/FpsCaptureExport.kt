package io.stari.monitor.next.diagnostics

import io.stari.monitor.next.protocol.Monitor
import io.stari.monitor.next.ui.MetricFormat
import org.json.JSONArray
import org.json.JSONObject
import java.io.Writer

internal object FpsCaptureExport {
    fun summary(capture: Monitor.FpsCapture): String = buildString {
        appendLine("帧率记录 ${capture.pointsCount} 条${if (capture.active) "，仍在记录" else ""}")
        if (capture.skippedPoints > 0) appendLine("有 ${capture.skippedPoints} 条样本因超出单条传输大小而跳过")
        val segments = mutableListOf<MutableList<Monitor.FpsCapturePoint>>()
        for (point in capture.pointsList) {
            val segment = segments.lastOrNull()
            if (segment == null || !sameTarget(segment.last(), point)) segments += mutableListOf(point)
            else segment += point
        }
        for (segment in segments) {
            val first = segment.first()
            val key = if (!first.hasForeground()) "前台任务未知" else first.foreground.let { task ->
                "${task.activity.ifBlank { task.packageName }} #${task.taskId}"
            }
            val from = elapsedSeconds(first.boottimeMs, capture.startedBoottimeMs)
            val to = elapsedSeconds(segment.last().boottimeMs, capture.startedBoottimeMs)
            appendLine("$key · ${from}–${to} 秒 · ${segment.size} 条记录")
            val readings = linkedMapOf<String, MutableList<Monitor.Sample>>()
            for (point in segment) {
                for (candidate in point.candidatesList) {
                    if (candidate.hasSample()) {
                        readings.getOrPut(candidateName(mode(candidate.mode))) { mutableListOf() } += candidate.sample
                    }
                }
                if (point.hasDisplayed()) {
                    val source = when (point.displayed.source.substringBefore(':')) {
                        "framework.task" -> "系统任务"
                        "surfaceflinger.timestats", "surfaceflinger.latency" -> "应用图层"
                        "mtk.fpsgo" -> "联发科 FPSGO"
                        "panel" -> "屏幕节奏"
                        else -> "来源未知"
                    }
                    readings.getOrPut("实际显示（$source）") { mutableListOf() } += point.displayed
                }
            }
            for ((label, samples) in readings) {
                val valid = samples.filter { it.quality == Monitor.Quality.VALID && it.value.isFinite() }
                val values = valid.distinctBy { it.boottimeMs to it.source }.map { it.value }.sorted()
                val rate = if (values.isEmpty()) "" else {
                    val middle = (values[values.lastIndex / 2] + values[values.size / 2]) / 2
                    " · 中位数 ${MetricFormat.number(middle, 2)} fps · ${values.size} 个不同样本"
                }
                appendLine("  $label · 有效 ${valid.size}/${segment.size}$rate")
            }
        }
    }

    private fun sameTarget(a: Monitor.FpsCapturePoint, b: Monitor.FpsCapturePoint): Boolean {
        if (a.foregroundGeneration != b.foregroundGeneration || a.hasForeground() != b.hasForeground()) return false
        val left = a.foreground
        val right = b.foreground
        return left.taskId == right.taskId && left.packageName == right.packageName &&
            left.activity == right.activity && left.hasDisplayId() == right.hasDisplayId() &&
            left.displayId == right.displayId && left.transitionGeneration == right.transitionGeneration
    }

    private fun elapsedSeconds(stamp: Long, start: Long): String =
        MetricFormat.number((stamp - start).coerceAtLeast(0) / 1000.0, 1)

    private fun candidateName(mode: String): String = when (mode) {
        "task" -> "系统任务"
        "timestats" -> "应用图层"
        "fpsgo" -> "联发科 FPSGO"
        "panel_root" -> "屏幕节奏（Root）"
        "panel_systemui" -> "屏幕节奏（SystemUI）"
        else -> "其他来源"
    }

    fun writeJson(capture: Monitor.FpsCapture, writer: Writer) {
        val header = JSONObject().apply {
            put("started_boottime_ms", capture.startedBoottimeMs)
            put("deadline_boottime_ms", capture.deadlineBoottimeMs)
            put("stopped_boottime_ms", capture.stoppedBoottimeMs)
            put("active", capture.active)
            put("skipped_points", capture.skippedPoints)
        }
        writer.write(header.toString().dropLast(1))
        writer.write(",\"points\":[")
        capture.pointsList.forEachIndexed { index, reading ->
            if (index > 0) writer.write(",")
            writer.write("\n")
            writer.write(point(reading).toString())
        }
        writer.write("\n]}\n")
    }

    private fun point(point: Monitor.FpsCapturePoint) = JSONObject().apply {
        put("boottime_ms", point.boottimeMs)
        put("mode", mode(point.mode))
        put("monitor_requested", point.monitorRequested)
        put("host_attached", point.hostAttached)
        put("host_mode", hostMode(point.hostMode))
        put("host_local_fps_requested", point.hostLocalFpsRequested)
        put("host_boottime_ms", point.hostBoottimeMs)
        if (point.foregroundGeneration != 0L) put("foreground_generation", point.foregroundGeneration)
        if (point.hasLandscape()) put("landscape", point.landscape)
        if (point.hasForeground()) put("foreground", JSONObject().apply {
            val task = point.foreground
            put("boottime_ms", task.boottimeMs)
            if (task.hasDisplayId()) put("display_id", task.displayId)
            put("task_id", task.taskId)
            if (task.transitionGeneration != 0L) put("transition_generation", task.transitionGeneration)
            put("package", task.packageName)
            put("activity", task.activity)
        })
        put("candidates", JSONArray().apply {
            point.candidatesList.forEach { candidate ->
                put(JSONObject().apply {
                    put("mode", mode(candidate.mode))
                    if (candidate.hasSample()) put("sample", sample(candidate.sample))
                })
            }
        })
        if (point.hasSelected()) put("selected", sample(point.selected))
        if (point.hasDisplayed()) put("displayed", sample(point.displayed))
        put("selection_reason", point.selectionReason)
    }

    private fun sample(sample: Monitor.Sample) = JSONObject().apply {
        put("boottime_ms", sample.boottimeMs)
        put("quality", sample.quality.name)
        put("source", sample.source)
        val numeric = sample.quality == Monitor.Quality.VALID || sample.quality == Monitor.Quality.STALE
        put("value", sample.value.takeIf { numeric && it.isFinite() } ?: JSONObject.NULL)
        put("detail", sample.detail)
        put("text", sample.text)
        if (sample.hasFpsEvidence()) put("evidence", JSONObject().apply {
            val evidence = sample.fpsEvidence
            put("window_start_boottime_ms", evidence.windowStartBoottimeMs)
            put("window_end_boottime_ms", evidence.windowEndBoottimeMs)
            if (evidence.hasFrameCount()) put("frame_count", evidence.frameCount)
            if (evidence.hasCounterBefore()) put("counter_before", evidence.counterBefore)
            if (evidence.hasCounterAfter()) put("counter_after", evidence.counterAfter)
            put("observed_id", evidence.observedId)
            put("raw", evidence.raw)
        })
    }

    fun mode(value: String): String = when (value) {
        "" -> "auto"
        "auto", "task", "timestats", "fpsgo", "panel", "panel_root", "panel_systemui" -> value
        else -> "unknown"
    }

    fun hostMode(value: String): String = when (value) {
        "status_bar", "overlay", "none" -> value
        else -> "unknown"
    }

}
