package io.stari.monitor.next.diagnostics

import android.os.ParcelFileDescriptor
import io.stari.monitor.next.ui.MetricFormat
import org.json.JSONException
import org.json.JSONObject
import java.io.BufferedWriter

internal object FpsCaptureExport {
    private const val COMPLETE = "=== FPS capture complete ==="
    const val FILE = "fps-capture.json"

    data class Result(val written: Boolean, val complete: Boolean, val summary: String)

    fun copy(input: ParcelFileDescriptor, archive: DiagnosticArchive): Result {
        val summary = StringBuilder()
        var writer: BufferedWriter? = null
        var footer = false
        var closedArray = false
        var wrotePoint = false
        var valid = true
        val read = try {
            // Leave room for JSON escaping and field names around one exported frame.
            DiagnosticPipe.lines(input, null, maxLineBytes = 2 * 1024 * 1024, requireNewline = true) { line ->
                when {
                    footer -> valid = false
                    line == COMPLETE -> footer = true
                    line.startsWith('@') -> {
                        try { summary.append(render(JSONObject(line.substring(1)))) }
                        catch (_: JSONException) { valid = false }
                    }
                    line == "]}" -> closedArray = writer != null
                    closedArray -> valid = false
                    writer == null -> {
                        writer = archive.open(FILE).bufferedWriter().also { it.appendLine(line) }
                    }
                    else -> {
                        writer.appendLine(if (wrotePoint) line else line.removePrefix(","))
                        wrotePoint = true
                    }
                }
            }
        } finally {
            writer?.use { it.appendLine("]}") }
        }
        return Result(writer != null, read.complete && footer && closedArray && valid, summary.toString())
    }

    internal fun render(record: JSONObject): String = buildString {
        val count = record.getInt("count")
        val rows = record.optJSONArray("rows")
        if (rows == null) {
            val active = if (record.getBoolean("active")) "，仍在记录" else ""
            appendLine("帧率记录 $count 条$active")
            val skipped = record.getInt("skipped")
            if (skipped > 0) appendLine("有 $skipped 条样本因超出单条导出大小而跳过")
        } else {
            val key = record.optJSONObject("foreground")?.let { task ->
                val activity = task.getString("activity").ifBlank { task.getString("package") }
                val taskId = task.getLong("task")
                "$activity #$taskId"
            } ?: "前台任务未知"
            val from = MetricFormat.number(record.getLong("from_ms") / 1000.0, 1)
            val to = MetricFormat.number(record.getLong("to_ms") / 1000.0, 1)
            appendLine("$key · $from–$to 秒 · $count 条记录")
            for (index in 0 until rows.length()) {
                val row = rows.getJSONObject(index)
                val displayed = row.getBoolean("displayed")
                val source = when (row.getString("source")) {
                    "task" -> "系统任务"
                    "timestats" -> "应用图层"
                    "fpsgo" -> "联发科 FPSGO"
                    "panel_root" -> "屏幕节奏（Root）"
                    "panel_systemui" -> "屏幕节奏（SystemUI）"
                    "panel" -> "屏幕节奏"
                    else -> if (displayed) "来源未知" else "其他来源"
                }
                val label = if (displayed) "实际显示（$source）" else source
                val median = if (row.isNull("median")) "" else {
                    val value = MetricFormat.number(row.getDouble("median"), 2)
                    val distinct = row.getInt("distinct")
                    " · 中位数 $value fps · $distinct 个不同样本"
                }
                val valid = row.getInt("valid")
                appendLine("  $label · 有效 $valid/$count$median")
            }
        }
    }
}
