package io.stari.monitor.next.diagnostics

import io.stari.monitor.next.BuildConfig
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

enum class CommandCompletion { EXITED, TIMED_OUT, INTERRUPTED, START_FAILED }

data class CapturedStream(
    val text: String = "",
    val bytes: Int = 0,
    val truncated: Boolean = false,
    val readError: String? = null,
)

data class CommandResult(
    val command: List<String>,
    val completion: CommandCompletion,
    val exitCode: Int?,
    val durationMs: Long,
    val stdout: CapturedStream = CapturedStream(),
    val stderr: CapturedStream = CapturedStream(),
    val startError: String? = null,
) {
    val started: Boolean get() = completion != CommandCompletion.START_FAILED
    val complete: Boolean get() = completion == CommandCompletion.EXITED &&
        !stdout.truncated && !stderr.truncated && stdout.readError == null && stderr.readError == null
    val successful: Boolean get() = complete && exitCode == 0

    val status: String
        get() = when {
            !started -> "start_failed"
            completion != CommandCompletion.EXITED -> completion.name.lowercase(java.util.Locale.ROOT)
            exitCode != 0 -> "failed"
            !complete -> "partial"
            stdout.text.isBlank() -> "no_matches"
            else -> "ok"
        }

    fun renderLog(): String = buildString {
        appendLine("command=${command.joinToString(" ")}")
        appendLine("status=$status exit=${exitCode ?: "-"} elapsed_ms=$durationMs")
        startError?.let { appendLine("start_error=$it") }
        for ((name, stream) in listOf("stdout" to stdout, "stderr" to stderr)) {
            appendLine("$name bytes=${stream.bytes} truncated=${stream.truncated}")
            stream.readError?.let { appendLine("${name}_read_error=$it") }
            if (stream.text.isNotBlank()) appendLine(stream.text.trimEnd())
        }
    }
}

/** Executes fixed argument lists supplied by the diagnostic and confirmed Root action call sites. */
object CommandCapture {
    private const val LOG_LIMIT = 256 * 1024
    private const val LOG_ERROR_LIMIT = 8 * 1024
    private const val LOG_TIMEOUT_MS = 4_000L
    private const val CLEANUP_MS = 250L
    private val logcat = listOf("/system/bin/logcat", "-d", "-b", "main", "-b", "system", "-b", "crash",
        "-v", "threadtime", "-t", "1500")
    private val frameworkTags = listOf("LSPosed-Bridge:V", "LSPosed:V", "Xposed:V", "Vector:V", "AndroidRuntime:E")
    private val logLine = Regex("""^\S+\s+\S+\s+(\d+\s+\d+)\s+[VDIWEFAS]\s+([^:]+):\s?(.*)$""")
    private val moduleMention = Regex(
        """(?<![\w.])(?:${Regex.escape(BuildConfig.APPLICATION_ID)}(?![\w.])|io\.stari\.monitor\.next(?![\w]))|StariM RS""",
    )

    @JvmStatic
    fun capture(command: List<String>, limit: Int, timeoutMs: Long): CommandResult =
        capture(command, limit, limit, timeoutMs)

    private fun capture(command: List<String>, stdoutLimit: Int, stderrLimit: Int, timeoutMs: Long): CommandResult {
        require(command.isNotEmpty() && stdoutLimit > 0 && stderrLimit > 0 && timeoutMs > 0)
        val args = command.toList()
        val start = System.nanoTime()
        val deadline = start + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        fun duration() = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
        val process = try {
            ProcessBuilder(args).start()
        } catch (error: IOException) {
            return CommandResult(args, CommandCompletion.START_FAILED, null, duration(), startError = error.toString())
        } catch (error: SecurityException) {
            return CommandResult(args, CommandCompletion.START_FAILED, null, duration(), startError = error.toString())
        }

        // These tools accept arguments and have no interactive input.
        runCatching { process.outputStream.close() }
        val stdout = StreamReader(stdoutLimit)
        val stderr = StreamReader(stderrLimit)
        val drained = CountDownLatch(2)
        thread(name = "Stari-CommandStdout", isDaemon = true) { stdout.drain(process.inputStream, drained) }
        thread(name = "Stari-CommandStderr", isDaemon = true) { stderr.drain(process.errorStream, drained) }
        var completion = CommandCompletion.TIMED_OUT
        var interrupted = false
        try {
            if (process.waitFor(remaining(deadline), TimeUnit.NANOSECONDS) &&
                drained.await(remaining(deadline), TimeUnit.NANOSECONDS)) {
                completion = CommandCompletion.EXITED
            }
        } catch (_: InterruptedException) {
            interrupted = true
            completion = CommandCompletion.INTERRUPTED
        } finally {
            // Both readers own their streams. Killing the child unblocks its output pipes.
            if (process.isAlive) process.destroyForcibly()
            if (completion != CommandCompletion.EXITED) {
                val stopDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(CLEANUP_MS)
                try {
                    process.waitFor(remaining(stopDeadline), TimeUnit.NANOSECONDS)
                    drained.await(remaining(stopDeadline), TimeUnit.NANOSECONDS)
                } catch (_: InterruptedException) {
                    interrupted = true
                    completion = CommandCompletion.INTERRUPTED
                }
            }
            if (interrupted) Thread.currentThread().interrupt()
        }
        val exitCode = if (process.isAlive) null else process.exitValue()
        return CommandResult(args, completion, exitCode, duration(), stdout.snapshot(), stderr.snapshot())
    }

