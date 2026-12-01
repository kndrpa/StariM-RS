package io.stari.monitor.next.layout

import io.stari.monitor.next.protocol.Monitor

internal fun Monitor.Configuration.customTextColor(dark: Boolean): Int? {
    return if (dark) textColors.dark.takeIf { textColors.hasDark() }
    else textColors.light.takeIf { textColors.hasLight() }
}
