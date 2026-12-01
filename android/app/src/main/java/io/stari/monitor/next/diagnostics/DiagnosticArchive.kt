package io.stari.monitor.next.diagnostics

import io.stari.monitor.next.BuildConfig
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStream
import java.security.MessageDigest
import java.time.Instant
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal class DiagnosticArchive(private val zip: ZipOutputStream) {
    private data class FileInfo(val bytes: Long, val hash: String, val completedAt: Instant)
    private val files = linkedMapOf<String, FileInfo>()

    fun text(name: String, value: String) = bytes(name, value.toByteArray(Charsets.UTF_8))

    fun bytes(name: String, value: ByteArray) = open(name).use { it.write(value) }

    fun open(name: String): OutputStream {
        zip.putNextEntry(ZipEntry(name))
        val digest = MessageDigest.getInstance("SHA-256")
        return object : OutputStream() {
            private var bytes = 0L

            override fun write(value: Int) {
                zip.write(value)
                digest.update(value.toByte())
                bytes++
            }

            override fun write(buffer: ByteArray, offset: Int, length: Int) {
                zip.write(buffer, offset, length)
                digest.update(buffer, offset, length)
                bytes += length
            }

            override fun close() {
                zip.closeEntry()
                val hash = digest.digest().joinToString("") { "%02x".format(it) }
                files[name] = FileInfo(bytes, hash, Instant.now())
            }
        }
    }

    fun manifest(captured: Instant, errors: Int,
        statuses: Map<String, String>, missingAt: Map<String, Instant>) {
        val manifest = JSONObject().apply {
            put("schema", 3); put("captured_at", captured.toString()); put("build", BuildConfig.VERSION_CODE)
            put("collection_errors", errors)
            put("files", JSONArray().apply {
                files.forEach { (name, entry) ->
                    put(JSONObject().put("name", name).put("bytes", entry.bytes)
                        .put("completed_at", entry.completedAt.toString()).put("status", statuses[name] ?: "ok")
                        .put("sha256", entry.hash))
                }
            })
            put("missing_files", JSONArray().apply {
                statuses.forEach { (name, status) ->
                    if (name !in files) put(JSONObject().put("name", name).put("status", status)
                        .put("completed_at", missingAt.getValue(name).toString()))
                }
            })
        }
        text("manifest.json", manifest.toString(2))
    }
}
