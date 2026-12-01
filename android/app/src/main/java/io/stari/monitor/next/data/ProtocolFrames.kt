package io.stari.monitor.next.data

import io.stari.monitor.next.protocol.Monitor
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException

/** Framing shared by both Android clients; callers serialize writes per channel. */
internal object ProtocolFrames {
    const val VERSION = 3
    private const val MAX_FRAME = 256 * 1024
    val hello: Monitor.Hello = Monitor.Hello.newBuilder().setProtocolVersion(VERSION).build()

    fun read(input: DataInputStream): Monitor.Response {
        val size = input.readInt()
        if (size !in 1..MAX_FRAME) throw IOException("协议帧大小无效：$size")
        val bytes = ByteArray(size)
        input.readFully(bytes)
        return Monitor.Response.parseFrom(bytes)
    }

    fun write(output: DataOutputStream, request: Monitor.Request) {
        val size = request.serializedSize
        if (size !in 1..MAX_FRAME) throw IOException("请求超过 256 KiB 协议范围")
        output.writeInt(size)
        request.writeTo(output)
        output.flush()
    }

    fun requireCompatible(state: Monitor.State) {
        if (state.protocolVersion != VERSION) throw IOException("后端协议版本不兼容")
    }
}
