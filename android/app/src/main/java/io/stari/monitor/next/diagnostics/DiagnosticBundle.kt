package io.stari.monitor.next.diagnostics

import android.app.ActivityManager
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.view.Display
import androidx.core.content.FileProvider
import io.stari.monitor.next.BuildConfig
import io.stari.monitor.next.data.ConnectionStatus
import io.stari.monitor.next.data.MonitorState
import io.stari.monitor.next.protocol.Monitor
import io.stari.monitor.next.root.IRootBackend
import io.stari.monitor.next.root.RootBackendManager
import io.stari.monitor.next.root.SystemUiIdentity
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.BufferedWriter
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.zip.ZipOutputStream

object DiagnosticBundle {
    private const val AUTHORITY = "${BuildConfig.APPLICATION_ID}.diagnostics"
    const val ROOT_COMPLETE = "=== Root collection complete ==="

    /** Call on IO. Evidence is a snapshot, not a new telemetry subscription. */
    fun create(context: Context, state: MonitorState, connection: ConnectionStatus,
        previewEnabled: Boolean = false, refreshFailure: String? = null,
        fpsCapture: Monitor.FpsCapture? = null, captureFailure: String? = null,
        incidentAt: Long = 0, incidentDescription: String = "", moduleStatus: String? = null): File {
        check(android.os.Looper.myLooper() != android.os.Looper.getMainLooper())
        DiagnosticLog.event("diagnostic", "collection started connected=${connection.connected}")
        val captured = Instant.now()
        return writeArchive(context, captured) { archive ->
            collectBundle(context, state, connection, previewEnabled, refreshFailure, fpsCapture,
                captureFailure, incidentAt, incidentDescription, moduleStatus, captured, archive)
        }
    }

