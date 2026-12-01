package io.stari.monitor.next.diagnostics

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal object AppTimeline {
    private const val SEGMENT = 1_000_000
    internal const val MAX_AGE_MS = 48L * 60 * 60 * 1000
    private const val ROTATION_AGE_MS = MAX_AGE_MS / 2
    private val lock = Any()
    private val writer = ThreadPoolExecutor(0, 1, 15, TimeUnit.SECONDS, ArrayBlockingQueue(256), { work ->
        Thread(work, "Stari-AppTimeline").apply { isDaemon = true }
    }, ThreadPoolExecutor.DiscardOldestPolicy())
    @Volatile private var directory: File? = null

    @JvmStatic
    fun initialize(context: Context) {
        directory = File(context.noBackupFilesDir, "diagnostic-timeline")
    }

    @JvmStatic
    fun record(wall: Long, boot: Long, phase: String, message: String, failure: Boolean) {
        val folder = directory ?: return
        writer.execute {
            val bytes = (JSONObject().put("wall_ms", wall).put("boot_ms", boot)
                .put("kind", if (phase == "incident") "incident" else "app_event")
                .put("data", JSONObject().put("phase", phase).put("message", message.take(6000))
                    .put("failure", failure)).toString() + "\n").toByteArray(Charsets.UTF_8)
            try {
                synchronized(lock) {
                    if (!folder.mkdirs() && !folder.isDirectory) throw IOException("Timeline directory unavailable")
                    val current = File(folder, "app.jsonl")
                    val previous = File(folder, "app-previous.jsonl")
                    val now = System.currentTimeMillis()
                    if (age(previous, now) >= MAX_AGE_MS) Files.deleteIfExists(previous.toPath())
                    else trim(previous)
                    val age = age(current, now)
                    if (age >= MAX_AGE_MS) {
                        Files.deleteIfExists(current.toPath())
                    } else if (trim(current) + bytes.size > SEGMENT || age >= ROTATION_AGE_MS) {
                        if (previous.exists() && !previous.delete()) throw IOException("Could not remove previous timeline")
                        if (!current.renameTo(previous)) throw IOException("Could not rotate timeline")
                    }
                    current.appendBytes(bytes)
                }
            } catch (error: IOException) {
                android.util.Log.w("StariNext", "App timeline write failed", error)
            }
        }
    }

    private fun age(file: File, now: Long): Long {
        if (!file.isFile) return 0
        val first = file.bufferedReader().use { it.readLine() }
        val started = first?.let(TimelineExport::parse)?.wall ?: file.lastModified()
        return now - started
    }

    private fun trim(file: File): Long {
        val length = file.length()
        if (length <= SEGMENT) return length
        val tail = RandomAccessFile(file, "r").use { input ->
            input.seek(length - SEGMENT - 1)
            while (true) {
                val byte = input.read()
                if (byte < 0 || byte == '\n'.code) break
            }
            ByteArray((length - input.filePointer).toInt()).also(input::readFully)
        }
        val temp = file.resolveSibling("${file.name}.trim.tmp")
        temp.writeBytes(tail)
        Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        return tail.size.toLong()
    }

    fun lines(): List<String> {
        // Queue a barrier so the export can include a mark tapped immediately beforehand.
        try {
            writer.submit {}.get(500, TimeUnit.MILLISECONDS)
        } catch (_: java.util.concurrent.TimeoutException) {
            // Export the part already written if the application storage is busy.
        }
        return storedLines()
    }

    private fun storedLines(): List<String> = synchronized(lock) {
        val folder = directory ?: return emptyList()
        listOf("app-previous.jsonl", "app.jsonl").flatMap { name ->
            val file = File(folder, name)
            if (file.isFile && file.length() <= SEGMENT) file.readLines(Charsets.UTF_8) else emptyList()
        }
    }
}
