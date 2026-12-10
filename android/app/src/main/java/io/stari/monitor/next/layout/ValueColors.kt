package io.stari.monitor.next.layout

import io.stari.monitor.next.protocol.Monitor
import kotlin.math.abs

internal object ValueColors {
    const val MaxRules = 12

    fun unit(id: String): String? = when (id) {
        "battery_level", "cpu", "gpu" -> "%"
        "cpu_temperature", "battery_temperature" -> "°C"
        "battery_power" -> "W"
        "battery_current" -> "A"
        "fps" -> "FPS"
        else -> null
    }

    fun tint(item: Monitor.Item, sample: Monitor.Sample?, dark: Boolean): Int? {
        if (!item.valueColorsEnabled || sample == null || !sample.value.isFinite()) return null
        if ((item.id == "cpu" || item.id == "gpu") && !sample.hasUsage) return null
        val value = if (item.id == "battery_power") abs(sample.value) else sample.value
        for (rule in item.valueColorRulesList) {
            if (rule.hasMinimum() && (value < rule.minimum || value == rule.minimum && rule.excludeMinimum)) continue
            if (rule.hasMaximum() && (value > rule.maximum || value == rule.maximum && rule.excludeMaximum)) continue
            val matchesDirection = when (rule.direction) {
                Monitor.PowerDirection.ANY_DIRECTION -> true
                Monitor.PowerDirection.CHARGING -> sample.hasBatteryCharging() && sample.batteryCharging
                Monitor.PowerDirection.DISCHARGING -> sample.hasBatteryCharging() && !sample.batteryCharging
                else -> false
            }
            if (matchesDirection) return if (dark && rule.hasDarkColor()) rule.darkColor else rule.color
        }
        return null
    }

    fun overlaps(first: Monitor.ValueColorRule, second: Monitor.ValueColorRule): Boolean =
        (first.direction == second.direction || first.direction == Monitor.PowerDirection.ANY_DIRECTION ||
            second.direction == Monitor.PowerDirection.ANY_DIRECTION) &&
            !endsBefore(first, second) && !endsBefore(second, first)

    private fun endsBefore(left: Monitor.ValueColorRule, right: Monitor.ValueColorRule): Boolean =
        left.hasMaximum() && right.hasMinimum() && (left.maximum < right.minimum ||
            left.maximum == right.minimum && (left.excludeMaximum || right.excludeMinimum))
}
