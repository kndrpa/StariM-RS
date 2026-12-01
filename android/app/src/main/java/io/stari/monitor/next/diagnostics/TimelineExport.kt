package io.stari.monitor.next.diagnostics

import org.json.JSONArray
import org.json.JSONObject
import io.stari.monitor.next.ui.Metrics
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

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

    class RecordingSummary(first: Entry) {
        private val startedWall = first.wall
        private val content = first.data.optString("content")
        private val startBoot = first.data.optLong("started_ms").takeIf { it > 0 } ?: first.boot
        private val availableMetrics = sortedSetOf<String>()
        private val sources = sortedMapOf<String, Int>()
        private val scenes = mutableListOf<Scene>()
        private var omittedScenes = 0
        private var previousScene: Pair<Long, String>? = null
        private var hardwareCount = 0
        private var fpsCount = 0
        private var stopReason: String? = null
        private var endBoot = startBoot
        val stopped get() = stopReason != null

        private data class Scene(val label: String, var from: Long, var to: Long, var points: Int = 1)

        fun include(entry: Entry) {
            endBoot = maxOf(endBoot, entry.boot)
            val data = entry.data
            when (entry.kind) {
                "recording_stopped" -> stopReason = data.optString("reason")
                "readings" -> {
                    hardwareCount++
                    data.optJSONArray("readings").objects().forEach { reading ->
                        if (reading.optString("effective_quality") == "VALID") {
                            reading.optString("metric").takeIf(String::isNotBlank)?.let(availableMetrics::add)
                        }
                    }
                }
                "fps_comparison" -> {
                    fpsCount++
                    val task = data.optJSONObject("foreground")
                    val label = task?.optString("activity").orEmpty().ifBlank {
                        task?.optString("package").orEmpty()
                    }.ifBlank { "前台任务未知" } + (task?.optLong("task")?.takeIf { it > 0 }
                        ?.let { " #$it" }).orEmpty()
                    val key = data.optLong("foreground_generation") to label
                    val stamp = data.optLong("sample_boot_ms").takeIf { it > 0 } ?: entry.boot
                    if (key != previousScene) {
                        previousScene = key
                        if (scenes.size < 24) scenes += Scene(label, stamp, stamp)
                        else omittedScenes++
                    } else if (omittedScenes == 0) {
                        scenes.last().apply { to = stamp; points++ }
                    }
                    val displayed = data.optJSONObject("displayed")
                    if (displayed?.optString("quality") == "VALID") {
                        val raw = displayed.optString("source")
                        val source = if (raw.startsWith("panel:")) raw else raw.substringBefore(':')
                        sources.merge(source.ifBlank { "未知" }, 1, Int::plus)
                    }
                }
            }
        }

        fun report() = buildString {
            appendLine()
            val stop = stopReason?.takeIf(String::isNotBlank)?.let { " · 结束原因 $it" }.orEmpty()
            appendLine("详细记录 · ${format(startedWall)} · ${seconds(endBoot)} 秒$stop")
            if (content != "CAPTURE_FPS_ONLY") {
                appendLine("硬件快照 $hardwareCount 条 · 有效项目 ${metricNames(availableMetrics.toList())}")
            }
            if (content != "CAPTURE_HARDWARE_ONLY") {
                appendLine("帧率对照 $fpsCount 条 · 监视条有效 ${sources.values.sum()} 条")
                if (sources.isNotEmpty()) appendLine(sources.entries.joinToString(" · ") { "${it.key} ${it.value} 条" })
                for (scene in scenes) {
                    appendLine("  ${seconds(scene.from)}–${seconds(scene.to)} 秒 · ${scene.label} · ${scene.points} 条")
                }
                if (omittedScenes > 0) appendLine("另有 $omittedScenes 段前台切换，见 recording.jsonl")
            }
        }

        private fun seconds(at: Long): Long = (at - startBoot).coerceAtLeast(0) / 1000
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
