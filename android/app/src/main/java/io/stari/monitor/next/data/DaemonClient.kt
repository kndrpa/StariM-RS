package io.stari.monitor.next.data

import android.content.Context
import androidx.annotation.MainThread
import io.stari.monitor.next.root.BackendChannel
import io.stari.monitor.next.root.RootBackendManager
import io.stari.monitor.next.diagnostics.DiagnosticLog
import io.stari.monitor.next.protocol.Monitor
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.EmptyCoroutineContext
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

data class ConnectionStatus(
    val connected: Boolean = false,
    val message: String = "等待连接",
    val attempts: Int = 0,
    val connecting: Boolean = false,
)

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
    private class Session(val channel: BackendChannel, val epoch: Long) {
        val output = DataOutputStream(channel.outputStream)
        @Volatile var ready = false
    }
    private val session = AtomicReference<Session?>()
    private var job: Job? = null
    private var rootReset: Job? = null

    @MainThread
    fun start() {
        if (job?.isActive == true) return
        val previous = job
        val reset = rootReset
        val epoch = generation.incrementAndGet()
        job = scope.launch(Dispatchers.IO) {
            reset?.join()
            previous?.join()
            var attempt = 0
            while (isActive) {
                try {
                    publish(epoch, ConnectionStatus(message = "正在连接后端", attempts = attempt, connecting = true))
                    session(epoch)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: RootBackendManager.AuthorizationDenied) {
                    publish(epoch, ConnectionStatus(message = e.message.orEmpty(), attempts = attempt + 1))
                    return@launch
                } catch (e: Exception) {
                    currentCoroutineContext().ensureActive() // A foreground stop intentionally closes the blocking reader.
                    DiagnosticLog.error("app-connection", "Connection attempt failed", e)
                    if (connection.value.connected) attempt = 0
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

    @MainThread
    fun stop() {
        stopConnection("应用在后台，已释放采样订阅")
    }

    @MainThread
    private fun stopConnection(message: String, connecting: Boolean = false) {
        // Closing the socket also interrupts a blocking read; cancellation alone cannot do that.
        generation.incrementAndGet()
        job?.cancel()
        val previous = session.getAndSet(null)
        failPending(IOException(message))
        _connection.value = ConnectionStatus(message = message, connecting = connecting)
        if (previous != null) Dispatchers.IO.dispatch(EmptyCoroutineContext) { previous.channel.close() }
    }

    @MainThread
    fun retry() {
        if (connection.value.connecting) return
        stopConnection("正在重新连接", connecting = true)
        if (rootReset?.isActive != true) {
            rootReset = scope.launch(Dispatchers.IO) { RootBackendManager.retry() }
        }
        start()
    }

    private fun publish(epoch: Long, status: ConnectionStatus) {
        if (generation.get() == epoch && status.message != _connection.value.message)
            DiagnosticLog.event("app-connection", "connected=${status.connected} attempts=${status.attempts} ${status.message}")
        _connection.update { previous -> if (generation.get() == epoch) status else previous }
    }

    private suspend fun session(epoch: Long): Unit = coroutineScope {
        val current = Session(BackendChannel.open(context, true), epoch)
        val validated = CompletableDeferred<Unit>()
        var reader: Job? = null
        try {
            // If onStop raced the socket assignment, cancellation must prevent connect.
            currentCoroutineContext().ensureActive()
            session.set(current)
            currentCoroutineContext().ensureActive()
            reader = launch(Dispatchers.IO) {
                val input = DataInputStream(current.channel.inputStream)
                try {
                    while (isActive) {
                        val response = ProtocolFrames.read(input)
                        if (validated.isCompleted) deliver(epoch, response)
                        if (response.id != 0L) pending.remove(response.id)?.complete(response)
                        // Finish processing the handshake before delivering subsequent frames.
                        validated.await()
                    }
                } finally {
                    failPending(IOException("后端连接已关闭"))
                }
            }
            val hello = requestOn(current, Monitor.Request.newBuilder().setHello(
                ProtocolFrames.hello
            ))
            if (!hello.hasState()) throw IOException("后端未完成协议握手")
            ProtocolFrames.requireCompatible(hello.state)
            deliver(epoch, hello)
            currentCoroutineContext().ensureActive()
            current.ready = true
            publish(epoch, ConnectionStatus(connected = true, message = "已连接 Root 后端"))
            validated.complete(Unit)
            reader.join()
            throw IOException("后端连接已关闭")
        } finally {
            session.compareAndSet(current, null)
            runCatching { current.channel.close() }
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
        val current = session.get()?.takeIf { it.ready && it.epoch == generation.get() }
            ?: throw IOException("后端尚未连接")
        return requestOn(current, builder)
    }

    private suspend fun requestOn(current: Session, builder: Monitor.Request.Builder): Monitor.Response = withContext(Dispatchers.IO) {
        val request = builder.setId(ids.getAndIncrement()).build()
        val completion = CompletableDeferred<Monitor.Response>()
        // A coroutine timeout cannot interrupt a blocking native socket write by itself.
        val timeoutCloser = scope.launch(Dispatchers.IO) {
            delay(8_000)
            if (!completion.isCompleted) runCatching { current.channel.close() }
        }
        pending[request.id] = completion
        try {
            withTimeout(8_000) {
                writes.withLock {
                    if (session.get() !== current || current.epoch != generation.get()) throw IOException("后端连接已更换")
                    ProtocolFrames.write(current.output, request)
                }
                completion.await().also {
                    if (it.hasError()) throw BackendException(it.error.code, it.error.message)
                }
            }
        } catch (error: TimeoutCancellationException) {
            runCatching { current.channel.close() }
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

}
