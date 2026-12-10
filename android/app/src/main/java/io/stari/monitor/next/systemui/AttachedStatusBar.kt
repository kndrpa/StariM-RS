package io.stari.monitor.next.systemui

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout

/** Positions the monitor inside a status bar while following the live anchor geometry. */
internal class AttachedStatusBar(
    private val monitor: MonitorStrip,
    private val anchor: View,
    private val container: FrameLayout,
) : AutoCloseable {
    private val location = IntArray(2)
    private var offset = 0
    private var registrationObserver: ViewTreeObserver? = null
    private val position = object : ViewTreeObserver.OnPreDrawListener {
        override fun onPreDraw(): Boolean {
            reposition()
            return true
        }
    }

    fun matches(view: View, parent: FrameLayout): Boolean =
        view === anchor && parent === container && monitor.parent === container

    fun positionAt(offsetPx: Int) {
        offset = offsetPx
        reposition()
    }

    private fun reposition() {
        val params = monitor.layoutParams as? FrameLayout.LayoutParams ?: return
        val leftMargin = -container.paddingLeft
        val rightMargin = -container.paddingRight
        if (params.leftMargin != leftMargin || params.rightMargin != rightMargin) {
            params.leftMargin = leftMargin
            params.rightMargin = rightMargin
            monitor.layoutParams = params
        }
        anchor.getLocationInWindow(location)
        val anchorTop = location[1] + anchor.paddingTop
        container.getLocationInWindow(location)
        val hostTop = location[1] + container.paddingTop
        var alpha = if (anchor.isShown) 1f else 0f
        var view: View? = anchor
        while (view != null && view !== container) {
            alpha *= view.alpha
            view = view.parent as? View
        }
        monitor.setHostAlpha(alpha)
        monitor.translationY = (anchorTop - hostTop + offset).toFloat()
    }

    override fun close() {
        registrationObserver?.let { registered ->
            val observer = if (registered.isAlive) registered else container.viewTreeObserver
            if (observer.isAlive) observer.removeOnPreDrawListener(position)
        }
        registrationObserver = null
        if (monitor.parent === container) container.removeView(monitor)
    }

    fun attach() {
        // Some SystemUI root views require their own FrameLayout.LayoutParams subclass.
        container.addView(monitor, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        val params = monitor.layoutParams as FrameLayout.LayoutParams
        params.gravity = Gravity.TOP or Gravity.LEFT
        monitor.layoutParams = params
        registrationObserver = container.viewTreeObserver.also { it.addOnPreDrawListener(position) }
    }

    companion object {
        fun anchor(root: View): View {
            val id = root.resources.getIdentifier("status_bar", "id", "com.android.systemui")
            return if (id == 0) root else (root.findViewById<View>(id) as? FrameLayout ?: root)
        }

        fun container(anchor: View): FrameLayout? {
            var container: FrameLayout? = null
            var current: View? = anchor
            while (current != null) {
                if (current is FrameLayout) container = current
                current = current.parent as? View
            }
            return container
        }
    }
}
