package io.stari.monitor.next.layout

import io.stari.monitor.next.protocol.Monitor

internal data class DisplaySlot(val landscape: Boolean, val scene: Monitor.PanelScene = Monitor.PanelScene.NORMAL) {
    val isPanel: Boolean get() = scene != Monitor.PanelScene.NORMAL
    val label: String get() = (if (landscape) "横屏" else "竖屏") + " · " + when (scene) {
        Monitor.PanelScene.NOTIFICATIONS -> "通知中心"
        Monitor.PanelScene.CONTROLS -> "控制中心"
        else -> "普通"
    }

    fun matches(preview: Monitor.LayoutPreview) = preview.landscape == landscape && preview.scene == scene

    // Keep the saved controls layout while its separate setting is paused.
    val activeLayout: DisplaySlot get() = if (scene == Monitor.PanelScene.CONTROLS) DisplaySlot(landscape) else this

    companion object {
        val editableScenes = listOf(Monitor.PanelScene.NORMAL, Monitor.PanelScene.NOTIFICATIONS)
        val editableSlots = listOf(false, true).flatMap { landscape -> editableScenes.map { DisplaySlot(landscape, it) } }
    }
}

object DisplayProfiles {
    const val MAX_TEXT_SHADOW_STRENGTH = 500

    fun textShadow(config: Monitor.Configuration, profile: Monitor.DisplayProfile): Boolean =
        if (profile.hasTextShadow()) profile.textShadow else config.displayMode == "overlay"

    fun textShadowStrength(profile: Monitor.DisplayProfile): Int =
        if (profile.hasTextShadowStrength()) profile.textShadowStrength else 100

    fun showsTextLabel(item: Monitor.Item, layout: Monitor.ItemLayout): Boolean =
        if (layout.hasShowTextLabel()) layout.showTextLabel else !item.hideTextLabel

    fun showsIconLabel(item: Monitor.Item, layout: Monitor.ItemLayout): Boolean =
        if (layout.hasShowIconLabel()) layout.showIconLabel else item.labelIcon.enabled

    fun labelText(item: Monitor.Item, layout: Monitor.ItemLayout): String? {
        if (!showsTextLabel(item, layout) || item.label.isBlank()) return null
        return item.label + when (item.labelSeparator) {
            1 -> " "
            2 -> ""
            else -> ":"
        }
    }

    fun sampledItems(profile: Monitor.DisplayProfile): Set<String> = buildSet {
        for (item in profile.itemsList) {
            if (!item.enabled) continue
            val sampled = when (item.id) {
                "time", "date" -> false
                "cpu", "gpu" -> item.showBar || item.showUsage || item.showFrequency
                else -> true
            }
            if (sampled) add(item.id)
        }
    }

    private val defaultRow = Monitor.Row.newBuilder().setItemSpacingDp(2f).setItemsPerRow(7).build()

    fun rowStyle(profile: Monitor.DisplayProfile, index: Int): Monitor.Row =
        profile.rowsList.getOrNull(index) ?: defaultRow

    fun rowLimit(profile: Monitor.DisplayProfile, index: Int): Int =
        rowStyle(profile, index).itemsPerRow

    fun displayRows(config: Monitor.Configuration, profile: Monitor.DisplayProfile): List<List<Monitor.ItemLayout>> {
        val items = renderableItems(config, profile).filterNot { it.freePositioned }
        return buildList {
            var start = 0
            while (start < items.size) {
                val end = minOf(start + rowLimit(profile, size), items.size)
                add(items.subList(start, end))
                start = end
            }
        }
    }

    internal fun hasVisibleItems(config: Monitor.Configuration, profile: Monitor.DisplayProfile): Boolean {
        val configured = config.itemsList.associateBy { it.id }
        return profile.itemsList.any { layout -> isRenderable(configured[layout.id], layout) }
    }

    internal fun freeItems(config: Monitor.Configuration, profile: Monitor.DisplayProfile): List<Monitor.ItemLayout> {
        val layouts = profile.itemsList.filter { it.freePositioned }.associateBy { it.id }
        return config.itemsList.mapNotNull { item -> layouts[item.id]?.takeIf { isRenderable(item, it) } }
    }

    internal fun renderableItems(config: Monitor.Configuration, profile: Monitor.DisplayProfile): List<Monitor.ItemLayout> {
        val configured = config.itemsList.associateBy { it.id }
        return profile.itemsList.filter { layout ->
            isRenderable(configured[layout.id], layout)
        }.sortedBy { it.order }
    }

    private fun isRenderable(item: Monitor.Item?, layout: Monitor.ItemLayout): Boolean {
        if (item == null || !layout.enabled) return false
        if (item.id != "cpu" && item.id != "gpu") return true
        return (showsTextLabel(item, layout) && item.label.isNotBlank()) || showsIconLabel(item, layout) ||
            layout.showBar || layout.showUsage || layout.showFrequency
    }

    fun resolveCharging(config: Monitor.Configuration, profile: Monitor.DisplayProfile, charging: Boolean): Monitor.DisplayProfile {
        if (profile.itemsList.none { it.enabled && it.chargingOnly }) return profile
        val items = renderableItems(config, profile)
        val normal = items.filterNot { it.chargingOnly }.associateBy { it.id }
        if (!charging) return profile.toBuilder().clearItems().addAllItems(normal.values).build()

        val replaced = mutableSetOf<String>()
        val incoming = items.filter { it.chargingOnly }.map { item ->
            val target = normal[item.chargingReplaces]?.takeUnless { item.freePositioned || it.freePositioned }
            if (target != null && replaced.add(target.id)) item.toBuilder().setOrder(target.order).build() else item
        }
        return profile.toBuilder().clearItems()
            .addAllItems((normal.values.filterNot { it.id in replaced } + incoming).sortedBy { it.order })
            .build()
    }

