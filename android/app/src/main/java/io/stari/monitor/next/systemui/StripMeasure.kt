package io.stari.monitor.next.systemui

import kotlin.math.roundToInt

internal object StripMeasure {
    data class Insets(val left: Int, val right: Int)

    fun insets(width: Int?, left: Int, right: Int): Insets {
        val available = width?.let { (it - 1).coerceAtLeast(0) }
        if (available == null || left + right <= available) return Insets(left, right)
        val fittedLeft = (available.toFloat() * left / (left + right)).roundToInt()
        return Insets(fittedLeft, available - fittedLeft)
    }

    fun scale(naturalWidth: Int, visibleWidth: Int): Float =
        if (visibleWidth > 0 && naturalWidth > visibleWidth) visibleWidth.toFloat() / naturalWidth else 1f

    fun rowOffset(requested: Int, leftLimit: Int?, rightLimit: Int?): Int {
        val offset = leftLimit?.let { maxOf(requested, it) } ?: requested
        return rightLimit?.let { minOf(offset, it) } ?: offset
    }
}
