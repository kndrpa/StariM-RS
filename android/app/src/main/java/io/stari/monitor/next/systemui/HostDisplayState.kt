package io.stari.monitor.next.systemui

import io.stari.monitor.next.layout.DisplayProfiles
import io.stari.monitor.next.protocol.Monitor

internal class HostDisplayState private constructor(
    val configuration: Monitor.Configuration,
    private val landscape: Boolean,
    val activeProfile: Monitor.DisplayProfile,
    private val charging: Boolean,
) {
    var renderedProfile: Monitor.DisplayProfile = activeProfile
        private set
    val mode: String get() = configuration.displayMode
    val expectedItems by lazy { DisplayProfiles.renderableItems(configuration, activeProfile).map { it.id } }
    private val hasContent = DisplayProfiles.hasVisibleItems(configuration, activeProfile)
    val subscription: Monitor.Subscription = Monitor.Subscription.newBuilder().setActive(true).setLeaseMs(30_000).apply {
        val sampledItems = DisplayProfiles.sampledItems(activeProfile)
        for (item in configuration.itemsList) {
            if (item.id in sampledItems) {
                addDemands(Monitor.Demand.newBuilder().setMetricId(item.id).setIntervalMs(item.intervalMs))
            }
        }
    }.build()

    fun updatePreview(preview: Monitor.LayoutPreview?) {
        renderedProfile = if (preview != null && preview.landscape == landscape) {
            DisplayProfiles.resolveCharging(configuration, preview.profile, charging)
        } else activeProfile
    }

    fun hiddenReason(interactive: Boolean): String? = when {
        !configuration.enabled -> "显示已关闭"
        landscape && !configuration.showLandscape -> "当前屏幕方向已隐藏"
        !landscape && !configuration.showPortrait -> "当前屏幕方向已隐藏"
        !configuration.showScreenOff && !interactive -> "屏幕关闭，采样已释放"
        !hasContent -> "没有可见指标"
        else -> null
    }

    companion object {
        fun resolve(
            config: Monitor.Configuration,
            preview: Monitor.LayoutPreview?,
            landscape: Boolean,
            charging: Boolean,
        ): HostDisplayState {
            val active = DisplayProfiles.resolveCharging(config, DisplayProfiles.stored(config, landscape), charging)
            return HostDisplayState(config, landscape, active, charging).apply { updatePreview(preview) }
        }
    }
}