    fun stored(config: Monitor.Configuration, landscape: Boolean): Monitor.DisplayProfile =
        if (landscape) config.landscapeProfile else config.portraitProfile

    internal fun panel(config: Monitor.Configuration, slot: DisplaySlot): Monitor.PanelLayout = when (slot.scene) {
        Monitor.PanelScene.NOTIFICATIONS -> if (slot.landscape) config.landscapeNotifications else config.portraitNotifications
        Monitor.PanelScene.CONTROLS -> if (slot.landscape) config.landscapeControls else config.portraitControls
        else -> Monitor.PanelLayout.getDefaultInstance()
    }

    internal fun stored(config: Monitor.Configuration, slot: DisplaySlot): Monitor.DisplayProfile {
        val panel = panel(config, slot)
        return if (panel.mode == Monitor.PanelMode.INDEPENDENT && panel.hasProfile()) panel.profile
            else stored(config, slot.landscape)
    }

    internal fun isEditable(config: Monitor.Configuration, slot: DisplaySlot): Boolean =
        !slot.isPanel || panel(config, slot).mode == Monitor.PanelMode.INDEPENDENT

    internal fun saveProfile(config: Monitor.Configuration.Builder, slot: DisplaySlot, profile: Monitor.DisplayProfile) {
        if (!slot.isPanel) {
            if (slot.landscape) config.setLandscapeProfile(profile) else config.setPortraitProfile(profile)
            return
        }
        setPanel(config, slot, Monitor.PanelLayout.newBuilder()
            .setMode(Monitor.PanelMode.INDEPENDENT).setProfile(profile).build())
    }

    internal fun copyProfile(config: Monitor.Configuration.Builder, from: DisplaySlot, to: DisplaySlot) {
        val current = config.build()
        val saved = panel(current, from)
        saveProfile(config, to, if (saved.hasProfile()) saved.profile else stored(current, from))
    }

    internal fun setPanelMode(config: Monitor.Configuration.Builder, slot: DisplaySlot, mode: Monitor.PanelMode) {
        val current = config.build()
        val next = panel(current, slot).toBuilder().setMode(mode)
        if (mode == Monitor.PanelMode.INDEPENDENT && !next.hasProfile()) {
            next.setProfile(stored(current, slot.landscape))
        }
        setPanel(config, slot, next.build())
    }

    internal fun clearPanel(config: Monitor.Configuration.Builder, slot: DisplaySlot) =
        setPanel(config, slot, Monitor.PanelLayout.getDefaultInstance())

    private fun setPanel(config: Monitor.Configuration.Builder, slot: DisplaySlot, value: Monitor.PanelLayout) {
        val panel = value.takeUnless { it.mode == Monitor.PanelMode.FOLLOW_NORMAL && !it.hasProfile() }
        when (slot.scene) {
            Monitor.PanelScene.NOTIFICATIONS -> if (slot.landscape) {
                if (panel == null) config.clearLandscapeNotifications() else config.setLandscapeNotifications(panel)
            } else {
                if (panel == null) config.clearPortraitNotifications() else config.setPortraitNotifications(panel)
            }
            Monitor.PanelScene.CONTROLS -> if (slot.landscape) {
                if (panel == null) config.clearLandscapeControls() else config.setLandscapeControls(panel)
            } else {
                if (panel == null) config.clearPortraitControls() else config.setPortraitControls(panel)
            }
            else -> Unit
        }
    }

    fun editRow(profile: Monitor.DisplayProfile.Builder, index: Int, transform: Monitor.Row.Builder.() -> Unit) {
        if (index !in 0 until profile.itemsCount) return
        while (profile.rowsCount <= index) profile.addRows(defaultRow)
        profile.setRows(index, profile.getRows(index).toBuilder().apply(transform))
    }

    fun editItem(profile: Monitor.DisplayProfile.Builder, id: String, transform: Monitor.ItemLayout.Builder.() -> Unit) {
        val index = profile.itemsList.indexOfFirst { it.id == id }
        if (index >= 0) profile.setItems(index, profile.getItems(index).toBuilder().apply(transform))
    }

    fun reorder(profile: Monitor.DisplayProfile.Builder, ids: List<String>) {
        val items = profile.itemsList.filterNot { it.freePositioned }.associateBy { it.id }
        if (ids.size != items.size || ids.toSet() != items.keys) return
        val sequence = ids.iterator()
        val ordered = profile.itemsList.sortedBy { it.order }.map { slot ->
            if (slot.freePositioned) slot else items.getValue(sequence.next())
        }
        profile.clearItems()
        ordered.forEachIndexed { index, item ->
            profile.addItems(item.toBuilder().setOrder(index))
        }
    }

    fun resetItem(profile: Monitor.DisplayProfile, defaults: Monitor.DisplayProfile, id: String): Monitor.DisplayProfile {
        val defaultItem = defaults.itemsList.firstOrNull { it.id == id } ?: return profile
        val ordered = profile.itemsList.sortedBy { it.order }.toMutableList()
        val currentIndex = ordered.indexOfFirst { it.id == id }
        if (currentIndex < 0) return profile
        val item = ordered.removeAt(currentIndex)
        val targetIndex = defaultItem.order.coerceIn(0, ordered.size)
        ordered.add(targetIndex, item)
        return profile.toBuilder().clearItems().apply {
            ordered.forEachIndexed { index, entry ->
                val source = if (entry.id == id) defaultItem else entry
                addItems(source.toBuilder().setOrder(index).build())
            }
        }.build()
    }
}
