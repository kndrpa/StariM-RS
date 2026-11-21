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
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

/** Exercises the real ZIP writer and FileProvider on a non-root emulator; debug only. */
class DiagnosticSmokeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
                check(DiagnosticBundle.readRoot(evidence[0], 500) == "binder-pipe-evidence")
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
                val snapshot = assets.open("preview-state.pb").use { Monitor.Response.parseFrom(it).state }
                val sample = Monitor.Sample.newBuilder().setMetricId("gpu").setValue(0.0).setHasUsage(true)
                    .setQuality(Monitor.Quality.VALID).setSource("smoke-node").build()
                val archive = DiagnosticBundle.create(this, MonitorState(snapshot = snapshot, samples = mapOf("gpu" to sample)),
                    ConnectionStatus(message = "smoke-non-root"))
                ZipFile(archive).use { zip ->
                    for (name in listOf("report.txt", "environment.json", "state.json", "protocol/state.pb",
                        "configuration.txt", "root.txt", "events-app.txt", "logcat-app.txt", "process-exits.json", "manifest.json"))
                        check(zip.getEntry(name) != null) { "Missing $name" }
                    fun read(name: String) = zip.getInputStream(zip.getEntry(name)).bufferedReader().use { it.readText() }
                    val gpu = JSONObject(read("state.json")).getJSONArray("samples").getJSONObject(0)
                    check(gpu.getDouble("value") == 0.0 && gpu.getBoolean("has_usage"))
                    check(read("root.txt").contains("UNAVAILABLE"))
                    check(read("protocol/state.txt").contains("session_id:")) { "Release shrinker stripped diagnostic getters" }
                    check(read("configuration.txt").contains("interval_ms:")) { "Configuration fields missing" }
                    check(read("events-app.txt").contains("smoke-marker"))
                    check(!JSONObject(read("environment.json")).has("serial"))
                    check(JSONObject(read("environment.json")).getInt("systemui_uid") == hostUid)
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
                    check(partial.startsWith("partial-evidence") && (partial.contains("incomplete") || partial.contains("timed out"))) { partial }
                    check(SystemClock.elapsedRealtime() - started < 3000) { "FD read deadline failed" }
                }
                val complete = ParcelFileDescriptor.createPipe()
                ParcelFileDescriptor.AutoCloseOutputStream(complete[1]).use { it.write("complete-evidence".toByteArray()) }
                check(DiagnosticBundle.readRoot(complete[0], 500) == "complete-evidence")
                val silent = ParcelFileDescriptor.createPipe()
                silent[1].use { check(DiagnosticBundle.readRoot(silent[0], 100).contains("timed out")) }
                "PASS: resolved SystemUI uid=$hostUid + restricted diagnostics + remote AIDL pipe/socket + cancellation + minified protocol text + ZIP + scoped URI; file=${archive.absolutePath}"
            }.getOrElse { "FAIL: ${Log.getStackTraceString(it)}" }
            Log.i("StariDiagnosticSmoke", result)
            runOnUiThread { unbindService(service); text.text = result }
        }, "Stari-DiagnosticSmoke").start()
    }
}
