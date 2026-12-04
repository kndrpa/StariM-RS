package io.stari.monitor.next.diagnostics

import io.stari.monitor.next.BuildConfig
import io.stari.monitor.next.data.ConnectionStatus
import io.stari.monitor.next.data.MonitorState
import io.stari.monitor.next.protocol.Monitor
import io.stari.monitor.next.ui.MetricFormat
import io.stari.monitor.next.ui.Metrics

internal class DiagnosticSnapshot(
    val state: MonitorState,
    val connection: ConnectionStatus,
    val now: Long,
    val previewEnabled: Boolean,
) {
    val backend = state.snapshot
    val host = state.host
    private val items by lazy { backend?.config?.itemsList.orEmpty().associateBy { it.id } }
    val lastReceivedAge = age(state.receivedAt)
    val hostAge = host?.let { age(it.boottimeMs) }
    val hostStatus = HostStatus.resolve(host, connection.connected, now)
    val fpsMode = backend?.config?.fpsSource?.let(Metrics::fpsSourceName) ?: "未读取"
    val configNotice = when (backend?.configNotice) {
        "recovered_previous" -> "当前配置损坏，已恢复最近有效的监视器配置"
        "restored_checkpoint" -> "已恢复上一次监视器配置"
        "checkpoint_invalid" -> "上一次监视器配置已损坏，当前配置仍可使用"
        else -> null
    }
    val fps = reading(state.samples["fps"])
    val display = host?.takeIf { it.hasDisplay() }?.display
    val displayedFps = reading(display?.takeIf { it.hasDisplayedFps() }?.displayedFps,
        historical = !hostStatus.current)
    val systemUiFps = reading(
        host?.takeIf { it.hasFps() }?.fps,
        historical = !hostStatus.current,
        intervalMs = 1000,
    )
    val systemUiFpsLabel = when (systemUiFps.source?.substringBefore(':')) {
        "framework.task" -> "系统任务回调"
        "framework.foreground" -> "前台任务识别"
        "panel" -> "屏幕节奏"
        else -> "SystemUI 探测"
    }
    val foreground = host?.takeIf { it.hasForeground() }?.foreground?.takeIf { it.packageName.isNotBlank() }
    val displayMissingItems = display?.let { report ->
        report.expectedItemsList.filterNot { it in report.displayedItemsList }
    }.orEmpty()
    val canUseAutomaticFps: Boolean
        get() {
            if (previewEnabled || !hostStatus.current || backend?.hostFpsRequested != true) return false
            if (fps.quality != Monitor.Quality.UNAVAILABLE && fps.quality != Monitor.Quality.ERROR) return false
            val mode = backend.config.fpsSource
            val selectedSource = when (mode) {
                "task" -> "framework.task"
                "timestats" -> "surfaceflinger.timestats"
                "fpsgo" -> "mtk.fpsgo"
                else -> return false
            }
            val sample = fps.sample ?: return false
            if (!MetricFormat.isCurrent(sample, items["fps"]?.intervalMs ?: 1_000, now)) return false
            val source = fps.source?.substringBefore(':')
            return source == selectedSource || (source == null && mode == "fpsgo" &&
                sample.detail == "No readable FPSGO source")
        }

    fun age(boottimeMs: Long): Long? = (now - boottimeMs).takeIf { boottimeMs in 1..now }

    fun reading(sample: Monitor.Sample?, historical: Boolean = false,
        intervalMs: Int = items[sample?.metricId]?.intervalMs ?: 1000): DiagnosticReading {
        val reported = sample?.quality
        val quality = when {
            sample == null -> null
            reported == Monitor.Quality.VALID && (!connection.connected || historical) -> Monitor.Quality.STALE
            else -> MetricFormat.quality(sample, intervalMs, now)
        }
        val value = sample?.takeIf { reported == Monitor.Quality.VALID || reported == Monitor.Quality.STALE }?.let {
            if (it.metricId == "cpu" || it.metricId == "gpu") {
                buildList {
                    if (it.hasUsage && it.value.isFinite()) add("${MetricFormat.number(it.value, 2)}%")
                    if (MetricFormat.hasFrequency(it)) {
                        val low = MetricFormat.number(it.minimum, 0)
                        val high = MetricFormat.number(it.maximum, 0)
                        add(if (low == high) "$high MHz" else "$low–$high MHz")
                    }
                }.joinToString(" · ").ifEmpty { null }
            } else it.value.takeIf(Double::isFinite)?.let { number ->
                val unit = if (it.metricId == "fps") {
                    if (it.source.startsWith("panel", ignoreCase = true)) "fps（屏幕节奏）" else "fps"
                } else it.unit
                "${MetricFormat.number(number, 2)} $unit".trimEnd()
            }
        }
        val effective = if (quality == Monitor.Quality.VALID && value == null) Monitor.Quality.ERROR else quality
        return DiagnosticReading(sample, effective, MetricFormat.age(sample, now), value)
    }

    fun summary(device: String, moduleStatus: String? = null): String = buildString {
        appendLine("StariM RS ${BuildConfig.VERSION_NAME}")
        appendLine("设备：$device")
        appendLine("Root 后端：${connection.message}")
        moduleStatus?.let { appendLine("SystemUI 模块：$it") }
        appendLine("监视条：${hostStatus.label}${host?.mode?.takeIf(String::isNotBlank)?.let { " · ${displayModeName(it)}" }.orEmpty()}")
        display?.let {
            appendLine("显示：${displayContext(it)} · 已显示 ${metricNames(it.displayedItemsList)}")
            if (displayMissingItems.isNotEmpty()) appendLine("未显示项目：${metricNames(displayMissingItems)}")
        }
        if (previewEnabled) appendLine("应用内预览已开启 · 下列为实际采样状态")
        if (backend != null) {
            appendLine("后端：${backend.backendVersion} / 协议 ${backend.protocolVersion}")
            configNotice?.let(::appendLine)
            appendLine("帧率设置：$fpsMode")
            foreground?.let { appendLine("前台任务：${it.activity.ifBlank { it.packageName }} #${it.taskId}") }
            appendLine("帧率读数：${fps.description}${fps.source?.let { " · $it" }.orEmpty()}")
            if (fps.quality != Monitor.Quality.VALID) fps.detail?.let(::appendLine)
            if (displayedFps.sample != null) appendLine("监视条帧率：${displayedFps.description}")
            if (host?.hasFps() == true && systemUiFps.sample != fps.sample?.let {
                    if (it.hasValidThroughBoottimeMs()) it.toBuilder().clearValidThroughBoottimeMs().build() else it
                }) {
                appendLine("$systemUiFpsLabel：${systemUiFps.description}")
                if (systemUiFps.quality != Monitor.Quality.VALID) systemUiFps.detail?.let(::appendLine)
            }
            val gpu = reading(state.samples["gpu"])
            val gpuSource = gpu.source ?: backend.capabilitiesList.firstOrNull { it.metricId == "gpu" }?.source?.takeIf(String::isNotBlank)
            appendLine("GPU：${gpu.description}${gpuSource?.let { " · $it" }.orEmpty()}")
        }
    }
}

