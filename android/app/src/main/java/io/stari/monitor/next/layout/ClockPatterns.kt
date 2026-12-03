package io.stari.monitor.next.layout

import io.stari.monitor.next.protocol.Monitor
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal object ClockPatterns {
    private const val ALLOWED = "HhKkmsa :.-/时分秒時"
    private const val TIME_FIELDS = "HhKkms"

    fun isValid(pattern: String): Boolean = pattern.isEmpty() ||
        (pattern.length <= 32 && pattern.any { it in TIME_FIELDS } && pattern.all { it in ALLOWED })

    fun builtIn(config: Monitor.Configuration): String =
        (if (config.clock24H) "HH:mm" else "hh:mm") +
            (if (config.clockSeconds) ":ss" else "") + (if (config.clock24H) "" else " a")

    fun pattern(config: Monitor.Configuration): String =
        config.clockPattern.takeIf { it.isNotEmpty() && isValid(it) } ?: builtIn(config)

    fun preview(pattern: String, time: Date): String =
        SimpleDateFormat(pattern, Locale.getDefault()).format(time)
}
