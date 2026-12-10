package io.stari.monitor.next.layout

import android.graphics.Color
import androidx.core.graphics.ColorUtils
import io.stari.monitor.next.protocol.Monitor

internal object MonitorBackplates {
    val defaults: Monitor.MonitorBackplate = Monitor.MonitorBackplate.newBuilder()
        .setColor(0x80000000.toInt()).setHorizontalPaddingDp(4).setVerticalPaddingDp(2)
        .setCornerRadiusDp(4).build()

    fun of(profile: Monitor.DisplayProfile): Monitor.MonitorBackplate =
        if (profile.hasBackplate()) profile.backplate else defaults

    fun of(item: Monitor.ItemLayout): Monitor.MonitorBackplate =
        if (item.hasFreeBackplate()) item.freeBackplate else defaults

    // Earlier profiles used zero dimensions to select automatic sizing.
    fun autoSize(plate: Monitor.MonitorBackplate): Boolean =
        if (plate.hasAutoSize()) plate.autoSize else plate.widthDp == 0 && plate.heightDp == 0

    fun automaticTextColor(plateColor: Int): Int {
        val opaque = plateColor or Color.BLACK
        return if (ColorUtils.calculateLuminance(opaque) >= 0.179) Color.BLACK else Color.WHITE
    }

    fun customTextColor(plate: Monitor.MonitorBackplate): Int =
        if (plate.hasTextColor()) plate.textColor else automaticTextColor(plate.color)

    fun textColor(plate: Monitor.MonitorBackplate): Int =
        if (plate.customTextColor) customTextColor(plate) else automaticTextColor(plate.color)
}