    private fun remaining(deadline: Long) = (deadline - System.nanoTime()).coerceAtLeast(0)

    private class StreamReader(private val limit: Int) {
        private val data = ByteArrayOutputStream(minOf(4096, limit))
        private var truncated = false
        private var readError: String? = null
        private var finished = false

        fun drain(input: InputStream, drained: CountDownLatch) {
            try {
                input.use {
                    val buffer = ByteArray(4096)
                    while (true) {
                        val count = it.read(buffer)
                        if (count < 0) break
                        synchronized(this) {
                            val accepted = minOf(count, limit - data.size())
                            data.write(buffer, 0, accepted)
                            truncated = truncated || accepted < count
                        }
                    }
                }
            } catch (error: IOException) {
                synchronized(this) { readError = error.toString() }
            } finally {
                synchronized(this) { finished = true }
                drained.countDown()
            }
        }

        fun snapshot() = synchronized(this) {
            CapturedStream(data.toString(Charsets.UTF_8.name()), data.size(), truncated,
                readError ?: if (finished) null else "output drain did not complete")
        }
    }

    @JvmStatic
    fun moduleLogcatResult(timeoutMs: Long = LOG_TIMEOUT_MS): CommandResult =
        capture(logcat + listOf("StariNext:V", "*:S"), LOG_LIMIT, LOG_ERROR_LIMIT, timeoutMs)
            .filterStdout(::filterModuleLog)

    @JvmStatic
    fun rootLogcatResult(timeoutMs: Long): CommandResult =
        capture(logcat + "StariNext:V" + frameworkTags + "*:S", LOG_LIMIT, LOG_ERROR_LIMIT, timeoutMs)
            .filterStdout { output ->
                listOf(filterModuleLog(output), filterFrameworkLog(output).trimEnd())
                    .filter(String::isNotEmpty).joinToString("\n")
            }

    private fun filterModuleLog(output: String): String = output.lineSequence()
        .filter { logLine.matchEntire(it)?.groupValues?.get(2)?.trim() == "StariNext" }
        .joinToString("\n")

    private fun CommandResult.filterStdout(select: (String) -> String): CommandResult =
        copy(stdout = stdout.copy(text = select(stdout.text)))

    @JvmStatic
    fun filterFrameworkLog(output: String): String = buildString {
        var threadAndTag: Pair<String, String>? = null
        var remainingStackLines = 0
        for (entry in output.lineSequence()) {
            val (thread, tag, message) = logLine.matchEntire(entry)?.destructured ?: continue
            val origin = thread to tag.trim()
            if (origin.second == "StariNext") continue
            when {
                moduleMention.containsMatchIn(message) -> {
                    appendLine(entry)
                    threadAndTag = origin
                    remainingStackLines = 32
                }
                origin == threadAndTag -> {
                    val body = message.trimStart()
                    if (remainingStackLines > 0 && (body.startsWith("at ") || body.startsWith("Caused by:") ||
                        body.startsWith("java.") || body.startsWith("android.") || body.startsWith("... "))) {
                        appendLine(entry)
                        remainingStackLines--
                    } else {
                        remainingStackLines = 0
                    }
                }
            }
        }
    }
}
