package io.stari.monitor.next.layout

import io.stari.monitor.next.protocol.Monitor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DisplayProfilesTest {
    @Test fun chargingItemsReplaceInPlaceOrUseTheirOwnSlot() {
        val ids = listOf("ram", "fps", "battery_current", "battery_voltage")
        val config = Monitor.Configuration.newBuilder()
            .addAllItems(ids.map { Monitor.Item.newBuilder().setId(it).build() }).build()
        val profile = Monitor.DisplayProfile.newBuilder().setItemsPerRow(2)
            .addAllItems(ids.mapIndexed { index, id ->
                Monitor.ItemLayout.newBuilder().setId(id).setOrder(index).setEnabled(true)
                    .setChargingOnly(index >= 2)
                    .setChargingReplaces(if (id == "battery_current") "ram" else "")
                    .build()
            }).build()
        val unplugged = DisplayProfiles.resolveCharging(config, profile, false)
        val charging = DisplayProfiles.resolveCharging(config, profile, true)

        assertEquals(listOf(listOf("ram", "fps")), DisplayProfiles.displayRows(config, unplugged).map { row -> row.map { it.id } })
        assertEquals(listOf(listOf("battery_current", "fps"), listOf("battery_voltage")),
            DisplayProfiles.displayRows(config, charging).map { row -> row.map { it.id } })
        assertEquals(setOf("ram", "fps"), DisplayProfiles.sampledItems(unplugged))
        assertEquals(setOf("battery_current", "battery_voltage", "fps"), DisplayProfiles.sampledItems(charging))
        assertEquals("ram", profile.getItems(2).chargingReplaces)

        val targetDisabled = profile.toBuilder().setItems(0, profile.getItems(0).toBuilder().setEnabled(false)).build()
        assertEquals(listOf("fps", "battery_current", "battery_voltage"),
            DisplayProfiles.resolveCharging(config, targetDisabled, true).itemsList.map { it.id })
    }

    @Test fun samplingUsesOnlyEnabledLiveFieldsInTheSelectedOrientation() {
        val portrait = Monitor.DisplayProfile.newBuilder()
            .addItems(Monitor.ItemLayout.newBuilder().setId("cpu").setEnabled(true).setShowFrequency(true))
            .addItems(Monitor.ItemLayout.newBuilder().setId("gpu").setEnabled(true))
            .addItems(Monitor.ItemLayout.newBuilder().setId("time").setEnabled(true))
            .addItems(Monitor.ItemLayout.newBuilder().setId("fps").setEnabled(false))
            .build()
        val landscape = portrait.toBuilder().setItems(3, portrait.getItems(3).toBuilder().setEnabled(true)).build()
        val config = Monitor.Configuration.newBuilder().setPortraitProfile(portrait).setLandscapeProfile(landscape).build()

        assertEquals(setOf("cpu"), DisplayProfiles.sampledItems(DisplayProfiles.stored(config, false)))
        assertEquals(setOf("cpu", "fps"), DisplayProfiles.sampledItems(DisplayProfiles.stored(config, true)))
    }

    @Test fun rowLimitsKeepOrderAndUseThePreviousLimitWhenUnset() {
        val ids = listOf("cpu", "gpu", "ram", "swap", "battery_power", "fps", "battery_voltage", "battery_current")
        val items = ids.map { Monitor.Item.newBuilder().setId(it).setLabel(it).build() }
        val profile = Monitor.DisplayProfile.newBuilder().setItemsPerRow(3)
            .addRows(Monitor.Row.newBuilder().setItemsPerRow(2))
            .addRows(Monitor.Row.newBuilder().setItemsPerRow(1))
            .addAllItems(ids.reversed().map { id ->
                Monitor.ItemLayout.newBuilder().setId(id).setOrder(ids.indexOf(id)).setEnabled(id != "swap").build()
            }).build()
        val config = Monitor.Configuration.newBuilder().addAllItems(items).build()

        assertEquals(listOf(listOf("cpu", "gpu"), listOf("ram"), listOf("battery_power", "fps", "battery_voltage"),
            listOf("battery_current")), DisplayProfiles.displayRows(config, profile).map { row -> row.map { it.id } })
    }

    @Test fun missingProfilesFallBackToLegacyLayout() {
        val config = Monitor.Configuration.newBuilder()
            .setItemsPerRow(5)
            .setOffsetXDp(12)
            .addItems(Monitor.Item.newBuilder().setId("cpu").setEnabled(true).setShowBar(true))
            .addItems(Monitor.Item.newBuilder().setId("gpu").setEnabled(true))
            .build()

        val portrait = DisplayProfiles.stored(config, false)
        val landscape = DisplayProfiles.stored(config, true)

        assertEquals(5, portrait.itemsPerRow)
        assertEquals(12, landscape.offsetXDp)
        assertTrue(portrait.getItems(0).enabled)
        assertTrue(portrait.getItems(1).enabled)
        assertTrue(landscape.getItems(1).enabled)
        assertTrue(portrait.getItems(0).showFrequencyUnit)
    }

    @Test fun orientationProfilesOverrideLegacyFieldsIndependently() {
        val portrait = Monitor.DisplayProfile.newBuilder().setItemsPerRow(3)
            .addItems(Monitor.ItemLayout.newBuilder().setId("cpu").setEnabled(true).setOrder(0))
            .build()
        val landscape = Monitor.DisplayProfile.newBuilder().setItemsPerRow(7)
            .addItems(Monitor.ItemLayout.newBuilder().setId("cpu").setEnabled(false).setOrder(0))
            .build()
        val config = Monitor.Configuration.newBuilder().setItemsPerRow(4)
            .addItems(Monitor.Item.newBuilder().setId("cpu").setEnabled(false))
            .setPortraitProfile(portrait).setLandscapeProfile(landscape).build()

        assertEquals(3, DisplayProfiles.stored(config, false).itemsPerRow)
        assertTrue(DisplayProfiles.stored(config, false).getItems(0).enabled)
        assertEquals(7, DisplayProfiles.stored(config, true).itemsPerRow)
        assertFalse(DisplayProfiles.stored(config, true).getItems(0).enabled)
    }

    @Test fun changingOneOrientationRowLimitDoesNotChangeTheOther() {
        val original = Monitor.Configuration.newBuilder().setItemsPerRow(4).build()
        val portrait = DisplayProfiles.stored(original, false).toBuilder().setItemsPerRow(6).build()
        val afterPortrait = original.toBuilder().setPortraitProfile(portrait).build()
        assertEquals(6, DisplayProfiles.stored(afterPortrait, false).itemsPerRow)
        assertEquals(4, DisplayProfiles.stored(afterPortrait, true).itemsPerRow)

        val landscape = DisplayProfiles.stored(afterPortrait, true).toBuilder().setItemsPerRow(2).build()
        val afterLandscape = afterPortrait.toBuilder().setLandscapeProfile(landscape).build()
        assertEquals(6, DisplayProfiles.stored(afterLandscape, false).itemsPerRow)
        assertEquals(2, DisplayProfiles.stored(afterLandscape, true).itemsPerRow)
    }

    @Test fun copyingEitherOrientationReplacesOnlyTheDestinationProfile() {
        val portrait = Monitor.DisplayProfile.newBuilder().setItemsPerRow(2)
            .addRows(Monitor.Row.newBuilder().setItemSpacingDp(-3f))
            .addItems(Monitor.ItemLayout.newBuilder().setId("gpu").setEnabled(true).setOffsetXDp(-5)
                .setShowUsage(true).setBarUsageGapDp(-2f))
            .build()
        val landscape = portrait.toBuilder().setItemsPerRow(5).setOffsetYDp(12)
            .setItems(0, portrait.getItems(0).toBuilder().setEnabled(false)).build()
        val config = Monitor.Configuration.newBuilder().addItems(Monitor.Item.newBuilder().setId("gpu").setIntervalMs(800))
            .setPortraitProfile(portrait).setLandscapeProfile(landscape).build()

        val copyToLandscape = config.toBuilder().also { DisplayProfiles.copyFromOther(it, true) }.build()
        assertEquals(config.toBuilder().setLandscapeProfile(portrait).build(), copyToLandscape)
        val copyToPortrait = config.toBuilder().also { DisplayProfiles.copyFromOther(it, false) }.build()
        assertEquals(config.toBuilder().setPortraitProfile(landscape).build(), copyToPortrait)
    }

    @Test fun fourDirectionalOffsetsCombineWithLegacyCoordinates() {
        val item = Monitor.ItemLayout.newBuilder().setOffsetXDp(3).setOffsetYDp(-2)
            .setOffsetLeftDp(7).setOffsetRightDp(4).setOffsetUpDp(2).setOffsetDownDp(9).build()
        assertEquals(0, DisplayProfiles.offsetX(item))
        assertEquals(5, DisplayProfiles.offsetY(item))
    }

    @Test fun dragOrderKeepsDisabledItemsAndTheirLayoutSettings() {
        val cpu = Monitor.ItemLayout.newBuilder().setId("cpu").setOrder(0).setEnabled(true).build()
        val gpu = Monitor.ItemLayout.newBuilder().setId("gpu").setOrder(1).setOffsetXDp(-5).build()
        val time = Monitor.ItemLayout.newBuilder().setId("time").setOrder(2).setEnabled(true).build()
        val profile = Monitor.DisplayProfile.newBuilder().setItemsPerRow(7)
            .addAllItems(listOf(cpu, gpu, time))
        val initial = profile.build()

        DisplayProfiles.reorder(profile, listOf("gpu", "gpu", "time"))
        assertEquals(initial, profile.build())
        DisplayProfiles.reorder(profile, listOf("gpu", "time", "cpu"))
        assertEquals(listOf(
            gpu.toBuilder().setOrder(0).build(),
            time.toBuilder().setOrder(1).build(),
            cpu.toBuilder().setOrder(2).build()
        ), profile.itemsList)
        assertEquals(7, profile.itemsPerRow)
    }

    @Test fun signedAxisEditsReplaceLegacyDirectionalOffsets() {
        val builder = Monitor.ItemLayout.newBuilder().setOffsetXDp(3).setOffsetYDp(-2)
            .setOffsetLeftDp(7).setOffsetRightDp(4).setOffsetUpDp(2).setOffsetDownDp(9)

        DisplayProfiles.setOffsetX(builder, -12)
        DisplayProfiles.setOffsetY(builder, 8)
        val item = builder.build()

        assertEquals(-12, DisplayProfiles.offsetX(item))
        assertEquals(8, DisplayProfiles.offsetY(item))
        assertEquals(0, item.offsetLeftDp)
        assertEquals(0, item.offsetRightDp)
        assertEquals(0, item.offsetUpDp)
        assertEquals(0, item.offsetDownDp)
    }

    @Test fun resettingOneItemRestoresItsSlotWithoutBreakingOrderPermutation() {
        val defaults = Monitor.DisplayProfile.newBuilder()
            .addItems(Monitor.ItemLayout.newBuilder().setId("cpu").setOrder(0).setOffsetXDp(0)
                .setOffsetLeftDp(0).setOffsetRightDp(0).setOffsetUpDp(0).setOffsetDownDp(0))
            .addItems(Monitor.ItemLayout.newBuilder().setId("gpu").setOrder(1))
            .addItems(Monitor.ItemLayout.newBuilder().setId("ram").setOrder(2))
            .build()
        val current = defaults.toBuilder().clearItems()
            .addItems(Monitor.ItemLayout.newBuilder().setId("cpu").setOrder(2).setOffsetXDp(50)
                .setOffsetLeftDp(7).setOffsetRightDp(8).setOffsetUpDp(9).setOffsetDownDp(10))
            .addItems(Monitor.ItemLayout.newBuilder().setId("gpu").setOrder(0))
            .addItems(Monitor.ItemLayout.newBuilder().setId("ram").setOrder(1))
            .build()

        val reset = DisplayProfiles.resetItem(current, defaults, "cpu")

        assertEquals(listOf("cpu", "gpu", "ram"), reset.itemsList.sortedBy { it.order }.map { it.id })
        assertEquals(0, reset.itemsList.first { it.id == "cpu" }.offsetXDp)
        assertEquals(0, reset.itemsList.first { it.id == "cpu" }.offsetLeftDp)
        assertEquals(0, reset.itemsList.first { it.id == "cpu" }.offsetRightDp)
        assertEquals(0, reset.itemsList.first { it.id == "cpu" }.offsetUpDp)
        assertEquals(0, reset.itemsList.first { it.id == "cpu" }.offsetDownDp)
        assertEquals(listOf(0, 1, 2), reset.itemsList.map { it.order }.sorted())
    }
}
