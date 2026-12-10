package io.stari.monitor.next.systemui

import io.stari.monitor.next.layout.DisplayProfiles
import io.stari.monitor.next.layout.DisplaySlot
import io.stari.monitor.next.protocol.Monitor

internal class HostDisplayState private constructor(
    val configuration: Monitor.Configuration,
    val slot: DisplaySlot,
    val activeProfile: Monitor.DisplayProfile,
    private val charging: Boolean,
    private val panelHidden: Boolean,
) {
    var renderedProfile: Monitor.DisplayProfile = activeProfile
        private set
    val mode: String get() = configuration.displayMode
    val expectedItems by lazy {
        if (panelHidden) emptyList() else DisplayProfiles.renderableItems(configuration, activeProfile).map { it.id }
    }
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
        renderedProfile = if (preview != null && slot.activeLayout.matches(preview)) {
            DisplayProfiles.resolveCharging(configuration, preview.profile, charging)
        } else activeProfile
    }

    fun hiddenReason(interactive: Boolean): String? = when {
        !configuration.enabled -> "显示已关闭"
        slot.landscape && !configuration.showLandscape -> "当前屏幕方向已隐藏"
        !slot.landscape && !configuration.showPortrait -> "当前屏幕方向已隐藏"
        !configuration.showScreenOff && !interactive -> "屏幕关闭，采样已释放"
        panelHidden -> "${slot.label} 已隐藏监视条"
        !hasContent -> "没有可见指标"
        else -> null
    }

    companion object {
        fun resolve(
            config: Monitor.Configuration,
            preview: Monitor.LayoutPreview?,
            landscape: Boolean,
            charging: Boolean,
            scene: Monitor.PanelScene = Monitor.PanelScene.NORMAL,
        ): HostDisplayState {
            val slot = DisplaySlot(landscape, scene)
            val layout = slot.activeLayout
            val active = DisplayProfiles.resolveCharging(config, DisplayProfiles.stored(config, layout), charging)
            val panelHidden = DisplayProfiles.panel(config, layout).mode == Monitor.PanelMode.HIDDEN
            return HostDisplayState(config, slot, active, charging, panelHidden).apply { updatePreview(preview) }
        }
    }
}