    private fun collectBundle(context: Context, state: MonitorState, connection: ConnectionStatus,
        previewEnabled: Boolean, refreshFailure: String?, fpsCapture: Monitor.FpsCapture?,
        captureFailure: String?, incidentAt: Long, incidentDescription: String, moduleStatus: String?, captured: Instant,
        archive: DiagnosticArchive): Int {
        val uptime = SystemClock.elapsedRealtime()
        val diagnostics = DiagnosticSnapshot(state, connection, uptime, previewEnabled)
        val collectedAt = mutableMapOf<String, Instant>()
        val collectionStatus = mutableMapOf<String, String>()
        val errors = mutableListOf<String>()
        if (refreshFailure != null) {
            errors += "state.json: 刷新失败，已保留最近快照 · $refreshFailure"
            collectionStatus["state.json"] = "partial"
        }
        fun collect(name: String, block: () -> String) {
            val value = try { block() } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                errors += "$name: $error"
                collectionStatus[name] = "failed"
                if (name.endsWith(".json")) JSONObject().put("error", error.toString()).toString(2)
                    else "UNAVAILABLE: $error\n"
            }
            archive.text(name, value)
        }
        fun finish(): Int {
            archive.manifest(captured, errors.size, collectionStatus, collectedAt)
            return errors.size
        }
        fun openRootPipe(request: (IRootBackend, ParcelFileDescriptor) -> Unit): ParcelFileDescriptor? {
            val backend = RootBackendManager.connectedForDiagnostics() ?: return null
            check(backend.rootUid() == 0 && backend.buildNumber() == BuildConfig.VERSION_CODE) { "Root 服务身份或版本不符" }
            val pair = ParcelFileDescriptor.createPipe()
            try { pair[1].use { request(backend, it) } }
            catch (error: Exception) {
                runCatching { pair[0].close() }
                throw error
            }
            return pair[0]
        }
        val capture = fpsCapture?.takeIf { it.startedBoottimeMs != 0L }
        var fpsSummary = ""
        fun markFpsFailure(issue: String, written: Boolean) {
            val name = FpsCaptureExport.FILE
            errors += "$name: $issue"
            collectionStatus[name] = if (written) "partial" else "failed"
            if (!written) collectedAt[name] = Instant.now()
        }
        if (capture != null && !capture.detailed) {
            val input = try {
                openRootPipe { backend, output -> backend.diagnosticFpsCapture(output, capture.startedBoottimeMs) }
                    ?: throw java.io.IOException("Root 服务未连接")
            } catch (error: Exception) {
                markFpsFailure(error.toString(), false)
                null
            }
            if (input != null) {
                val export = FpsCaptureExport.copy(input, archive)
                fpsSummary = export.summary
                if (!export.complete) markFpsFailure("帧率记录已切换或导出不完整", export.written)
            }
        }
        if (captureFailure != null) markFpsFailure(captureFailure, false)
        val oldest = captured.toEpochMilli() - AppTimeline.MAX_AGE_MS
        val appRecords = try { AppTimeline.lines() } catch (error: Exception) {
            errors += "timeline.jsonl: $error"
            emptyList()
        }
        fun visitRootTimeline(detailed: Boolean, consume: (String) -> Boolean) {
            val name = if (detailed) "recording.jsonl" else "timeline.jsonl"
            val input = try {
                val pipe = openRootPipe { backend, output -> backend.diagnosticTimeline(output, detailed, incidentAt) }
                if (pipe == null) {
                    if (!detailed) errors += "$name: Root 服务未连接，仅保留应用历史"
                    collectionStatus[name] = if (detailed) "unavailable" else "partial"
                    collectedAt[name] = Instant.now()
                    return
                }
                pipe
            } catch (error: Exception) {
                errors += "$name: $error"
                collectionStatus[name] = if (detailed) "failed" else "partial"
                collectedAt[name] = Instant.now()
                return
            }
            var footer = false
            var invalidLine = false
            val limit = if (detailed) null else 14_001_024
            val result = DiagnosticPipe.lines(input, limit, requireNewline = detailed) { line ->
                if (line.isNotBlank()) {
                    footer = line == TimelineExport.COMPLETE
                    if (!footer && !consume(line)) invalidLine = true
                }
            }
            if (!result.complete || !footer || invalidLine) {
                errors += "$name: Root 时间线读取不完整"
                collectionStatus[name] = "partial"
                collectedAt[name] = Instant.now()
            }
        }
        val timeline = buildList {
            appRecords.mapNotNullTo(this) { TimelineExport.index(it, oldest) }
            visitRootTimeline(false) { line ->
                val record = TimelineExport.parse(line) ?: return@visitRootTimeline false
                if (record.wall >= oldest) add(TimelineExport.Line(line, record.wall, record.boot))
                true
            }
        }.distinctBy { it.text }.sortedWith(compareBy({ it.wall }, { it.boot }))
        if (timeline.isNotEmpty()) archive.open("timeline.jsonl").bufferedWriter().use { writer ->
            for (line in timeline) {
                writer.write(line.text)
                writer.newLine()
            }
        }
        val currentRun = fpsCapture?.takeIf { it.detailed }
        val recording = writeRecording(archive, currentRun?.startedBoottimeMs) { consume ->
            visitRootTimeline(true, consume)
        }
        if (currentRun != null && !recording.written) {
            collectionStatus.putIfAbsent("recording.jsonl", "unavailable")
            collectedAt["recording.jsonl"] = Instant.now()
            errors += "recording.jsonl: 本轮详细记录尚未写入或无法读取"
        }
        if (recording.written && !recording.stopped) {
            collectionStatus.putIfAbsent("recording.jsonl",
                if (state.snapshot?.detailedCapture == true) "in_progress" else "interrupted")
        }
        val timelineSummary = TimelineExport.summary(timeline, incidentAt, incidentDescription)
        collect("environment.json") {
            JSONObject().apply {
                put("captured_at", captured.toString()); put("timezone", ZoneId.systemDefault().id)
                put("elapsed_realtime_ms", uptime); put("app_version", BuildConfig.VERSION_NAME)
                put("build", BuildConfig.VERSION_CODE); put("package", BuildConfig.APPLICATION_ID)
                put("uid", Process.myUid()); put("pid", Process.myPid())
                put("systemui_uid", SystemUiIdentity.resolve(context))
                put("manufacturer", Build.MANUFACTURER); put("brand", Build.BRAND)
                put("model", Build.MODEL); put("device", Build.DEVICE); put("product", Build.PRODUCT)
                put("soc_manufacturer", Build.SOC_MANUFACTURER); put("soc_model", Build.SOC_MODEL)
                put("hardware", Build.HARDWARE)
                put("android_release", Build.VERSION.RELEASE); put("sdk", Build.VERSION.SDK_INT)
                put("security_patch", Build.VERSION.SECURITY_PATCH); put("build_display", Build.DISPLAY)
                put("supported_abis", JSONArray(Build.SUPPORTED_ABIS.toList()))
                put("page_size", Os.sysconf(OsConstants._SC_PAGESIZE))
                put("root_previously_enabled", context.getSharedPreferences("root", 0).getBoolean("enabled", false))
                put("power_save", context.getSystemService(android.os.PowerManager::class.java).isPowerSaveMode)
                val metrics = context.resources.displayMetrics
                put("display", JSONObject().apply {
                    put("width_px", metrics.widthPixels); put("height_px", metrics.heightPixels)
                    put("density", metrics.density); put("font_scale", context.resources.configuration.fontScale)
                    val screen = context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
                    screen?.getMode()?.let { mode ->
                        put("mode_id", mode.getModeId())
                        put("mode_refresh_hz", mode.getRefreshRate().toDouble().takeIf(Double::isFinite) ?: JSONObject.NULL)
                    }
                })
            }.toString(2)
        }
        val sortedSamples = state.samples.toSortedMap().values
        collect("state.json") {
            JSONObject().apply {
                put("captured_at", captured.toString()); put("connected", connection.connected)
                put("connection_message", connection.message); put("connection_attempts", connection.attempts)
                put("app_preview_enabled", previewEnabled)
                put("refresh_error", refreshFailure ?: JSONObject.NULL)
                put("last_received_boottime_ms", state.receivedAt)
                put("last_received_age_ms", diagnostics.lastReceivedAge ?: JSONObject.NULL)
                put("sequence", state.sequence)
                put("session", state.snapshot?.sessionId ?: JSONObject.NULL)
                put("revision", state.snapshot?.revision ?: JSONObject.NULL)
                put("fps_mode", diagnostics.backend?.config?.fpsSource ?: JSONObject.NULL)
                put("host_fps_requested", diagnostics.backend?.hostFpsRequested ?: JSONObject.NULL)
                put("host_status", diagnostics.hostStatus.name)
                put("fps_capture_active", diagnostics.backend?.fpsCaptureActive ?: JSONObject.NULL)
                fpsCapture?.takeIf { it.startedBoottimeMs > 0 }?.let { capture ->
                    put("last_recording", JSONObject().put("detailed", capture.detailed)
                        .put("content", capture.content.name).put("started_ms", capture.startedBoottimeMs)
                        .put("deadline_ms", capture.deadlineBoottimeMs).put("stopped_ms", capture.stoppedBoottimeMs))
                }
                put("host", state.host?.let { host ->
                    JSONObject().put("attached", host.attached).put("mode", host.mode).put("version", host.version)
                        .put("detail", host.detail).put("boottime_ms", host.boottimeMs)
                        .put("age_ms", diagnostics.hostAge ?: JSONObject.NULL)
                        .put("fps", host.fps.takeIf { host.hasFps() }?.let { sampleJson(it, diagnostics.systemUiFps) } ?: JSONObject.NULL)
                        .put("foreground", diagnostics.foreground?.let { task ->
                            JSONObject().put("package", task.packageName).put("activity", task.activity)
                                .put("task_id", task.taskId).put("display_id", if (task.hasDisplayId()) task.displayId else JSONObject.NULL)
                                .put("boottime_ms", task.boottimeMs).put("age_ms", diagnostics.age(task.boottimeMs) ?: JSONObject.NULL)
                        } ?: JSONObject.NULL)
                        .put("display", diagnostics.display?.let { display ->
                            JSONObject().put("applied_revision", display.appliedRevision)
                                .put("charging", display.charging).put("interactive", display.interactive)
                                .put("landscape", display.landscape)
                                .put("expected_items", JSONArray(display.expectedItemsList))
                                .put("displayed_items", JSONArray(display.displayedItemsList))
                                .put("missing_items", JSONArray(diagnostics.displayMissingItems))
                                .put("displayed_fps", diagnostics.displayedFps.sample?.let {
                                    sampleJson(it, diagnostics.displayedFps)
                                } ?: JSONObject.NULL)
                        } ?: JSONObject.NULL)
                } ?: JSONObject.NULL)
                put("capabilities", JSONArray().apply {
                    diagnostics.backend?.capabilitiesList?.forEach {
                        put(JSONObject().put("metric", it.metricId).put("available", it.available)
                            .put("source", it.source).put("detail", it.detail))
                    }
                })
                put("samples", JSONArray().apply {
                    sortedSamples.forEach { sample ->
                        put(sampleJson(sample, diagnostics.reading(sample)))
                    }
                })
            }.toString(2)
        }
        state.snapshot?.let { snapshot ->
            val combined = snapshot.toBuilder().clearSamples().clearHostReport().addAllSamples(sortedSamples).apply {
                state.host?.let { setHostReport(it) }
                if (snapshot.config.itemsList.any { it.labelIcon.customArgb.isNotEmpty() }) {
                    setConfig(snapshot.config.toBuilder().apply {
                        for ((index, item) in snapshot.config.itemsList.withIndex()) {
                            if (item.labelIcon.customArgb.isNotEmpty()) {
                                setItems(index, item.toBuilder().setLabelIcon(item.labelIcon.toBuilder().clearCustomArgb()))
                            }
                        }
                    })
                }
            }.build()
            archive.bytes("protocol/state.pb", combined.toByteArray())
        }
        archive.text("events-app.txt", DiagnosticLog.snapshot())
        collect("process-exits.json") {
            JSONArray().apply {
                context.getSystemService(ActivityManager::class.java)
                    .getHistoricalProcessExitReasons(context.packageName, 0, 6).forEach { exit ->
                        put(JSONObject().apply {
                            put("timestamp", Instant.ofEpochMilli(exit.timestamp).toString())
                            put("process", exit.processName); put("pid", exit.pid); put("reason", exit.reason)
                            put("status", exit.status); put("description", exit.description)
                            put("importance", exit.importance); put("pss_kb", exit.pss); put("rss_kb", exit.rss)
                        })
                    }
            }.toString(2)
        }
        var rootLogcatStatus: String? = null
        collect("root.txt") {
            val backend = RootBackendManager.connectedForDiagnostics()
            if (backend == null) {
                errors += "root.txt: no connected Root Binder; root evidence not collected"
                collectionStatus["root.txt"] = "unavailable"
                "UNAVAILABLE: 没有已连接的 Root 服务；导出不会触发授权。\n连接状态：${connection.message}\n"
            } else {
                check(backend.rootUid() == 0) { "Root service identity mismatch" }
                val actualBuild = backend.buildNumber()
                check(actualBuild == BuildConfig.VERSION_CODE) {
                    "Root 服务版本不同（当前 $actualBuild，应用 ${BuildConfig.VERSION_CODE}），重启手机后可重新采集"
                }
                // App owns this pipe; no privileged socket options are required
                // on a descriptor created in the Root service's SELinux domain.
                val pair = ParcelFileDescriptor.createPipe()
                try {
                    backend.diagnostics(pair[1])
                    pair[1].close()
                    val result = readRoot(pair[0])
                    rootLogcatStatus = result.text.lineSequence()
                        .firstOrNull { it.startsWith("logcat_status=") }?.substringAfter('=')
                    when {
                        result.bytes == 0 -> {
                            errors += "root.txt: no diagnostic bytes received; see root.txt"
                            collectionStatus["root.txt"] = "failed"
                        }
                        !result.complete || !result.text.trimEnd().endsWith(ROOT_COMPLETE) -> {
                            errors += "root.txt: diagnostic stream incomplete; see root.txt"
                            collectionStatus["root.txt"] = "partial"
                        }
                        result.text.lineSequence().any {
                            it.startsWith("kernel_nodes_error ") || it == "kernel_nodes_status=incomplete"
                        } -> {
                            errors += "root.txt: kernel evidence incomplete; see root.txt"
                            collectionStatus["root.txt"] = "partial"
                        }
                        else -> {
                            collectionStatus["root.txt"] = "stream_complete"
                        }
                    }
                    result.text
                } finally { pair.forEach { runCatching { it.close() } } }
            }
        }
        val collectAppLogcat = rootLogcatStatus == null || rootLogcatStatus == "skipped"
        if (collectAppLogcat) {
            collect("logcat-app.txt") {
                val log = CommandCapture.moduleLogcatResult()
                if (!log.successful) {
                    errors += "logcat-app.txt: ${log.completion} · exit=${log.exitCode ?: "–"}"
                    collectionStatus["logcat-app.txt"] = if (log.stdout.text.isNotBlank()) "partial" else "failed"
                }
                log.renderLog()
            }
        } else if (rootLogcatStatus !in listOf("ok", "no_matches")) {
            errors += "root.txt: Logcat $rootLogcatStatus"
        }
        archive.text("collection-errors.txt", if (errors.isEmpty()) "No collection errors. Individual node/command failures are recorded in their sections.\n" else errors.joinToString("\n", postfix = "\n"))
        archive.text("report.txt", buildString {
            append(diagnostics.summary("${Build.MANUFACTURER} ${Build.MODEL} / Android ${Build.VERSION.RELEASE}", moduleStatus))
            append(fpsSummary)
            recording.summary?.let { append(TimelineExport.recordingReport(it)) }
            appendLine("导出时间：$captured (${ZoneId.systemDefault()})")
            if (errors.isNotEmpty()) appendLine("采集缺项：${errors.size} 项，见 collection-errors.txt")
            appendLine("快照：session=${state.snapshot?.sessionId ?: "none"} revision=${state.snapshot?.revision ?: "none"} sequence=${state.sequence}")
            appendLine("宿主：attached=${state.host?.attached ?: false} mode=${state.host?.mode ?: "unknown"} boottime_ms=${state.host?.boottimeMs ?: 0}")
            appendLine(state.host?.detail ?: "未收到 SystemUI 报告")
            appendLine()
            append(timelineSummary)
            appendLine("\n文件说明：")
            appendLine("environment.json：设备／Android／应用版本和进程信息。")
            appendLine("state.json：导出时已有的指标快照、完整数值、来源、时间和连接状态；断连时可能是旧值。")
            appendLine("protocol/state.pb：采样配置和宿主报告的协议快照，已去除自选标签图片。")
            appendLine("events-app.txt：本次 App 进程的最近 128 条事件与异常堆栈，无逐帧日志。")
            if (collectAppLogcat) {
                appendLine("logcat-app.txt：Root 端没有尝试采集 Logcat 时，由应用进程尝试采集。")
            }
            appendLine("root.txt：已有 Root 服务的初始化状态、SELinux 上下文、内核／GPU／CPU／电池节点原始输出及跨进程 StariNext 日志。")
            appendLine("process-exits.json：系统保留的本 App 最近退出／崩溃原因；不含其他应用退出记录。")
            appendLine("collection-errors.txt：收集缺项；节点不存在／权限失败／超时见对应文件，不等于模块整体失败。")
            appendLine("manifest.json：各文件采集状态、完成时间、字节数和校验值。")
            appendLine("timeline.jsonl：本机保存的近期状态变化与读数。")
            appendLine("recording.jsonl：若曾开启详细记录，包含最近一轮的读数和候选来源。")
            appendLine("\n采集是按下导出时的一次性操作；不增加遥测订阅，不更改配置，不自动上传。")
            appendLine("时间线最多保留 48 小时、16 MB。")
            appendLine("Root 节点最多读取 4KiB，日志最多 256KiB，Root 流最多 1MiB／15秒；截断或错误会标注。")
            appendLine("任务帧率和 FPSGO 节点可能包含正在运行的应用包名。")
        })
        return finish()
    }

    internal data class RecordingWrite(val written: Boolean, val summary: JSONObject?) {
        val stopped get() = summary != null && !summary.isNull("stop")
    }

    internal fun writeRecording(archive: DiagnosticArchive, expectedStart: Long?,
        visit: ((String) -> Boolean) -> Unit): RecordingWrite {
        var sawFirstRecord = false
        var writer: BufferedWriter? = null
        var summary: JSONObject? = null
        try {
            visit { line ->
                if (line.startsWith('@')) {
                    if (writer == null) return@visit true
                    summary = try { JSONObject(line.substring(1)) }
                    catch (_: org.json.JSONException) { return@visit false }
                    return@visit true
                }
                if (!sawFirstRecord) {
                    val entry = TimelineExport.parse(line) ?: return@visit false
                    sawFirstRecord = true
                    if (entry.kind == "recording_started" &&
                        (expectedStart == null || entry.data.optLong("started_ms") == expectedStart)) {
                        writer = archive.open("recording.jsonl").bufferedWriter()
                    }
                }
                val output = writer ?: return@visit true
                output.write(line)
                output.write('\n'.code)
                true
            }
        } finally {
            writer?.close()
        }
        return RecordingWrite(writer != null, summary)
    }

    private fun writeArchive(context: Context, captured: Instant,
        write: (DiagnosticArchive) -> Int): File {
        val folder = File(context.cacheDir, "diagnostics").apply { check(mkdirs() || isDirectory) }
        // Keep a small cache; unique names never overwrite an archive another app is reading.
        folder.listFiles()?.filter { it.extension == "zip" }?.sortedByDescending { it.lastModified() }?.drop(3)?.forEach { it.delete() }
        val stamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneId.systemDefault()).format(captured)
        val archive = File(folder, "stari-diagnostics-$stamp-${UUID.randomUUID().toString().take(8)}.zip")
        val missing = try {
            ZipOutputStream(archive.outputStream().buffered()).use { write(DiagnosticArchive(it)) }.also {
                if (Thread.currentThread().isInterrupted) throw CancellationException("Diagnostic export cancelled")
            }
        } catch (error: Exception) { archive.delete(); throw error }
        DiagnosticLog.event("diagnostic", "archive complete bytes=${archive.length()} missing=$missing")
        return archive
    }

    private fun sampleJson(sample: Monitor.Sample, reading: DiagnosticReading) = JSONObject().apply {
        put("metric", sample.metricId); put("quality", sample.quality.name)
        put("effective_quality", reading.quality?.name ?: JSONObject.NULL)
        put("value", sample.value.takeIf(Double::isFinite) ?: JSONObject.NULL)
        put("values", JSONArray().apply { sample.valuesList.forEach { put(it.takeIf(Double::isFinite) ?: JSONObject.NULL) } })
        put("minimum", sample.minimum.takeIf(Double::isFinite) ?: JSONObject.NULL)
        put("maximum", sample.maximum.takeIf(Double::isFinite) ?: JSONObject.NULL)
        put("has_usage", sample.hasUsage); put("has_frequency", sample.hasFrequency)
        put("unit", sample.unit); put("source", sample.source); put("detail", sample.detail)
        put("text", sample.text); put("boottime_ms", sample.boottimeMs)
        put("age_ms", reading.age ?: JSONObject.NULL)
        if (sample.hasFpsEvidence()) {
            val evidence = sample.getFpsEvidence()
            put("fps_evidence", JSONObject().put("start_ms", evidence.windowStartBoottimeMs)
                .put("end_ms", evidence.windowEndBoottimeMs).put("observed_id", evidence.observedId)
                .put("frames", if (evidence.hasFrameCount()) evidence.frameCount else JSONObject.NULL)
                .put("raw", evidence.raw))
        }
    }

    internal data class RootRead(val text: String, val bytes: Int, val complete: Boolean)

    internal fun readRoot(fd: ParcelFileDescriptor, timeoutMs: Long = 15_000): RootRead {
        val bytes = ByteArrayOutputStream()
        val result = DiagnosticPipe.read(fd, timeoutMs, 1024 * 1024) { chunk, count ->
            bytes.write(chunk, 0, count)
        }
        val text = if (result.bytes == 0L) "未收到 Root 诊断输出。" else bytes.toString(Charsets.UTF_8.name())
        return RootRead(if (result.complete) text else "$text\n${result.issue}", result.bytes.toInt(), result.complete)
    }

    fun shareIntent(context: Context, archive: File): Intent {
        val uri = FileProvider.getUriForFile(context, AUTHORITY, archive)
        return Intent(Intent.ACTION_SEND).setType("application/zip").putExtra(Intent.EXTRA_STREAM, uri).apply {
            clipData = ClipData.newRawUri("Stari diagnostic ZIP", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
