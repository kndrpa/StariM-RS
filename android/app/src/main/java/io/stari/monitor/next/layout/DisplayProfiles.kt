package io.stari.monitor.next.layout

import io.stari.monitor.next.protocol.Monitor

object DisplayProfiles {
    fun labelText(item: Monitor.Item): String? = item.label.takeIf(String::isNotBlank)?.let { "$it:" }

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

    internal fun hasVisibleItems(config: Monitor.Configuration, profile: Monitor.DisplayProfile): Boolean {
        val configured = config.itemsList.associateBy { it.id }
        return profile.itemsList.any { layout -> isRenderable(configured[layout.id], layout) }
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
        return item.label.isNotBlank() || layout.showBar || layout.showUsage || layout.showFrequency
    }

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

    fun stored(config: Monitor.Configuration, landscape: Boolean): Monitor.DisplayProfile =
        if (landscape) config.landscapeProfile else config.portraitProfile

    fun copyFromOther(config: Monitor.Configuration.Builder, landscape: Boolean) {
        val source = stored(config.build(), !landscape)
        if (landscape) config.setLandscapeProfile(source) else config.setPortraitProfile(source)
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
        val items = profile.itemsList.associateBy { it.id }
        if (ids.size != profile.itemsCount || ids.toSet() != items.keys) return
        profile.clearItems()
        ids.forEachIndexed { index, id ->
            profile.addItems(items.getValue(id).toBuilder().setOrder(index))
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
