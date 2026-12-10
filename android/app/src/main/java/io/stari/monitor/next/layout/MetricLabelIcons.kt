package io.stari.monitor.next.layout

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.Base64
import io.stari.monitor.next.protocol.Monitor
import java.nio.ByteBuffer

internal object MetricLabelIcons {
    const val IMAGE_SIDE = 32
    const val DEFAULT_SIZE_DP = 10
    const val MIN_SIZE_DP = 4
    const val MAX_SIZE_DP = 40
    private const val PIXEL_COUNT = IMAGE_SIDE * IMAGE_SIDE
    private const val BYTE_COUNT = PIXEL_COUNT * Int.SIZE_BYTES
    private const val BASE64_FLAGS = Base64.URL_SAFE or Base64.NO_WRAP

    fun encode(bitmap: Bitmap): String {
        val pixels = IntArray(PIXEL_COUNT)
        bitmap.getPixels(pixels, 0, IMAGE_SIDE, 0, 0, IMAGE_SIDE, IMAGE_SIDE)
        val bytes = ByteBuffer.allocate(BYTE_COUNT)
        bytes.asIntBuffer().put(pixels)
        return Base64.encodeToString(bytes.array(), BASE64_FLAGS)
    }

    fun custom(icon: Monitor.LabelIcon): Bitmap? {
        if (icon.customArgb.length != 5464) return null
        val bytes = try { Base64.decode(icon.customArgb, BASE64_FLAGS) }
        catch (_: IllegalArgumentException) { return null }
        if (bytes.size != BYTE_COUNT) return null
        val pixels = IntArray(PIXEL_COUNT)
        ByteBuffer.wrap(bytes).asIntBuffer().get(pixels)
        return Bitmap.createBitmap(pixels, IMAGE_SIDE, IMAGE_SIDE, Bitmap.Config.ARGB_8888)
    }

    // The white line drawings are tinted to match the monitor text in SystemUI.
    @Synchronized
    fun builtin(id: String): Bitmap = builtins.getOrPut(id) { drawBuiltin(id) }

    private val builtins = mutableMapOf<String, Bitmap>()

    private fun drawBuiltin(id: String): Bitmap {
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.scale(64f / 24, 64f / 24)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 2f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        fun line(x: Int, y: Int, toX: Int, toY: Int) =
            canvas.drawLine(x.toFloat(), y.toFloat(), toX.toFloat(), toY.toFloat(), paint)
        fun rect(left: Int, top: Int, right: Int, bottom: Int, radius: Float = 2f) =
            canvas.drawRoundRect(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat(), radius, radius, paint)
        fun path(vararg points: Int) {
            val path = Path().apply {
                moveTo(points[0].toFloat(), points[1].toFloat())
                for (i in 2 until points.size step 2) lineTo(points[i].toFloat(), points[i + 1].toFloat())
            }
            canvas.drawPath(path, paint)
        }
        fun circle(x: Int, y: Int, radius: Float) = canvas.drawCircle(x.toFloat(), y.toFloat(), radius, paint)

        when (id) {
            "cpu" -> {
                rect(5, 5, 19, 19)
                rect(9, 9, 15, 15, 1f)
                for (pin in 8..16 step 4) {
                    line(pin, 2, pin, 5)
                    line(pin, 19, pin, 22)
                    line(2, pin, 5, pin)
                    line(19, pin, 22, pin)
                }
            }
            "gpu" -> {
                rect(2, 5, 21, 18)
                circle(9, 11, 3f)
                line(16, 9, 18, 9)
                line(16, 13, 18, 13)
                line(6, 18, 6, 21)
                line(11, 18, 11, 21)
            }
            "ram" -> {
                rect(2, 6, 22, 17)
                for (pin in 6..18 step 4) {
                    line(pin, 17, pin, 20)
                    line(pin, 10, pin, 13)
                }
            }
            "swap" -> {
                path(3, 8, 21, 8, 17, 4)
                path(21, 16, 3, 16, 7, 20)
            }
            "battery_temperature", "cpu_temperature" -> {
                path(9, 15, 9, 5, 11, 3, 13, 3, 15, 5, 15, 15)
                canvas.drawArc(7f, 13f, 17f, 22f, -34f, 248f, false, paint)
                line(12, 17, 12, if (id == "cpu_temperature") 8 else 12)
                line(18, 6, 21, 6)
                line(18, 10, 20, 10)
            }
            "fps" -> {
                rect(2, 4, 22, 18)
                path(5, 12, 8, 12, 10, 8, 13, 15, 15, 11, 19, 11)
                line(9, 21, 15, 21)
            }
            "battery_power" -> path(13, 2, 5, 13, 11, 13, 10, 22, 19, 10, 13, 10, 13, 2)
            "battery_voltage" -> path(4, 5, 12, 20, 20, 5)
            "battery_current" -> {
                path(4, 20, 12, 4, 20, 20)
                line(7, 14, 17, 14)
            }
            "battery_level" -> {
                rect(3, 6, 20, 18)
                line(22, 10, 22, 14)
                line(7, 10, 15, 10)
                line(7, 14, 15, 14)
            }
            "network" -> {
                path(4, 8, 8, 4, 12, 8)
                line(8, 4, 8, 20)
                path(12, 16, 16, 20, 20, 16)
                line(16, 4, 16, 20)
            }
            "time" -> {
                circle(12, 12, 9f)
                path(12, 6, 12, 12, 16, 14)
            }
            "date" -> {
                rect(3, 5, 21, 21)
                line(3, 10, 21, 10)
                line(8, 3, 8, 7)
                line(16, 3, 16, 7)
                line(8, 15, 12, 15)
            }
        }
        return bitmap
    }
}
