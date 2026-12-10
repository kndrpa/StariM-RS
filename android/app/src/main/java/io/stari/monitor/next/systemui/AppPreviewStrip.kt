package io.stari.monitor.next.systemui

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import io.stari.monitor.next.protocol.Monitor
import kotlin.math.roundToInt

@Composable
internal fun AppPreviewStrip(
    config: Monitor.Configuration, profile: Monitor.DisplayProfile, tint: Int, dark: Boolean,
    samples: State<Map<String, Monitor.Sample>>?, modifier: Modifier = Modifier, freePositioned: Boolean = false,
) {
    AndroidView(factory = { PreviewSurface(it, freePositioned) }, modifier = modifier,
        update = { it.render(config, profile, tint, dark, samples?.value.orEmpty()) })
}

private class PreviewSurface(context: Context, private val freePositioned: Boolean) : FrameLayout(context) {
    private val strip = MonitorStrip(context, freePositioned)
    private var appliedProfile: Monitor.DisplayProfile? = null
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

    fun render(config: Monitor.Configuration, profile: Monitor.DisplayProfile, tint: Int, dark: Boolean, samples: Map<String, Monitor.Sample>) {
        strip.configure(config, profile)
        if (!freePositioned) strip.translationY = (profile.offsetYDp * resources.displayMetrics.density).roundToInt().toFloat()
        if (appliedProfile != profile) {
            appliedProfile = profile
            val clockVisible = strip.displayedItems().any { it == "time" || it == "date" }
            if (showClock != clockVisible) {
                showClock = clockVisible
                scheduleClock()
            }
        }
        strip.tint(tint, darkTheme = dark)
        strip.update(samples, true)
    }
}
