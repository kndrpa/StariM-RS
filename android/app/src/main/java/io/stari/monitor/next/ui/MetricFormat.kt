package io.stari.monitor.next.ui

import io.stari.monitor.next.protocol.Monitor
import java.util.Locale
import kotlin.math.abs

/** Shared by the app and the SystemUI renderer. Callers decide how to display stale readings. */
object MetricFormat {
    private const val KIB = 1024.0
    private const val MIB = KIB * 1024

    fun age(sample: Monitor.Sample?, now: Long): Long? =
        sample?.let { ageMs(it.boottimeMs, now).takeIf { age -> age >= 0 } }

    private fun ageMs(boottimeMs: Long, now: Long): Long =
        if (boottimeMs in 1..now) now - boottimeMs else -1

    fun quality(sample: Monitor.Sample?, intervalMs: Int, now: Long): Monitor.Quality {
        if (sample == null) return Monitor.Quality.UNAVAILABLE
        val reported = sample.quality
        if (reported != Monitor.Quality.VALID) return reported
        return if (isCurrent(sample, intervalMs, now)) Monitor.Quality.VALID else Monitor.Quality.STALE
    }

    fun isCurrent(sample: Monitor.Sample, intervalMs: Int, now: Long): Boolean {
        val age = ageMs(sample.boottimeMs, now)
        if (age < 0) return false
        if (sample.hasValidThroughBoottimeMs()) return now <= sample.validThroughBoottimeMs
        val limit = if (sample.metricId == "fps") maxOf(3_000L, intervalMs + 2_000L)
            else maxOf(5_000L, intervalMs * 3L)
        return age <= limit
    }

    fun number(value: Double, mode: Int): String {
        val digits = when (mode) {
            in Int.MIN_VALUE..2 -> mode.coerceAtLeast(0)
            3 -> if (abs(value) < 10) 2 else 1
            4 -> if (abs(value) < 10) 2 else 0
            6 -> if (value < 100) 1 else 0
            else -> if (abs(value) < 10) 1 else 0
        }
        return String.format(Locale.ROOT, "%.${digits}f", value)
    }

    fun usage(item: Monitor.Item, sample: Monitor.Sample, placeholder: String): String =
        if (sample.hasUsage && sample.value.isFinite()) number(sample.value, item.decimals) + suffix(item)
        else placeholder

    fun suffix(item: Monitor.Item, default: String = item.unit): String =
        if (item.hasUnitSuffix()) item.unitSuffix else default

    fun frequencySuffix(item: Monitor.Item, unit: String = "MHz"): String =
        if (item.hasFrequencyUnitSuffix()) item.frequencyUnitSuffix else unit

    fun networkSuffix(item: Monitor.Item, baseUnit: String): String =
        baseUnit + suffix(item, "/s")

    fun hasFrequency(sample: Monitor.Sample?): Boolean =
        sample != null && sample.hasFrequency && sample.minimum.isFinite() && sample.maximum.isFinite()

    fun value(item: Monitor.Item, sample: Monitor.Sample, placeholder: String): String {
        val value = sample.value
        if (!value.isFinite()) return placeholder
        return when (item.id) {
            "network" -> {
                val tx = if (sample.valuesCount > 0 && sample.getValues(0).isFinite()) {
                    rate(sample.getValues(0), item)
                } else placeholder
                "↓${rate(value, item)} ↑$tx"
            }
            "fps" -> number(value, item.decimals) + suffix(item, "")
            else -> {
                val unit = item.unit.ifEmpty { sample.unit }
                val scaled = if (unit == "mA" || unit == "mV") value * 1000 else value
                val sign = if (scaled > 0 && (item.id == "battery_current" || item.id == "battery_power")) "+" else ""
                "$sign${number(scaled, item.decimals)}${suffix(item, unit)}"
            }
        }
    }

    private fun rate(bytes: Double, item: Monitor.Item): String {
        val unit = when (item.unit) {
            "B/s", "KB/s", "MB/s" -> item.unit
            else -> when {
                abs(bytes) >= MIB -> "MB/s"
                abs(bytes) >= KIB -> "KB/s"
                else -> "B/s"
            }
        }
        val divisor = when (unit) {
            "MB/s" -> MIB
            "KB/s" -> KIB
            else -> 1.0
        }
        return "${number(bytes / divisor, item.decimals)} ${networkSuffix(item, unit.substringBefore('/'))}"
    }
}
