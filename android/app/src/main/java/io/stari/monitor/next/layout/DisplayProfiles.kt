package io.stari.monitor.next.layout

import io.stari.monitor.next.protocol.Monitor

object DisplayProfiles {
    @JvmStatic fun hasLabel(item: Monitor.Item): Boolean = item.label.isNotBlank()

    val dashboardMetrics = setOf("cpu", "gpu", "ram", "swap", "battery_temperature", "battery_power")

    @JvmStatic
    fun sampledItems(profile: Monitor.DisplayProfile): Set<String> =
        profile.itemsList.filter { item ->
            item.enabled && when (item.id) {
                "time", "date" -> false
                "cpu", "gpu" -> item.showBar || item.showUsage || item.showFrequency
                else -> true
            }
        }.mapTo(mutableSetOf()) { it.id }

    @JvmStatic fun defaultRow(index: Int, legacySpacing: Boolean): Monitor.Row = Monitor.Row.newBuilder()
        .setOffsetXDp(if (legacySpacing && index == 0) 4 else 0)
        .setItemSpacingDp(if (legacySpacing) -6f else 6f).build()

    @JvmStatic fun rowStyle(profile: Monitor.DisplayProfile, index: Int): Monitor.Row =
        profile.rowsList.getOrNull(index) ?: defaultRow(index, profile.legacySpacing)

    @JvmStatic fun rowLimit(profile: Monitor.DisplayProfile, index: Int): Int {
        val row = profile.rowsList.getOrNull(index)
        return (if (row != null && row.hasItemsPerRow()) row.itemsPerRow else profile.itemsPerRow).coerceIn(1, 13)
    }

    @JvmStatic fun displayRows(config: Monitor.Configuration, profile: Monitor.DisplayProfile): List<List<Monitor.ItemLayout>> {
        val items = renderableItems(config, profile)
        return buildList {
            var start = 0
            while (start < items.size) {
                val end = minOf(start + rowLimit(profile, size), items.size)
                add(items.subList(start, end))
                start = end
            }
        }
    }

    private fun renderableItems(config: Monitor.Configuration, profile: Monitor.DisplayProfile): List<Monitor.ItemLayout> {
        val configured = config.itemsList.associateBy { it.id }
        return profile.itemsList.filter { layout ->
            val item = configured[layout.id] ?: return@filter false
            layout.enabled && (item.id != "cpu" && item.id != "gpu" || hasLabel(item) ||
                layout.showBar || layout.showUsage || layout.showFrequency)
        }.sortedBy { it.order }
    }

    @JvmStatic
    fun resolveCharging(config: Monitor.Configuration, profile: Monitor.DisplayProfile, charging: Boolean): Monitor.DisplayProfile {
        if (profile.itemsList.none { it.enabled && it.chargingOnly }) return profile
        val items = renderableItems(config, profile)
        val normal = items.filterNot { it.chargingOnly }.associateBy { it.id }
        if (!charging) return profile.toBuilder().clearItems().addAllItems(normal.values).build()

        val replaced = mutableSetOf<String>()
        val incoming = items.filter { it.chargingOnly }.map { item ->
            val target = normal[item.chargingReplaces]
            if (target != null && replaced.add(target.id)) item.toBuilder().setOrder(target.order).build() else item
        }
        return profile.toBuilder().clearItems()
            .addAllItems((normal.values.filterNot { it.id in replaced } + incoming).sortedBy { it.order })
            .build()
    }

    @JvmStatic
    fun stored(config: Monitor.Configuration, landscape: Boolean): Monitor.DisplayProfile = when {
        landscape && config.hasLandscapeProfile() -> config.landscapeProfile
        !landscape && config.hasPortraitProfile() -> config.portraitProfile
        else -> fromLegacy(config)
    }

    fun copyFromOther(config: Monitor.Configuration.Builder, landscape: Boolean) {
        val source = stored(config.build(), !landscape)
        if (landscape) config.setLandscapeProfile(source) else config.setPortraitProfile(source)
    }

    fun editRow(profile: Monitor.DisplayProfile.Builder, index: Int, transform: Monitor.Row.Builder.() -> Unit) {
        if (index !in 0..12) return
        while (profile.rowsCount <= index) profile.addRows(defaultRow(profile.rowsCount, profile.legacySpacing))
        profile.setRows(index, profile.getRows(index).toBuilder().apply(transform))
    }

    fun editItem(profile: Monitor.DisplayProfile.Builder, id: String, transform: Monitor.ItemLayout.Builder.() -> Unit) {
        val index = profile.itemsList.indexOfFirst { it.id == id }
        if (index >= 0) profile.setItems(index, profile.getItems(index).toBuilder().apply(transform))
    }

    fun reorder(profile: Monitor.DisplayProfile.Builder, ids: List<String>) {
        val items = profile.itemsList.associateBy { it.id }
        if (ids.size != profile.itemsCount || ids.toSet() != items.keys) return
        profile.clearItems()
        ids.forEachIndexed { index, id ->
            profile.addItems(items.getValue(id).toBuilder().setOrder(index))
        }
    }

    @JvmStatic fun offsetX(layout: Monitor.ItemLayout): Int =
        layout.offsetXDp + layout.offsetRightDp - layout.offsetLeftDp

    @JvmStatic fun offsetY(layout: Monitor.ItemLayout): Int =
        layout.offsetYDp + layout.offsetDownDp - layout.offsetUpDp

    /** Store the new signed axis value and consume any offsets from older backups. */
    @JvmStatic fun setOffsetX(builder: Monitor.ItemLayout.Builder, value: Int) {
        builder.setOffsetXDp(value).setOffsetLeftDp(0).setOffsetRightDp(0)
    }

    @JvmStatic fun setOffsetY(builder: Monitor.ItemLayout.Builder, value: Int) {
        builder.setOffsetYDp(value).setOffsetUpDp(0).setOffsetDownDp(0)
    }

    fun fromLegacy(config: Monitor.Configuration): Monitor.DisplayProfile =
        Monitor.DisplayProfile.newBuilder()
            .setItemsPerRow(config.itemsPerRow)
            .setOffsetXDp(config.offsetXDp)
            .setOffsetYDp(config.offsetYDp)
            .setRowSpacingDp(config.rowSpacingDp)
            .addAllRows(config.rowsList)
            .addAllItems(config.itemsList.map { item ->
                Monitor.ItemLayout.newBuilder()
                    .setId(item.id)
                    .setEnabled(item.enabled)
                    .setOrder(item.order)
                    .setShowBar(item.showBar)
                    .setShowUsage(item.showUsage)
                    .setShowFrequency(item.showFrequency)
                    .setShowFrequencyUnit(true)
                    .setBarUsageGapDp(2f)
                    .setUsageFrequencyGapDp(0f)
                    .setOffsetLeftDp(0)
                    .setOffsetRightDp(0)
                    .setOffsetUpDp(0)
                    .setOffsetDownDp(0)
                    .build()
            })
            .build()

    @JvmStatic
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
