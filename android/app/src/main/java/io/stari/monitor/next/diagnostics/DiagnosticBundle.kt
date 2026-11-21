package io.stari.monitor.next.diagnostics

import android.app.ActivityManager
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import androidx.core.content.FileProvider
import io.stari.monitor.next.BuildConfig
import io.stari.monitor.next.data.ConnectionStatus
import io.stari.monitor.next.data.MonitorState
import io.stari.monitor.next.root.RootBackendManager
import io.stari.monitor.next.root.SystemUiIdentity
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

object DiagnosticBundle {
    private const val AUTHORITY = "${BuildConfig.APPLICATION_ID}.diagnostics"

    /** Call on IO. Evidence is a snapshot, not a new telemetry subscription. */
    fun create(context: Context, state: MonitorState, connection: ConnectionStatus): File {
        check(android.os.Looper.myLooper() != android.os.Looper.getMainLooper())
        DiagnosticLog.event("diagnostic", "collection started connected=${connection.connected}")
        val captured = Instant.now()
        val uptime = SystemClock.elapsedRealtime()
        val entries = linkedMapOf<String, ByteArray>()
        val errors = mutableListOf<String>()
        fun text(name: String, value: String) { entries[name] = value.toByteArray(Charsets.UTF_8) }
        fun collect(name: String, block: () -> String) {
            try { text(name, block()) }
            catch (error: Exception) {
                errors += "$name: $error"
                text(name, "UNAVAILABLE: $error\n")
            }
        }
        collect("environment.json") {
            JSONObject().apply {
                put("captured_at", captured.toString()); put("timezone", ZoneId.systemDefault().id)
                put("elapsed_realtime_ms", uptime); put("app_version", BuildConfig.VERSION_NAME)
                put("build", BuildConfig.VERSION_CODE); put("package", BuildConfig.APPLICATION_ID)
                put("uid", Process.myUid()); put("pid", Process.myPid())
                put("systemui_uid", SystemUiIdentity.resolve(context))
                put("manufacturer", Build.MANUFACTURER); put("brand", Build.BRAND)
                put("model", Build.MODEL); put("device", Build.DEVICE); put("product", Build.PRODUCT)
                put("android_release", Build.VERSION.RELEASE); put("sdk", Build.VERSION.SDK_INT)
                put("security_patch", Build.VERSION.SECURITY_PATCH); put("build_display", Build.DISPLAY)
                put("supported_abis", JSONArray(Build.SUPPORTED_ABIS.toList()))
                put("page_size", Os.sysconf(OsConstants._SC_PAGESIZE))
                put("root_previously_enabled", context.getSharedPreferences("root", 0).getBoolean("enabled", false))
                put("power_save", context.getSystemService(android.os.PowerManager::class.java).isPowerSaveMode)
                val metrics = context.resources.displayMetrics
                put("display", JSONObject().put("width_px", metrics.widthPixels).put("height_px", metrics.heightPixels)
                    .put("density", metrics.density).put("font_scale", context.resources.configuration.fontScale))
            }.toString(2)
        }
        collect("state.json") {
            JSONObject().apply {
                put("captured_at", captured.toString()); put("connected", connection.connected)
                put("connection_message", connection.message); put("connection_attempts", connection.attempts)
                put("last_received_boottime_ms", state.receivedAt)
                put("last_received_age_ms", if (state.receivedAt in 1..uptime) uptime - state.receivedAt else JSONObject.NULL)
                put("sequence", state.sequence)
                put("session", state.snapshot?.sessionId ?: JSONObject.NULL)
                put("revision", state.snapshot?.revision ?: JSONObject.NULL)
                put("notice", state.notice ?: JSONObject.NULL)
                put("samples", JSONArray().apply {
                    state.samples.toSortedMap().values.forEach { sample ->
                        put(JSONObject().apply {
                            put("metric", sample.metricId); put("quality", sample.quality.name)
                            put("value", sample.value.takeIf { it.isFinite() } ?: JSONObject.NULL)
                            put("values", JSONArray().apply { sample.valuesList.forEach { put(it.takeIf { n -> n.isFinite() } ?: JSONObject.NULL) } })
                            put("minimum", sample.minimum.takeIf { it.isFinite() } ?: JSONObject.NULL)
                            put("maximum", sample.maximum.takeIf { it.isFinite() } ?: JSONObject.NULL)
                            put("has_usage", sample.hasUsage); put("has_frequency", sample.hasFrequency)
                            put("unit", sample.unit); put("source", sample.source); put("detail", sample.detail)
                            put("text", sample.text); put("boottime_ms", sample.boottimeMs)
                            put("age_ms", if (sample.boottimeMs in 1..uptime) uptime - sample.boottimeMs else JSONObject.NULL)
                        })
                    }
                })
            }.toString(2)
        }
        state.snapshot?.let { snapshot ->
            val combined = snapshot.toBuilder().clearSamples().addAllSamples(state.samples.toSortedMap().values).apply {
                state.host?.let { setHostReport(it) }
            }.build()
            text("protocol/state.txt", combined.toString())
            entries["protocol/state.pb"] = combined.toByteArray()
            text("configuration.txt", snapshot.config.toString())
        }
        text("events-app.txt", DiagnosticLog.snapshot())
        collect("logcat-app.txt") { CommandCapture.moduleLogcat() }
        collect("process-exits.json") {
            if (Build.VERSION.SDK_INT < 30) "{\"unavailable\":\"Requires Android 11\"}"
            else JSONArray().apply {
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
        collect("root.txt") {
            val backend = RootBackendManager.connectedForDiagnostics()
            if (backend == null) {
                errors += "root.txt: no connected Root Binder; root evidence not collected"
                "UNAVAILABLE: 没有已连接的 Root 服务；导出不会触发授权。\n连接状态：${connection.message}\n"
            } else {
                check(backend.rootUid() == 0 && backend.buildNumber() == BuildConfig.VERSION_CODE) { "Root service identity/build mismatch" }
                // App owns this pipe; no privileged socket options are required
                // on a descriptor created in the Root service's SELinux domain.
                val pair = ParcelFileDescriptor.createPipe()
                try {
                    backend.diagnostics(pair[1])
                    pair[1].close()
                    readRoot(pair[0]).also { result ->
                        if (result.contains("[Root ")) errors += "root.txt: diagnostic stream incomplete; see root.txt"
                    }
                } finally { pair.forEach { runCatching { it.close() } } }
            }
        }
        text("collection-errors.txt", if (errors.isEmpty()) "No collection errors. Individual node/command failures are recorded in their sections.\n" else errors.joinToString("\n", postfix = "\n"))
        text("report.txt", buildString {
            appendLine("StariM RS ${BuildConfig.VERSION_NAME} / build ${BuildConfig.VERSION_CODE}")
            appendLine("导出时间：$captured (${ZoneId.systemDefault()})")
            appendLine("设备：${Build.MANUFACTURER} ${Build.MODEL} / Android ${Build.VERSION.RELEASE}")
            appendLine("连接：${connection.connected} / ${connection.message} / attempts=${connection.attempts}")
            appendLine("快照：session=${state.snapshot?.sessionId ?: "none"} revision=${state.snapshot?.revision ?: "none"} sequence=${state.sequence}")
            appendLine("宿主：attached=${state.host?.attached ?: false} mode=${state.host?.mode ?: "unknown"} boottime_ms=${state.host?.boottimeMs ?: 0}")
            appendLine(state.host?.detail ?: "未收到 SystemUI 报告")
            appendLine("\n文件说明：")
            appendLine("environment.json：设备／Android／应用版本和进程信息。")
            appendLine("state.json：导出时已有的指标快照、完整数值、来源、时间和连接状态；断连时可能是旧值。")
            appendLine("protocol/state.txt、state.pb：同一快照的完整协议数据，包含能力、配置和宿主报告；无握手则不生成。")
            appendLine("configuration.txt：当前已读取配置；用于排查，不作为可导入的 JSON 备份。")
            appendLine("events-app.txt：本次 App 进程的最近 128 条事件与异常堆栈，无逐帧日志。")
            appendLine("logcat-app.txt：App 可见的近期 StariNext 日志。")
            appendLine("root.txt：已有 Root 服务的初始化状态、SELinux 上下文、内核／GPU／CPU／电池节点原始输出及跨进程 StariNext 日志。")
            appendLine("process-exits.json：系统保留的本 App 最近退出／崩溃原因；不含其他应用退出记录。")
            appendLine("collection-errors.txt：收集缺项；节点不存在／权限失败／超时见对应文件，不等于模块整体失败。")
            appendLine("manifest.json：文件摘要与字节数。")
            appendLine("\n采集是按下导出时的一次性操作；不增加遥测订阅，不更改配置，不自动上传。")
            appendLine("日志仅为系统缓冲区和当前进程保留的近期记录，重启前日志可能已丢失。")
            appendLine("Root 节点最多读取 4KiB，日志最多 256KiB，Root 流最多 1MiB／15秒；截断或错误会标注。")
            appendLine("不收集 IMEI、序列号、账号、完整属性／应用列表或其他应用日志；任务 FPS 的包名可能出现在现有宿主快照内。")
        })
        text("manifest.json", JSONObject().apply {
            put("schema", 1); put("captured_at", captured.toString()); put("build", BuildConfig.VERSION_CODE)
            put("files", JSONArray().apply {
                entries.forEach { (name, bytes) -> put(JSONObject().put("name", name).put("bytes", bytes.size)
                    .put("sha256", MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) })) }
            })
        }.toString(2))
        val folder = File(context.cacheDir, "diagnostics").apply { check(mkdirs() || isDirectory) }
        // Keep a small cache; unique names never overwrite an archive another app is reading.
        folder.listFiles()?.filter { it.extension == "zip" }?.sortedByDescending { it.lastModified() }?.drop(3)?.forEach { it.delete() }
        val stamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneId.systemDefault()).format(captured)
        val archive = File(folder, "stari-diagnostics-$stamp-${UUID.randomUUID().toString().take(8)}.zip")
        try {
            ZipOutputStream(archive.outputStream().buffered()).use { zip ->
                entries.forEach { (name, bytes) -> zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry() }
            }
        } catch (error: Exception) { archive.delete(); throw error }
        DiagnosticLog.event("diagnostic", "archive complete bytes=${archive.length()} missing=${errors.size}")
        return archive
    }

    internal fun readRoot(fd: ParcelFileDescriptor?, timeoutMs: Long = 15_000): String {
        requireNotNull(fd) { "Root service returned no diagnostic FD" }
        val bytes = ByteArrayOutputStream()
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        var issue = ""
        ParcelFileDescriptor.AutoCloseInputStream(fd).use { input ->
            try {
                val chunk = ByteArray(4096)
                while (bytes.size() < 1_048_576) {
                    val remaining = deadline - SystemClock.elapsedRealtime()
                    if (remaining <= 0) { issue = "\n[Root collection timed out]"; break }
                    val poll = StructPollfd().apply {
                        this.fd = fd.fileDescriptor
                        events = (OsConstants.POLLIN or OsConstants.POLLHUP or OsConstants.POLLERR).toShort()
                    }
                    if (Os.poll(arrayOf(poll), remaining.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()) == 0) {
                        issue = "\n[Root collection timed out]"; break
                    }
                    if (poll.revents.toInt() and OsConstants.POLLNVAL != 0) throw java.io.IOException("Invalid Root diagnostic FD")
                    val count = input.read(chunk, 0, minOf(chunk.size, 1_048_576 - bytes.size()))
                    if (count < 0) break
                    bytes.write(chunk, 0, count)
                }
                if (bytes.size() >= 1_048_576) issue = "\n[Root collection truncated at 1MiB]"
            } catch (error: Exception) { issue = "\n[Root stream incomplete: $error]" }
        }
        return bytes.toByteArray().toString(Charsets.UTF_8) + issue
    }

    fun shareIntent(context: Context, archive: File): Intent {
        val uri = FileProvider.getUriForFile(context, AUTHORITY, archive)
        return Intent(Intent.ACTION_SEND).setType("application/zip").putExtra(Intent.EXTRA_STREAM, uri).apply {
            clipData = ClipData.newRawUri("Stari diagnostic ZIP", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
