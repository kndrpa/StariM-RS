package io.stari.monitor.next.diagnostics

import org.json.JSONArray
import org.json.JSONObject
import io.stari.monitor.next.ui.Metrics
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal fun samplingLabel(operation: String) = when (operation) {
    "basic" -> "内存与网络"
    "hardware" -> "处理器、温度与电池"
    "fps" -> "帧率采样线程"
    "enable" -> "开启图层统计"
    "list" -> "查找图层"
    "latency" -> "读取单图层"
    "timestats" -> "导出多图层统计"
    else -> operation
}

internal object TimelineExport {
    const val COMPLETE = "=== Timeline complete ==="
    private val time = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss")

    data class Entry(val value: JSONObject) {
        val wall get() = value.optLong("wall_ms")
        val boot get() = value.optLong("boot_ms")
        val kind get() = value.optString("kind")
        val data get() = value.getJSONObject("data")
    }

    data class Line(val text: String, val wall: Long, val boot: Long)

    fun recordingReport(summary: JSONObject) = buildString {
        appendLine()
        val stop = summary.optString("stop").takeUnless { summary.isNull("stop") || it.isBlank() }
            ?.let { " · 结束原因 $it" }.orEmpty()
        val started = format(summary.getLong("started_wall_ms"))
        val seconds = summary.getLong("seconds")
        appendLine("详细记录 · $started · $seconds 秒$stop")
        val content = summary.getString("content")
        if (content == "CAPTURE_PASSIVE") appendLine("日常性能 · 只记录现有采集")
        summary.optJSONObject("costs")?.let { costs ->
            for (key in costs.keys().asSequence().sorted()) {
                val row = costs.getJSONObject(key)
                val count = row.getLong("count")
                val average = row.getLong("total_us") / count
                appendLine("${samplingLabel(key)} · $count 次 · 平均 $average µs · 峰值 ${row.getLong("max_us")} µs · 失败 ${row.getLong("failures")} 次")
            }
        }
        if (content != "CAPTURE_FPS_ONLY") {
            val count = summary.getInt("hardware_count")
            val metrics = summary.getJSONArray("metrics")
            appendLine("采集快照 $count 条 · 有效项目 ${metricNames(List(metrics.length()) { metrics.getString(it) })}")
        }
        if (content != "CAPTURE_HARDWARE_ONLY" && content != "CAPTURE_PASSIVE") {
            val count = summary.getInt("fps_count")
            val sources = summary.getJSONObject("sources")
            val keys = sources.keys().asSequence().sorted().toList()
            appendLine("帧率对照 $count 条 · 监视条有效 ${keys.sumOf { sources.getInt(it) }} 条")
            if (keys.isNotEmpty()) appendLine(keys.joinToString(" · ") {
                "${it.ifBlank { "未知" }} ${sources.getInt(it)} 条"
            })
            summary.getJSONArray("scenes").objects().forEach { scene ->
                val from = scene.getLong("from")
                val to = scene.getLong("to")
                val label = scene.getString("label")
                val points = scene.getInt("count")
                appendLine("  $from–$to 秒 · $label · $points 条")
            }
            val omitted = summary.getInt("omitted_scenes")
            if (omitted > 0) appendLine("另有 $omitted 段前台切换，见 recording.jsonl")
        }
        val nearIncident = summary.getInt("near_incident")
        if (nearIncident > 0) appendLine("问题标记前 60 秒至后 30 秒内有 $nearIncident 条详细记录")
    }

    fun parse(line: String): Entry? {
        if (!line.startsWith('{')) return null
        return runCatching { JSONObject(line) }.getOrNull()
            ?.takeIf { it.optLong("wall_ms") > 0 && it.optJSONObject("data") != null }?.let(::Entry)
    }

    fun index(line: String, since: Long): Line? = parse(line)?.takeIf { it.wall >= since }
        ?.let { Line(line, it.wall, it.boot) }

    fun summary(entries: List<Line>, incidentAt: Long, incidentDescription: String): String = buildString {
        appendLine("故障时间线 · 共 ${entries.size} 条")
        val aroundMarker = entries.filter { incidentAt > 0 && it.wall in incidentAt - 60_000..incidentAt + 30_000 }
        val selected = if (aroundMarker.isNotEmpty()) aroundMarker else entries
        if (incidentAt > 0) {
            appendLine("标记问题 · ${format(incidentAt)}" +
                if (aroundMarker.isNotEmpty()) " · 以下为标记前 60 秒至后 30 秒" else " · 该时段暂无记录，以下为最近事件")
            if (incidentDescription.isNotBlank()) appendLine("问题描述 · $incidentDescription")
        }
        for (line in selected.takeLast(65)) {
            val entry = parse(line.text) ?: continue
            val data = entry.data
            val detail = when (entry.kind) {
                "incident" -> data.optString("message").takeIf(String::isNotBlank)
                    ?.let { "标记问题 · $it" } ?: "标记问题"
                "app_event" -> "${data.optString("phase")} · ${data.optString("message")}"
                "peer_connected" -> "${data.optString("component")} 已连接后端 · 配置 #${data.optLong("revision")}"
                "peer_disconnected" -> "${data.optString("component")} 已断开后端"
                "settings_saved" -> "设置已保存 · ${data.optString("operation")} · 配置 #${data.optLong("revision")}"
                "display" -> {
                    val display = data.optJSONObject("display")
                    "SystemUI · ${data.optString("mode")} · ${data.optString("reason")}" +
                        " · ${if (data.optBoolean("attached")) "已挂载" else "未挂载"}" +
                        (display?.let {
                            " · 配置 #${it.optLong("revision")} · 充电=${it.optBoolean("charging")}" +
                                " · 应显示 ${names(it.optJSONArray("expected_items"))}" +
                                " · 已显示 ${names(it.optJSONArray("displayed_items"))}"
                        } ?: "")
                }
                "reading_changed" -> "${Metrics.name(data.optString("metric"))} · ${data.optString("quality")} · ${data.optString("source")}" +
                    data.optString("detail").takeIf { it.isNotEmpty() }?.let { " · $it" }.orEmpty()
                "readings" -> {
                    val values = data.optJSONArray("readings").objects().joinToString("，") {
                        val quality = it.optString("effective_quality")
                        "${it.optString("metric")}=${if (quality == "VALID") it.optString("value") + it.optString("unit") else quality}"
                    }
                    val fps = data.optJSONObject("displayed_fps")?.let {
                        " · 显示 FPS=${it.optString("value")} (${it.optString("quality")} · ${it.optString("source")})"
                    }.orEmpty()
                    "采样 · $values$fps"
                }
                "recording_started" -> "开始详细记录"
                "recording_stopped" -> "结束详细记录 · ${data.optString("reason")}"
                else -> entry.kind
            }
            appendLine("${format(entry.wall)} · $detail")
        }
    }

    private fun JSONArray?.objects() = (0 until (this?.length() ?: 0)).mapNotNull { this?.optJSONObject(it) }
    private fun names(items: JSONArray?) = (0 until (items?.length() ?: 0))
        .joinToString("、") { items?.optString(it).orEmpty() }.ifEmpty { "无" }
    private fun format(wall: Long) = time.format(Instant.ofEpochMilli(wall).atZone(ZoneId.systemDefault()))

}
