package io.stari.monitor.next.root

import android.content.Context
import android.net.Uri
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import io.stari.monitor.next.BuildConfig
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean

/** Binder-authenticated anonymous stream. Shutdown interrupts blocking reads and writes. */
class BackendChannel internal constructor(
    private val socket: ParcelFileDescriptor,
    val backend: IRootBackend,
) : Closeable {
    val inputStream: InputStream = ParcelFileDescriptor.AutoCloseInputStream(socket)
    val outputStream: OutputStream = try {
        ParcelFileDescriptor.AutoCloseOutputStream(ParcelFileDescriptor.dup(socket.fileDescriptor))
    } catch (error: IOException) {
        closeAfterFailure(socket, error)
        throw error
    }
    private val closed = AtomicBoolean()

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        try { Os.shutdown(socket.fileDescriptor, OsConstants.SHUT_RDWR) } catch (_: Exception) {}
        try { inputStream.close() } catch (_: IOException) {}
        try { outputStream.close() } catch (_: IOException) {}
    }

    companion object {
        private val providerUri = Uri.parse("content://${BackendProvider.AUTHORITY}")

        @JvmStatic
        @Throws(IOException::class)
        fun open(context: Context, interactive: Boolean): BackendChannel {
            if (Looper.myLooper() == Looper.getMainLooper()) throw IOException("连接必须在后台执行")
            try {
                val backend = if (interactive) {
                    RootBackendManager.connect(context, true)
                } else {
                    val result = context.contentResolver.call(providerUri, "backend", null, null)
                        ?: throw IOException("无法连接 App")
                    val binder = result.getBinder("backend")
                        ?: throw IOException(result.getString("error", "请先打开 App"))
                    IRootBackend.Stub.asInterface(binder)
                }
                if (backend.rootUid() != 0) throw IOException("拒绝非 Root 后端")
                if (backend.buildNumber() != BuildConfig.VERSION_CODE) throw IOException("后端版本不一致，请重新打开 App")
                // A client-created socket stays in the client's SELinux domain for shutdown.
                val (client, remote) = ParcelFileDescriptor.createSocketPair()
                try {
                    remote.use {
                        if (!backend.openSession(it)) throw IOException("后端连接数已满")
                    }
                    return BackendChannel(client, backend)
                } catch (error: Exception) {
                    closeAfterFailure(client, error)
                    throw error
                }
            } catch (error: IOException) {
                throw error
            } catch (error: Exception) {
                throw IOException(error.message ?: "后端连接失败", error)
            }
        }

        private fun closeAfterFailure(fd: ParcelFileDescriptor, failure: Exception) {
            try { fd.close() } catch (error: IOException) { failure.addSuppressed(error) }
        }
    }
}
