package io.stari.monitor.next.systemui

import android.graphics.PixelFormat
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager

internal class AttachedOverlay private constructor(
    private val windows: WindowManager,
    private val monitor: MonitorStrip,
    private val params: WindowManager.LayoutParams,
) : AutoCloseable {
    val detail: String get() = if (params.type == SYSTEM_UI_PANEL) "已挂载 SystemUI 面板窗口" else "已挂载悬浮窗"

    fun positionAt(offsetPx: Int) {
        if (offsetPx == params.y) return
        params.y = offsetPx
        windows.updateViewLayout(monitor, params)
    }

    override fun close() = windows.removeViewImmediate(monitor)

    companion object {
        private const val SYSTEM_UI_PANEL = 2024
        private val overlayTypes = intArrayOf(SYSTEM_UI_PANEL, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)

        fun attach(windows: WindowManager, monitor: MonitorStrip, offsetPx: Int): AttachedOverlay {
            var failure: RuntimeException? = null
            for (type in overlayTypes) {
                val params = WindowManager.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                    PixelFormat.TRANSLUCENT,
                ).apply {
                    gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                    y = offsetPx
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    fitInsetsTypes = 0
                    title = "StariM RS"
                }
                monitor.translationY = 0f
                monitor.setHostAlpha(1f)
                try {
                    windows.addView(monitor, params)
                    return AttachedOverlay(windows, monitor, params)
                } catch (error: RuntimeException) {
                    failure = error
                    try {
                        windows.removeViewImmediate(monitor)
                    } catch (_: RuntimeException) {
                        if (monitor.parent != null) throw error
                    }
                }
            }
            throw checkNotNull(failure)
        }
    }
}
