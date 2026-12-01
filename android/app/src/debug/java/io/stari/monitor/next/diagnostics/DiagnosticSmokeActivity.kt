package io.stari.monitor.next.diagnostics

import android.app.Activity
import android.content.Intent
import android.content.ComponentName
import android.content.ServiceConnection
import android.net.Uri
import android.os.Bundle
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.widget.TextView
import androidx.core.content.FileProvider
import io.stari.monitor.next.data.ConnectionStatus
import io.stari.monitor.next.data.MonitorState
import io.stari.monitor.next.protocol.Monitor
import io.stari.monitor.next.root.RootBackendManager
import io.stari.monitor.next.root.IRootBackend
import io.stari.monitor.next.root.BackendChannel
import io.stari.monitor.next.root.SystemUiIdentity
import io.stari.monitor.next.root.CallerPolicy
import org.json.JSONObject
import java.io.File
import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** Exercises the real ZIP writer and FileProvider on a non-root emulator; debug only. */
class DiagnosticSmokeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppTimeline.initialize(applicationContext)
        val text = TextView(this).also { it.text = "Diagnostic ZIP smoke test…"; setContentView(it) }
        val remote = CompletableFuture<IRootBackend>()
        val service = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) { remote.complete(IRootBackend.Stub.asInterface(binder)) }
            override fun onServiceDisconnected(name: ComponentName) { remote.completeExceptionally(IllegalStateException("Smoke service disconnected")) }
        }
        check(bindService(Intent(this, IpcSmokeService::class.java), service, BIND_AUTO_CREATE))
        Thread({
            val result = runCatching {
                val hostUid = SystemUiIdentity.resolve(this)
                check(hostUid > 0) { "Installed SystemUI is not visible to PackageManager" }
                check(CallerPolicy.allowed(hostUid, android.os.Process.myUid(), hostUid))
                check(!CallerPolicy.allowedDiagnostics(hostUid, android.os.Process.myUid()))
                check(!CallerPolicy.allowed(2000, android.os.Process.myUid(), hostUid))
                val backend = remote.get(10, TimeUnit.SECONDS)
                check(backend.rootUid() != 0) // This test does not claim to exercise Root.
                val evidence = ParcelFileDescriptor.createPipe()
                backend.diagnostics(evidence[1]); evidence[1].close()
                check(DiagnosticBundle.readRoot(evidence[0], 500).text == "binder-pipe-evidence")
                val sockets = ParcelFileDescriptor.createSocketPair()
                check(backend.openSession(sockets[1])); sockets[1].close()
                val constructor = BackendChannel::class.java.getDeclaredConstructor(ParcelFileDescriptor::class.java).apply { isAccessible = true }
                val channel = constructor.newInstance(sockets[0])
                channel.use {
                    DataOutputStream(it.outputStream).apply { writeUTF("ping"); flush() }
                    check(DataInputStream(it.inputStream).readUTF() == "pong")
                    val blocked = Thread({ runCatching { it.inputStream.read() } }, "Stari-CancelSmoke").apply { start() }
                    Thread.sleep(100)
                    check(blocked.isAlive)
                    channel.close(); blocked.join(2000)
                    check(!blocked.isAlive) { "Closing client-owned socket did not interrupt read" }
                }
                check(RootBackendManager.connectedForDiagnostics() == null)
                DiagnosticLog.error("smoke", "Expected diagnostic test exception", IllegalStateException("smoke-marker"))
                AppTimeline.record(System.currentTimeMillis(), SystemClock.elapsedRealtime(), "incident",
                    "smoke-incident", failure = false)
                val snapshot = assets.open("preview-state.pb").use { Monitor.Response.parseFrom(it).state }
                val now = SystemClock.elapsedRealtime()
                val sample = Monitor.Sample.newBuilder().setMetricId("gpu").setValue(0.0).setHasUsage(true)
                    .setQuality(Monitor.Quality.VALID).setSource("smoke-node").setBoottimeMs(now).build()
                val privatePackage = "com.example.privategame"
                val fps = Monitor.Sample.newBuilder().setMetricId("fps").setQuality(Monitor.Quality.VALID)
                    .setSource("framework.task:5:$privatePackage").setText(privatePackage)
                    .setDetail(privatePackage).setValue(47.5).setBoottimeMs(now)
                    .setFpsEvidence(Monitor.FpsEvidence.newBuilder().setRaw(privatePackage).setObservedId(privatePackage))
                    .build()
                val capture = Monitor.FpsCapture.newBuilder().setStartedBoottimeMs(now - 5000)
                    .addPoints(Monitor.FpsCapturePoint.newBuilder().setBoottimeMs(now).setSelected(fps)
                        .setSelectionReason(privatePackage)
                        .setForeground(Monitor.ForegroundTask.newBuilder().setTaskId(5).setPackageName(privatePackage)))
                    .build()
                val host = Monitor.HostReport.newBuilder().setBoottimeMs(now)
                    .setForeground(Monitor.ForegroundTask.newBuilder().setPackageName(privatePackage).setTaskId(5))
                    .setDisplay(Monitor.DisplayReport.newBuilder().setAppliedRevision(4).setCharging(true)
                        .addExpectedItems("gpu").addExpectedItems("fps").addDisplayedItems("fps").setDisplayedFps(fps))
                    .build()
                val monitorState = MonitorState(snapshot = snapshot, samples = mapOf("gpu" to sample), host = host)
                val archive = DiagnosticBundle.create(this, monitorState,
                    ConnectionStatus(message = "smoke-non-root"), previewEnabled = true, refreshFailure = "smoke-refresh",
                    fpsCapture = capture, incidentAt = System.currentTimeMillis(), incidentDescription = "smoke-incident-description")
                ZipFile(archive).use { zip ->
                    for (name in listOf("report.txt", "environment.json", "state.json", "protocol/state.pb",
                        "root.txt", "events-app.txt", "logcat-app.txt", "process-exits.json", "manifest.json"))
                        check(zip.getEntry(name) != null) { "Missing $name" }
                    fun read(name: String) = zip.getInputStream(zip.getEntry(name)).bufferedReader().use { it.readText() }
                    val details = JSONObject(read("state.json"))
                    val gpu = details.getJSONArray("samples").getJSONObject(0)
                    check(gpu.getDouble("value") == 0.0 && gpu.getBoolean("has_usage"))
                    check(gpu.getString("effective_quality") == "STALE" && gpu.getString("quality") == "VALID")
                    check(details.getBoolean("app_preview_enabled") && details.getString("host_status") == "STALE")
                    val display = details.getJSONObject("host").getJSONObject("display")
                    check(display.getBoolean("charging") && display.getJSONArray("missing_items").getString(0) == "gpu")
                    check(display.getJSONObject("displayed_fps").getJSONObject("fps_evidence").getString("raw") == privatePackage)
                    check(read("report.txt").contains("smoke-non-root"))
                    check(read("collection-errors.txt").contains("smoke-refresh"))
                    check(read("root.txt").contains("UNAVAILABLE"))
                    val manifest = JSONObject(read("manifest.json"))
                    val files = manifest.getJSONArray("files")
                    val fileStatus = (0 until files.length()).associate { index ->
                        val file = files.getJSONObject(index)
                        check(file.getString("completed_at").isNotEmpty())
                        check(file.getLong("bytes") == zip.getEntry(file.getString("name")).size)
                        file.getString("name") to file.getString("status")
                    }
                    check(fileStatus["root.txt"] == "unavailable")
                    check(fileStatus["state.json"] == "partial")
                    check(fileStatus["fps-capture.json"] == "ok")
                    val wire = zip.getInputStream(checkNotNull(zip.getEntry("protocol/state.pb"))).use(Monitor.State::parseFrom)
                    check(wire.config.itemsList.any { it.intervalMs > 0 })
                    check(zip.getEntry("configuration.txt") == null)
                    check(read("events-app.txt").contains("smoke-marker"))
                    check("smoke-incident" in read("timeline.jsonl") && "问题描述 · smoke-incident-description" in read("report.txt"))
                    check(read("fps-capture.json").contains(privatePackage))
                    check(!JSONObject(read("environment.json")).has("serial"))
                    val environment = JSONObject(read("environment.json"))
                    check(environment.getInt("systemui_uid") == hostUid && environment.has("soc_model"))
                }
                val failedCapture = DiagnosticBundle.create(this, monitorState,
                    ConnectionStatus(message = privatePackage), captureFailure = privatePackage)
                ZipFile(failedCapture).use { zip ->
                    check(zip.getEntry("fps-capture.json") == null)
                    val manifest = zip.getInputStream(zip.getEntry("manifest.json")).bufferedReader().use { it.readText() }
                    val missing = JSONObject(manifest).getJSONArray("missing_files")
                    check((0 until missing.length()).map(missing::getJSONObject).any {
                        it.getString("name") == "fps-capture.json" && it.getString("status") == "failed"
                    })
                }
                val intent = DiagnosticBundle.shareIntent(this, archive)
                check(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
                check(intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION == 0)
                @Suppress("DEPRECATION")
                val uri = intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)!!
                contentResolver.openInputStream(uri)!!.use { check(it.read() == 'P'.code && it.read() == 'K'.code) }
                val outside = File(cacheDir, "outside.txt").apply { writeText("not shared") }
                try {
                    check(runCatching { FileProvider.getUriForFile(this, "$packageName.diagnostics", outside) }.isFailure)
                } finally { outside.delete() }
                check(RootBackendManager.connectedForDiagnostics() == null) { "Export unexpectedly requested root" }
                val pair = ParcelFileDescriptor.createPipe()
                ParcelFileDescriptor.AutoCloseOutputStream(pair[1]).use { output ->
                    output.write("partial-evidence".toByteArray())
                    val started = SystemClock.elapsedRealtime()
                    val partial = DiagnosticBundle.readRoot(pair[0], 200)
                    check(!partial.complete && partial.bytes > 0 && partial.text.startsWith("partial-evidence")) { partial.text }
                    check(SystemClock.elapsedRealtime() - started < 3000) { "FD read deadline failed" }
                }
                val complete = ParcelFileDescriptor.createPipe()
                ParcelFileDescriptor.AutoCloseOutputStream(complete[1]).use { it.write("complete-evidence".toByteArray()) }
                check(DiagnosticBundle.readRoot(complete[0], 500).let { it.complete && it.text == "complete-evidence" })
                val silent = ParcelFileDescriptor.createPipe()
                silent[1].use { check(DiagnosticBundle.readRoot(silent[0], 100).let { !it.complete && it.bytes == 0 }) }
                val empty = ParcelFileDescriptor.createPipe()
                empty[1].close()
                val emptyRead = DiagnosticBundle.readRoot(empty[0], 500)
                check(emptyRead.complete && emptyRead.bytes == 0 && emptyRead.text.isNotBlank())
                checkRecordingStream(privatePackage)
                "PASS: no-root ZIP, bounded pipe, recording stream, SHA-256, restricted Binder and scoped URI; file=${archive.absolutePath}"
            }.getOrElse { "FAIL: ${Log.getStackTraceString(it)}" }
            Log.i("StariDiagnosticSmoke", result)
            runOnUiThread { unbindService(service); text.text = result }
        }, "Stari-DiagnosticSmoke").start()
    }

    private fun checkRecordingStream(privatePackage: String) {
        val captured = Instant.now()
        val start = SystemClock.elapsedRealtime()
        fun record(kind: String, data: JSONObject): String = JSONObject().put("kind", kind)
            .put("wall_ms", captured.toEpochMilli()).put("boot_ms", start).put("data", data).toString()
        val header = record("recording_started", JSONObject().put("started_ms", start))
        val stopped = record("recording_stopped", JSONObject().put("reason", "manual"))
        val comparison = record("fps_comparison", JSONObject().put("mode", "task").put("foreground",
            JSONObject().put("package", privatePackage).put("task", 5)).put("displayed",
            JSONObject().put("metric", "fps").put("source", "framework.task:5:$privatePackage").put("quality", "VALID")
                .put("value", 48.5).put("detail", privatePackage.repeat(146))))
        val pointCount = 17 * 1024 * 1024 / comparison.toByteArray().size + 1
        val file = File.createTempFile("smoke-recording-", ".zip", cacheDir)
        try {
            ZipOutputStream(file.outputStream().buffered()).use { zip ->
                val archive = DiagnosticArchive(zip)
                val obsolete = DiagnosticBundle.writeRecording(archive, start + 1) { consume -> consume(header) }
                check(!obsolete.written)
                val pipe = ParcelFileDescriptor.createPipe()
                val producer = FutureTask {
                    ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).bufferedWriter().use { writer ->
                        writer.appendLine(header)
                        repeat(pointCount) { writer.appendLine(comparison) }
                        writer.appendLine("x".repeat(257 * 1024))
                        writer.appendLine(stopped)
                    }
                }
                Thread(producer, "Stari-SmokeRecording").start()
                val result = DiagnosticBundle.writeRecording(archive, start) { consume ->
                    val read = DiagnosticPipe.lines(pipe[0], null) { check(consume(it)) }
                    check(read.bytes > 16 * 1024 * 1024 && read.issue.isEmpty() && read.skippedLine)
                }
                producer.get(2, TimeUnit.SECONDS)
                check(result.written && result.stopped)
                val summary = checkNotNull(result.summary).report()
                check("帧率对照 $pointCount 条" in summary && "framework.task $pointCount 条" in summary &&
                    privatePackage in summary && "manual" in summary)
                archive.manifest(captured, 1, mapOf("recording.jsonl" to "partial"), emptyMap())
            }
            ZipFile(file).use { zip ->
                val recording = checkNotNull(zip.getEntry("recording.jsonl"))
                val bytes = zip.getInputStream(recording).use { it.readBytes() }
                val text = bytes.toString(Charsets.UTF_8)
                check(privatePackage in text && "48.5" in text && "recording_stopped" in text)
                check(text.lineSequence().count { "fps_comparison" in it } == pointCount)
                val manifest = zip.getInputStream(zip.getEntry("manifest.json")).bufferedReader().use { JSONObject(it.readText()) }
                val entry = manifest.getJSONArray("files").getJSONObject(0)
                val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
                check(entry.getLong("bytes") == recording.size && entry.getString("sha256") == hash)
                check(entry.getString("status") == "partial")
            }
        } finally {
            file.delete()
        }
    }
}