internal enum class HostStatus(val label: String) {
    UNREACHABLE("等待 Root 连接"), WAITING("等待宿主报告"), STALE("宿主报告已过期"),
    VERSION_MISMATCH("宿主版本不同"), ATTACHED("已挂载"), HIDDEN("未挂载"),
    ;

    val current: Boolean get() = this == ATTACHED || this == HIDDEN

    companion object {
        const val MAX_AGE_MS = 30_000L

        fun resolve(report: Monitor.HostReport?, connected: Boolean, now: Long): HostStatus = when {
            report == null -> if (connected) WAITING else UNREACHABLE
            !connected || report.boottimeMs !in 1..now || now - report.boottimeMs > MAX_AGE_MS -> STALE
            report.version != "${BuildConfig.VERSION_NAME}+${BuildConfig.VERSION_CODE}" -> VERSION_MISMATCH
            report.attached -> ATTACHED
            else -> HIDDEN
        }
    }
}

internal data class DiagnosticReading(
    val sample: Monitor.Sample?,
    val quality: Monitor.Quality?,
    val age: Long?,
    val value: String?,
) {
    val status: String get() = when (quality) {
        null -> "暂无样本"
        Monitor.Quality.VALID -> "有效"
        Monitor.Quality.STALE -> "已过期"
        Monitor.Quality.WARMING_UP -> "预热中"
        Monitor.Quality.ERROR -> "读取失败"
        else -> "暂不可用"
    }
    val description: String get() = if (value == null) status else "$status · $value"
    val source: String? get() = sample?.source?.takeIf(String::isNotBlank)
    val detail: String? get() = sample?.detail?.takeIf(String::isNotBlank)?.let { detail ->
        when (detail) {
            "FPSGO has no currentFPS row for the foreground app" -> "FPSGO 暂无当前应用的帧率记录"
            "FPSGO has conflicting currentFPS rows for the foreground app" -> "FPSGO 有多条读数，暂时无法确认当前应用帧率"
            "FPSGO table has an unrecognized header" -> "FPSGO 节点可读，表头格式暂不支持"
            "No readable FPSGO source" -> "未找到可读取的 FPSGO 数据源"
            "No matching foreground layers in SurfaceFlinger TimeStats (up to 128 layers)" -> "系统统计未找到当前应用的图层"
            "No new presents between two readings of the foreground window" -> "两次读取之间，当前窗口没有呈现新帧"
            else -> detail
        }
    }
}

internal fun metricNames(ids: List<String>): String = ids.joinToString("、", transform = Metrics::name).ifEmpty { "无" }

internal fun displayContext(report: Monitor.DisplayReport): String = listOf(
    if (report.landscape) "横屏" else "竖屏",
    if (report.charging) "充电中" else "未充电",
    if (report.interactive) "亮屏" else "休眠",
).joinToString(" · ")

internal fun displayModeName(mode: String): String = when (mode) {
    "overlay" -> "悬浮窗"
    "status_bar" -> "状态栏"
    else -> mode.ifBlank { "未知" }
}
