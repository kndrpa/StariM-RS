package io.stari.monitor.next.data

import android.content.Context
import io.stari.monitor.next.root.BackendChannel
import io.stari.monitor.next.root.RootBackendManager
import io.stari.monitor.next.BuildConfig
import io.stari.monitor.next.diagnostics.DiagnosticLog
import io.stari.monitor.next.protocol.Monitor
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

data class ConnectionStatus(val connected: Boolean = false, val message: String = "等待连接", val attempts: Int = 0)

class BackendException(val code: String, override val message: String) : IOException(message)

/** One foreground connection; its EOF releases every demand owned by the App. */
class DaemonClient(
    private val scope: CoroutineScope,
    private val context: Context,
    private val onResponse: (Monitor.Response) -> Unit,
) {
    private val _connection = MutableStateFlow(ConnectionStatus())
    val connection = _connection.asStateFlow()
    private val writes = Mutex()
    private val ids = AtomicLong(1)
    private val generation = AtomicLong(0)
    private val pending = ConcurrentHashMap<Long, CompletableDeferred<Monitor.Response>>()
    @Volatile private var socket: BackendChannel? = null
    private var job: Job? = null

    fun start() {
        if (job?.isActive == true) return
        val previous = job
        val epoch = generation.incrementAndGet()
        job = scope.launch(Dispatchers.IO) {
            previous?.join()
            var attempt = 0
            while (isActive) {
                try {
                    publish(epoch, ConnectionStatus(message = "正在连接后端", attempts = attempt))
                    session(epoch)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    currentCoroutineContext().ensureActive() // A foreground stop intentionally closes the blocking reader.
                    DiagnosticLog.error("app-connection", "Connection attempt failed", e)
                    attempt++
                    val detail = e.message.orEmpty()
                    val message = when {
                        detail.contains("Connection refused", ignoreCase = true) -> "后端暂未启动，请重试"
                        detail.contains("Permission denied", ignoreCase = true) -> "系统拒绝了连接权限，请查看诊断信息"
                        else -> detail.ifEmpty { "后端连接中断" }
                    }
                    publish(epoch, ConnectionStatus(message = message, attempts = attempt))
                    delay((500L shl attempt.coerceAtMost(5)).coerceAtMost(15_000L))
                }
            }
        }
    }

    fun stop() {
        // Closing the socket also interrupts a blocking read; cancellation alone cannot do that.
        generation.incrementAndGet()
        job?.cancel()
        runCatching { socket?.close() }
        socket = null
        failPending(IOException("应用已进入后台"))
        _connection.value = ConnectionStatus(message = "应用在后台，已释放采样订阅")
    }

    fun retry() {
        stop()
        val epoch = generation.get()
        scope.launch(Dispatchers.IO) {
            RootBackendManager.retry()
            if (generation.get() == epoch) start()
        }
    }

    private fun publish(epoch: Long, status: ConnectionStatus) {
        if (generation.get() == epoch && status.message != _connection.value.message)
            DiagnosticLog.event("app-connection", "connected=${status.connected} attempts=${status.attempts} ${status.message}")
        _connection.update { previous -> if (generation.get() == epoch) status else previous }
    }

    private suspend fun session(epoch: Long): Unit = coroutineScope {
        val current = BackendChannel.open(context, true)
        val validated = CompletableDeferred<Unit>()
        var reader: Job? = null
        try {
            // If onStop raced the socket assignment, cancellation must prevent connect.
            currentCoroutineContext().ensureActive()
            socket = current
            currentCoroutineContext().ensureActive()
            reader = launch(Dispatchers.IO) {
                val input = DataInputStream(current.inputStream)
                try {
                    while (isActive) {
                        val size = input.readInt()
                        if (size !in 1..MAX_FRAME) throw IOException("协议帧大小无效：$size")
                        val bytes = ByteArray(size)
                        input.readFully(bytes)
                        val response = Monitor.Response.parseFrom(bytes)
                        if (validated.isCompleted) deliver(epoch, response)
                        if (response.id != 0L) pending.remove(response.id)?.complete(response)
                        // Finish processing the handshake before delivering subsequent frames.
                        validated.await()
                    }
                } finally {
                    failPending(IOException("后端连接已关闭"))
                }
            }
            val hello = requestUnchecked(Monitor.Request.newBuilder().setHello(
                Monitor.Hello.newBuilder().setProtocolVersion(1).setClientVersion(BuildConfig.VERSION_NAME).setClientName("app")
            ))
            if (!hello.hasState() || hello.state.protocolVersion != 1) throw IOException("后端协议版本不兼容")
            deliver(epoch, hello)
            currentCoroutineContext().ensureActive()
            publish(epoch, ConnectionStatus(connected = true, message = "已连接 Root 后端"))
            validated.complete(Unit)
            reader.join()
            throw IOException("后端连接已关闭")
        } finally {
            if (socket === current) socket = null
            runCatching { current.close() }
            reader?.cancelAndJoin()
            failPending(IOException("后端连接已关闭"))
        }
    }

    private suspend fun deliver(epoch: Long, response: Monitor.Response) {
        when (response.bodyCase) {
            Monitor.Response.BodyCase.STATE,
            Monitor.Response.BodyCase.TELEMETRY,
            Monitor.Response.BodyCase.HOST_REPORT -> withContext(Dispatchers.Main.immediate) {
                if (generation.get() == epoch) onResponse(response)
            }
            else -> Unit
        }
    }

    suspend fun request(builder: Monitor.Request.Builder): Monitor.Response {
        if (!connection.value.connected) throw IOException("后端尚未连接")
        return requestUnchecked(builder)
    }

    private suspend fun requestUnchecked(builder: Monitor.Request.Builder): Monitor.Response = withContext(Dispatchers.IO) {
        val request = builder.setId(ids.getAndIncrement()).build()
        val completion = CompletableDeferred<Monitor.Response>()
        val current = socket ?: throw IOException("后端尚未连接")
        // A coroutine timeout cannot interrupt a blocking native socket write by itself.
        val timeoutCloser = scope.launch(Dispatchers.IO) {
            delay(8_000)
            if (!completion.isCompleted) runCatching { current.close() }
        }
        pending[request.id] = completion
        try {
            withTimeout(8_000) {
                writes.withLock {
                    if (socket !== current) throw IOException("后端连接已更换")
                    val bytes = request.toByteArray()
                    if (bytes.size > MAX_FRAME) throw IOException("配置超过 256 KiB 限制")
                    val output = DataOutputStream(current.outputStream)
                    output.writeInt(bytes.size)
                    output.write(bytes)
                    output.flush()
                }
                completion.await().also {
                    if (it.hasError()) throw BackendException(it.error.code, it.error.message)
                }
            }
        } catch (error: TimeoutCancellationException) {
            runCatching { current.close() }
            throw IOException("后端请求超时，请检查模块状态", error)
        } finally {
            pending.remove(request.id)
            timeoutCloser.cancel()
        }
    }

    private fun failPending(error: Exception) {
        pending.values.forEach { it.completeExceptionally(error) }
        pending.clear()
    }

    companion object { const val MAX_FRAME = 262_144 }
}
