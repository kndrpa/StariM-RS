package io.stari.monitor.next.systemui

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import io.stari.monitor.next.protocol.Monitor
import kotlin.math.roundToInt

@Composable
internal fun AppPreviewStrip(
    config: Monitor.Configuration, profile: Monitor.DisplayProfile, tint: Int,
    samples: Map<String, Monitor.Sample>, modifier: Modifier = Modifier
) {
    AndroidView(factory = ::PreviewSurface, modifier = modifier,
        update = { it.render(config, profile, tint, samples) })
}

private class PreviewSurface(context: Context) : FrameLayout(context) {
    private val strip = MonitorStrip(context)
    private var appliedConfig: Monitor.Configuration? = null
    private var appliedProfile: Monitor.DisplayProfile? = null
    private var appliedTint: Int? = null
    private var showClock = false
    private val clockTick = Runnable { strip.updateClock(); scheduleClock() }

    init {
        clipChildren = false
        clipToPadding = false
        addView(strip, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP))
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        scheduleClock()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(clockTick)
        super.onDetachedFromWindow()
    }

    private fun scheduleClock() {
        removeCallbacks(clockTick)
        if (showClock && isAttachedToWindow && windowVisibility == View.VISIBLE) {
            postDelayed(clockTick, 1000 - System.currentTimeMillis() % 1000)
        }
    }

    fun render(config: Monitor.Configuration, profile: Monitor.DisplayProfile, tint: Int, samples: Map<String, Monitor.Sample>) {
        if (appliedConfig != config || appliedProfile != profile) {
            val density = resources.displayMetrics.density
            strip.configure(config, profile)
            strip.translationY = (profile.offsetYDp * density).roundToInt().toFloat()
            appliedConfig = config
            appliedProfile = profile
            val clockVisible = profile.itemsList.any { it.enabled && (it.id == "time" || it.id == "date") }
            if (showClock != clockVisible) {
                showClock = clockVisible
                scheduleClock()
            }
        }
        if (appliedTint != tint) {
            strip.tint(tint)
            appliedTint = tint
        }
        strip.update(samples, true)
    }
}
