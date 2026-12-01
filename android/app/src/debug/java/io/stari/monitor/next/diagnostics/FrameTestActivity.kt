package io.stari.monitor.next.diagnostics

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.util.Log
import android.view.Choreographer
import android.view.View
import android.widget.Button
import android.widget.LinearLayout

/** Debug-only workload with known draw rates for comparing FPS sources. */
class FrameTestActivity : Activity() {
    private lateinit var canvas: FrameCanvas

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        canvas = FrameCanvas(this)
        val controls = LinearLayout(this)
        for ((label, rate) in listOf("暂停" to 0, "30 FPS" to 30, "60 FPS" to 60, "90 FPS" to 90)) {
            controls.addView(Button(this).apply {
                text = label
                setOnClickListener { canvas.setTarget(rate) }
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(controls)
            addView(canvas, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f,
            ))
        })
        canvas.setTarget(intent.getIntExtra("fps", 0).takeIf { it in setOf(0, 30, 60, 90) } ?: 0)
    }

    override fun onResume() {
        super.onResume()
        canvas.setRunning(true)
    }

    override fun onPause() {
        canvas.setRunning(false)
        super.onPause()
    }

    private class FrameCanvas(context: Context) : View(context), Choreographer.FrameCallback {
        private val clock = Choreographer.getInstance()
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(52, 189, 147) }
        private var target = 0
        private var running = false
        private var nextDrawNs = 0L
        private var windowStartNs = 0L
        private var requested = 0
        private var drawn = 0
        private var frameNumber = 0L

        fun setTarget(value: Int) {
            if (target == value) return
            target = value
            resetSchedule()
        }

        fun setRunning(active: Boolean) {
            running = active
            resetSchedule()
        }

        private fun resetSchedule() {
            clock.removeFrameCallback(this)
            nextDrawNs = 0L
            windowStartNs = 0L
            requested = 0
            drawn = 0
            Log.i(TAG, "target=" + target + " running=" + running)
            if (running && target > 0) clock.postFrameCallback(this)
        }

        override fun doFrame(frameTimeNanos: Long) {
            if (!running || target == 0) return
            if (windowStartNs == 0L) windowStartNs = frameTimeNanos
            val interval = 1_000_000_000L / target
            if (nextDrawNs == 0L || frameTimeNanos + 500_000 >= nextDrawNs) {
                nextDrawNs = if (nextDrawNs == 0L) frameTimeNanos + interval
                else (nextDrawNs + interval).coerceAtLeast(frameTimeNanos + 500_000)
                requested++
                invalidate()
            }
            val elapsed = frameTimeNanos - windowStartNs
            if (elapsed >= 1_000_000_000L) {
                Log.i(TAG, "target=" + target + " elapsedNs=" + elapsed +
                    " invalidations=" + requested + " drawCalls=" + drawn +
                    " frameTimeNs=" + frameTimeNanos)
                windowStartNs = frameTimeNanos
                requested = 0
                drawn = 0
            }
            clock.postFrameCallback(this)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            canvas.drawColor(Color.rgb(22, 25, 33))
            if (running && target > 0) {
                drawn++
                frameNumber++
            }
            val radius = width / 13f
            val track = (width - radius * 2f).coerceAtLeast(0f)
            val x = radius + (frameNumber % 120) / 119f * track
            canvas.drawCircle(x, height / 2f, radius, paint)
        }
    }

    companion object {
        private const val TAG = "StariFrameTest"
    }
}
