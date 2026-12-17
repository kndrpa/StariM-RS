package io.stari.monitor.next.diagnostics

import android.content.SharedPreferences
import androidx.core.content.edit
import io.stari.monitor.next.protocol.Monitor

internal data class RecordingSettings(
    val detailedMinutes: Int = 6,
    val fpsSeconds: Int = 30,
    val content: RecordingContent = RecordingContent.PASSIVE,
) {
    fun options(detailed: Boolean): Monitor.CaptureOptions = Monitor.CaptureOptions.newBuilder()
        .setDurationSeconds(if (detailed) detailedMinutes * 60 else fpsSeconds)
        .setContent(if (detailed) content.wire else RecordingContent.FPS.wire)
        .build()

    fun save(preferences: SharedPreferences) {
        preferences.edit {
            putInt("detailed_minutes", detailedMinutes)
            putInt("fps_seconds", fpsSeconds)
            putString("recording_content_v2", content.name)
        }
    }

    companion object {
        val detailedMinutesRange = 1..30
        val fpsSecondsRange = 10..600

        fun read(preferences: SharedPreferences): RecordingSettings {
            val defaults = RecordingSettings()
            return RecordingSettings(
                preferences.getInt("detailed_minutes", defaults.detailedMinutes)
                    .takeIf { it in detailedMinutesRange } ?: defaults.detailedMinutes,
                preferences.getInt("fps_seconds", defaults.fpsSeconds)
                    .takeIf { it in fpsSecondsRange } ?: defaults.fpsSeconds,
                RecordingContent.entries.firstOrNull {
                    it.name == preferences.getString("recording_content_v2", null)
                } ?: defaults.content,
            )
        }
    }
}

internal enum class RecordingContent(val label: String, val wire: Monitor.CaptureContent) {
    PASSIVE("日常性能", Monitor.CaptureContent.CAPTURE_PASSIVE),
    ALL("硬件和多路帧率", Monitor.CaptureContent.CAPTURE_ALL),
    FPS("多路帧率对照", Monitor.CaptureContent.CAPTURE_FPS_ONLY),
    HARDWARE("仅硬件", Monitor.CaptureContent.CAPTURE_HARDWARE_ONLY);

    companion object {
        fun fromWire(wire: Monitor.CaptureContent) = entries.firstOrNull { it.wire == wire } ?: ALL
    }
}
