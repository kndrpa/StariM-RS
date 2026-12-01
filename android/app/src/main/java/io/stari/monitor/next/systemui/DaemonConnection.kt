package io.stari.monitor.next.systemui

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import io.stari.monitor.next.data.ProtocolFrames
import io.stari.monitor.next.diagnostics.DiagnosticLog
import io.stari.monitor.next.protocol.Monitor
import io.stari.monitor.next.root.BackendChannel
import io.stari.monitor.next.root.IRootBackend
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/** Reads off main and sends only the latest subscription and host report. */
internal class DaemonConnection(private val context: Context, private val listener: Listener) : Closeable {
    interface Listener {
        fun onState(state: Monitor.State)
        fun onTelemetry(data: Monitor.Telemetry)
        fun onLayoutPreview(preview: Monitor.LayoutPreview)
        fun onConnection(backend: IRootBackend?, detail: String)
    }

    private class Connection(val channel: BackendChannel) {
        val input = DataInputStream(channel.inputStream)
        val output = DataOutputStream(channel.outputStream)
        @Volatile var ready = false
        @Volatile var lastReadAt = SystemClock.elapsedRealtime()
    }

    private class WriteAttempt(val connection: Connection, val startedAt: Long)

    private val main = Handler(Looper.getMainLooper())
    private val started = AtomicBoolean()
    private val running = AtomicBoolean()
    private val nextId = AtomicLong(1)
    private val writeLock = Any()
    private val wakeup = Semaphore(0)
    private val writing = AtomicReference<WriteAttempt?>()
    private val reader = worker("Stari-HostRead", ::connectLoop)
    private val writer = worker("Stari-HostSend", ::sendLoop)
    // Separate from both I/O threads so we can close a blocked channel at its deadline.
    private val watchdog = Executors.newSingleThreadScheduledExecutor { worker("Stari-HostDeadline", it::run) }
    @Volatile private var active: Connection? = null
    @Volatile private var subscription = Monitor.Subscription.getDefaultInstance()
    @Volatile private var report = Monitor.HostReport.getDefaultInstance()

    fun start() {
        if (!started.compareAndSet(false, true)) return
        running.set(true)
        watchdog.scheduleWithFixedDelay(::checkDeadline, 250, 250, TimeUnit.MILLISECONDS)
        writer.start()
        reader.start()
    }

    fun setSubscription(value: Monitor.Subscription) {
        subscription = value
        wakeWriter()
    }

    fun setReport(value: Monitor.HostReport) {
        report = value
        wakeWriter()
    }

    private fun wakeWriter() = synchronized(wakeup) {
        if (wakeup.availablePermits() == 0) wakeup.release()
    }

    private fun sendLoop() {
        var previous: Connection? = null
        var sentSubscription: Monitor.Subscription? = null
        var sentReport: Monitor.HostReport? = null
        var lastRenewal: Long? = null
        try {
            while (running.get()) {
                wakeup.tryAcquire(10, TimeUnit.SECONDS)
                if (!running.get()) return
                val current = active?.takeIf { it.ready } ?: continue
                if (previous !== current) {
                    previous = current
                    sentSubscription = null
                    sentReport = null
                    lastRenewal = null
                }
                val now = SystemClock.elapsedRealtime()
                val renew = lastRenewal?.let { now - it >= 10_000 } ?: true
                val nextSubscription = subscription
                if (renew || nextSubscription !== sentSubscription) {
                    if (!write(current) { setSubscribe(nextSubscription) }) continue
                    sentSubscription = nextSubscription
                }
                val nextReport = report
                if (renew || nextReport !== sentReport) {
                    if (!write(current) { setHostReport(nextReport) }) continue
                    sentReport = nextReport
                }
                if (renew) lastRenewal = now
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    private fun connectLoop() {
        var retryMs = 1000L
        while (running.get()) {
            try {
                BackendChannel.open(context, false).use { channel ->
                    if (!running.get()) return
                    val current = Connection(channel)
                    active = current
                    try {
                        if (!write(current) { setHello(ProtocolFrames.hello) }) throw IOException("发送协议握手失败")
                        while (running.get()) {
                            val response = ProtocolFrames.read(current.input)
                            current.lastReadAt = SystemClock.elapsedRealtime()
                            if (response.hasError()) throw IOException("${response.error.code}: ${response.error.message}")
                            if (!current.ready) {
                                if (!response.hasState()) throw IOException("后端未完成协议握手")
                                ProtocolFrames.requireCompatible(response.state)
                                current.ready = true
                                retryMs = 1000
                                deliver(current) { listener.onConnection(channel.backend, "已连接") }
                                wakeWriter()
                            }
                            when (response.bodyCase) {
                                Monitor.Response.BodyCase.STATE -> deliver(current) { listener.onState(response.state) }
                                Monitor.Response.BodyCase.TELEMETRY -> deliver(current) { listener.onTelemetry(response.telemetry) }
                                Monitor.Response.BodyCase.LAYOUT_PREVIEW -> deliver(current) { listener.onLayoutPreview(response.layoutPreview) }
                                else -> Unit
                            }
                        }
                    } finally {
                        current.ready = false
                        if (active === current) active = null
                    }
                }
            } catch (error: Exception) {
                if (!running.get()) return
                DiagnosticLog.error("SystemUI", "Backend connection failed uid=${android.os.Process.myUid()}", error)
                main.post {
                    if (running.get() && active?.ready != true) {
                        listener.onConnection(null, "后端未连接: ${error.message ?: error.javaClass.simpleName}")
                    }
                }
            }
            if (!running.get()) return
            try { Thread.sleep(retryMs) }
            catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return
            }
            retryMs = (retryMs * 2).coerceAtMost(15_000)
        }
    }

    private fun write(current: Connection, body: Monitor.Request.Builder.() -> Unit): Boolean = synchronized(writeLock) {
        if (!running.get() || active !== current) return@synchronized false
        val request = Monitor.Request.newBuilder().setId(nextId.getAndIncrement()).apply(body).build()
        val attempt = WriteAttempt(current, SystemClock.elapsedRealtime())
        writing.set(attempt)
        try {
            ProtocolFrames.write(current.output, request)
            true
        } catch (_: IOException) {
            current.channel.close()
            false
        } finally {
            writing.compareAndSet(attempt, null)
        }
    }

    private fun checkDeadline() {
        val now = SystemClock.elapsedRealtime()
        active?.let { if (now - it.lastReadAt > 25_000) it.channel.close() }
        val attempt = writing.get() ?: return
        if (now - attempt.startedAt >= 6000 && writing.compareAndSet(attempt, null)) attempt.connection.channel.close()
    }

    private fun deliver(source: Connection, callback: () -> Unit) {
        main.post { if (running.get() && active === source && source.ready) callback() }
    }

    override fun close() {
        started.set(true)
        if (!running.getAndSet(false)) return
        watchdog.shutdownNow()
        writer.interrupt()
        reader.interrupt()
        active?.channel?.close()
        main.removeCallbacksAndMessages(null)
    }

    fun awaitStopped(deadline: Long): Boolean {
        for (thread in listOf(reader, writer)) {
            val remaining = deadline - SystemClock.elapsedRealtime()
            if (remaining > 0) thread.join(remaining)
            if (thread.isAlive) return false
        }
        return watchdog.awaitTermination((deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0), TimeUnit.MILLISECONDS)
    }

    private fun worker(name: String, action: () -> Unit) = Thread(action, name).apply { isDaemon = true }
}
