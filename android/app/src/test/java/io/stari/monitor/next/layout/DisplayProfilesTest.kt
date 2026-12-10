package io.stari.monitor.next.layout

import io.stari.monitor.next.protocol.Monitor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DisplayProfilesTest {
    @Test fun freePlacementAndShadowUseTheActiveSceneAndFreeItemsKeepSampling() {
        val config = Monitor.Configuration.newBuilder().setDisplayMode("overlay")
            .addItems(Monitor.Item.newBuilder().setId("fps"))
            .addItems(Monitor.Item.newBuilder().setId("ram"))
        val fps = Monitor.ItemLayout.newBuilder().setId("fps").setEnabled(true).build()
        val ram = Monitor.ItemLayout.newBuilder().setId("ram").setEnabled(true).setOrder(1).build()
        val normal = Monitor.DisplayProfile.newBuilder().addItems(fps).addItems(ram).build()
        val panel = normal.toBuilder().setTextShadow(false)
            .setItems(0, fps.toBuilder().setFreePositioned(true).setFreeXDp(-120).setFreeYDp(60)).build()
        config.setPortraitProfile(normal)
        val slot = DisplaySlot(false, Monitor.PanelScene.NOTIFICATIONS)
        DisplayProfiles.saveProfile(config, slot, panel)
        val state = config.build()
        assertTrue(DisplayProfiles.textShadow(state, state.portraitProfile))
        assertFalse(DisplayProfiles.textShadow(state, DisplayProfiles.stored(state, slot)))
        assertTrue(DisplayProfiles.freeItems(state, state.portraitProfile).isEmpty())
        assertEquals(panel.getItems(0), DisplayProfiles.freeItems(state, panel).single())
        assertEquals(listOf(ram), DisplayProfiles.displayRows(state, panel).single())
        assertEquals(setOf("fps", "ram"), DisplayProfiles.sampledItems(panel))

        DisplayProfiles.setPanelMode(config, slot, Monitor.PanelMode.FOLLOW_NORMAL)
        val following = config.build()
        assertEquals(normal, DisplayProfiles.stored(following, slot))
        assertTrue(DisplayProfiles.textShadow(following, DisplayProfiles.stored(following, slot)))
    }

    @Test fun sortingKeepsTheReturnPositionOfFreeItems() {
        val profile = Monitor.DisplayProfile.newBuilder().addAllItems(listOf("cpu", "fps", "ram").mapIndexed { index, id ->
            Monitor.ItemLayout.newBuilder().setId(id).setOrder(index).setFreePositioned(id == "fps").build()
        })
        DisplayProfiles.reorder(profile, listOf("ram", "cpu"))
        assertEquals(listOf("ram", "fps", "cpu"), profile.itemsList.map { it.id })
        assertTrue(profile.getItems(1).freePositioned)
    }

    @Test fun labelSwitchesAffectOnlyTheEditedLayoutUnlessThatLayoutIsFollowed() {
        val cpu = Monitor.Item.newBuilder().setId("cpu").setLabel("CPU").build()
        val normal = Monitor.DisplayProfile.newBuilder()
            .addItems(Monitor.ItemLayout.newBuilder().setId("cpu").setEnabled(true))
            .build()
        val portrait = DisplaySlot(false)
        val notifications = DisplaySlot(false, Monitor.PanelScene.NOTIFICATIONS)
        val landscape = DisplaySlot(true)
        val config = Monitor.Configuration.newBuilder().addItems(cpu)
            .setPortraitProfile(normal).setLandscapeProfile(normal)
        DisplayProfiles.setPanelMode(config, notifications, Monitor.PanelMode.INDEPENDENT)
        val notificationProfile = DisplayProfiles.stored(config.build(), notifications).toBuilder()
        DisplayProfiles.editItem(notificationProfile, "cpu") { setShowIconLabel(true).setShowTextLabel(false) }
        DisplayProfiles.saveProfile(config, notifications, notificationProfile.build())

        fun checkLabels(slot: DisplaySlot, showsIcon: Boolean, text: String?) {
            val current = config.build()
            val profile = DisplayProfiles.stored(current, slot)
            val item = profile.getItems(0)
            assertEquals(showsIcon, DisplayProfiles.showsIconLabel(cpu, item))
            assertEquals(text, DisplayProfiles.labelText(cpu, item))
            assertTrue(DisplayProfiles.hasVisibleItems(current, profile))
        }
        checkLabels(notifications, true, null)
        checkLabels(portrait, false, "CPU:")
        checkLabels(landscape, false, "CPU:")
        DisplayProfiles.setPanelMode(config, notifications, Monitor.PanelMode.FOLLOW_NORMAL)
        checkLabels(notifications, false, "CPU:")
        DisplayProfiles.setPanelMode(config, notifications, Monitor.PanelMode.INDEPENDENT)
        checkLabels(notifications, true, null)
    }

    @Test fun aLayoutCanOverrideAnOlderSharedLabelSetting() {
        val cpu = Monitor.Item.newBuilder().setId("cpu").setLabel("CPU").setHideTextLabel(true)
            .setLabelIcon(Monitor.LabelIcon.newBuilder().setEnabled(true)).build()
        val oldLayout = Monitor.ItemLayout.newBuilder().setId("cpu").setEnabled(true).build()
        val current = oldLayout.toBuilder().setShowIconLabel(false).setShowTextLabel(true).build()
        assertTrue(DisplayProfiles.showsIconLabel(cpu, oldLayout))
        assertEquals(null, DisplayProfiles.labelText(cpu, oldLayout))
        assertFalse(DisplayProfiles.showsIconLabel(cpu, current))
        assertEquals("CPU:", DisplayProfiles.labelText(cpu, current))
    }

    @Test fun backplateAutoSizeKeepsSavedManualDimensions() {
        val manual = MonitorBackplates.defaults.toBuilder().setWidthDp(120).setHeightDp(32).build()
        assertTrue(MonitorBackplates.autoSize(MonitorBackplates.defaults))
        assertFalse(MonitorBackplates.autoSize(manual))
        val automatic = manual.toBuilder().setAutoSize(true).build()
        assertTrue(MonitorBackplates.autoSize(automatic))
        assertEquals(120, automatic.widthDp)
        assertEquals(32, automatic.heightDp)
        assertFalse(MonitorBackplates.autoSize(automatic.toBuilder().setAutoSize(false).build()))
    }

    @Test fun backplatesRemainIndependentAcrossEditableScenesAndCopyWithTheirLayout() {
        var config = Monitor.Configuration.newBuilder().build()
        for ((index, slot) in DisplaySlot.editableSlots.withIndex()) {
            val profile = Monitor.DisplayProfile.newBuilder()
                .setBackplate(MonitorBackplates.defaults.toBuilder().setEnabled(true).setWidthDp(100 + index)).build()
            config = config.toBuilder().also { DisplayProfiles.saveProfile(it, slot, profile) }.build()
        }
        for ((index, slot) in DisplaySlot.editableSlots.withIndex()) {
            assertEquals(100 + index, DisplayProfiles.stored(config, slot).backplate.widthDp)
        }
        val from = DisplaySlot(false, Monitor.PanelScene.NOTIFICATIONS)
        val to = DisplaySlot(true, Monitor.PanelScene.NOTIFICATIONS)
        config = config.toBuilder().also { DisplayProfiles.copyProfile(it, from, to) }.build()
        assertEquals(DisplayProfiles.stored(config, from).backplate, DisplayProfiles.stored(config, to).backplate)
        config = config.toBuilder().also { DisplayProfiles.setPanelMode(it, from, Monitor.PanelMode.FOLLOW_NORMAL) }.build()
        assertEquals(config.portraitProfile.backplate, DisplayProfiles.stored(config, from).backplate)
        config = config.toBuilder().also { DisplayProfiles.setPanelMode(it, from, Monitor.PanelMode.INDEPENDENT) }.build()
        assertEquals(101, DisplayProfiles.stored(config, from).backplate.widthDp)
    }

    @Test fun visibilityMatchesLayoutForHiddenUnknownAndLabelOnlyItems() {
        val config = Monitor.Configuration.newBuilder()
            .addItems(Monitor.Item.newBuilder().setId("cpu"))
            .addItems(Monitor.Item.newBuilder().setId("gpu").setLabel("GPU"))
            .build()
        val profile = Monitor.DisplayProfile.newBuilder()
            .addItems(Monitor.ItemLayout.newBuilder().setId("unknown").setEnabled(true))
            .addItems(Monitor.ItemLayout.newBuilder().setId("cpu").setEnabled(true))
            .addItems(Monitor.ItemLayout.newBuilder().setId("gpu"))
            .build()
        assertFalse(DisplayProfiles.hasVisibleItems(config, profile))
        assertTrue(DisplayProfiles.displayRows(config, profile).isEmpty())

        val labelOnly = profile.toBuilder().setItems(2, profile.getItems(2).toBuilder().setEnabled(true)).build()
        assertTrue(DisplayProfiles.hasVisibleItems(config, labelOnly))
        assertEquals(listOf("gpu"), DisplayProfiles.displayRows(config, labelOnly).flatten().map { it.id })
    }

    @Test fun chargingItemsReplaceInPlaceOrUseTheirOwnSlot() {
        val ids = listOf("ram", "fps", "battery_current", "battery_voltage")
        val config = Monitor.Configuration.newBuilder()
            .addAllItems(ids.map { Monitor.Item.newBuilder().setId(it).build() }).build()
        val profile = Monitor.DisplayProfile.newBuilder().addRows(Monitor.Row.newBuilder().setItemsPerRow(2))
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

    @Test fun rowLimitsKeepOrderAndUseTheDefaultWhenUnset() {
        val ids = listOf("cpu", "gpu", "ram", "swap", "battery_power", "fps", "battery_voltage", "battery_current")
        val items = ids.map { Monitor.Item.newBuilder().setId(it).setLabel(it).build() }
        val profile = Monitor.DisplayProfile.newBuilder()
            .addRows(Monitor.Row.newBuilder().setItemsPerRow(2))
            .addRows(Monitor.Row.newBuilder().setItemsPerRow(1))
            .addAllItems(ids.reversed().map { id ->
                Monitor.ItemLayout.newBuilder().setId(id).setOrder(ids.indexOf(id)).setEnabled(id != "swap").build()
            }).build()
        val config = Monitor.Configuration.newBuilder().addAllItems(items).build()

        assertEquals(listOf(listOf("cpu", "gpu"), listOf("ram"), listOf("battery_power", "fps", "battery_voltage", "battery_current")), DisplayProfiles.displayRows(config, profile).map { row -> row.map { it.id } })
    }

    @Test fun orientationProfilesAreIndependent() {
        val portrait = Monitor.DisplayProfile.newBuilder().addRows(Monitor.Row.newBuilder().setItemsPerRow(3))
            .addItems(Monitor.ItemLayout.newBuilder().setId("cpu").setEnabled(true).setOrder(0))
            .build()
        val landscape = Monitor.DisplayProfile.newBuilder().addRows(Monitor.Row.newBuilder().setItemsPerRow(7))
            .addItems(Monitor.ItemLayout.newBuilder().setId("cpu").setEnabled(false).setOrder(0))
            .build()
        val config = Monitor.Configuration.newBuilder()
            .addItems(Monitor.Item.newBuilder().setId("cpu"))
            .setPortraitProfile(portrait).setLandscapeProfile(landscape).build()

        assertEquals(3, DisplayProfiles.rowLimit(DisplayProfiles.stored(config, false), 0))
        assertTrue(DisplayProfiles.stored(config, false).getItems(0).enabled)
        assertEquals(7, DisplayProfiles.rowLimit(DisplayProfiles.stored(config, true), 0))
        assertFalse(DisplayProfiles.stored(config, true).getItems(0).enabled)
    }

    @Test fun changingOneOrientationRowLimitDoesNotChangeTheOther() {
        val initial = Monitor.DisplayProfile.newBuilder().addRows(Monitor.Row.newBuilder().setItemsPerRow(4))
        val original = Monitor.Configuration.newBuilder().setPortraitProfile(initial).setLandscapeProfile(initial).build()
        val portrait = DisplayProfiles.stored(original, false).toBuilder().setRows(0, Monitor.Row.newBuilder().setItemsPerRow(6)).build()
        val afterPortrait = original.toBuilder().setPortraitProfile(portrait).build()
        assertEquals(6, DisplayProfiles.rowLimit(DisplayProfiles.stored(afterPortrait, false), 0))
        assertEquals(4, DisplayProfiles.rowLimit(DisplayProfiles.stored(afterPortrait, true), 0))

        val landscape = DisplayProfiles.stored(afterPortrait, true).toBuilder().setRows(0, Monitor.Row.newBuilder().setItemsPerRow(2)).build()
        val afterLandscape = afterPortrait.toBuilder().setLandscapeProfile(landscape).build()
        assertEquals(6, DisplayProfiles.rowLimit(DisplayProfiles.stored(afterLandscape, false), 0))
        assertEquals(2, DisplayProfiles.rowLimit(DisplayProfiles.stored(afterLandscape, true), 0))
    }

    @Test fun lastRowCanBeEditedWhenEveryItemHasItsOwnRow() {
        val profile = Monitor.DisplayProfile.newBuilder().addAllItems(
            List(14) { index -> Monitor.ItemLayout.newBuilder().setId("item_$index").build() },
        )
        DisplayProfiles.editRow(profile, 13) { setOffsetXDp(5) }
        DisplayProfiles.editRow(profile, 14) { setOffsetXDp(9) }

        assertEquals(14, profile.rowsCount)
        assertEquals(5, profile.getRows(13).offsetXDp)
    }

    @Test fun copyingEitherOrientationReplacesOnlyTheDestinationProfile() {
        val portrait = Monitor.DisplayProfile.newBuilder().addRows(Monitor.Row.newBuilder().setItemsPerRow(2))
            .addRows(Monitor.Row.newBuilder().setItemSpacingDp(-3f))
            .addItems(Monitor.ItemLayout.newBuilder().setId("gpu").setEnabled(true).setOffsetXDp(-5)
                .setShowUsage(true).setBarUsageGapDp(-2f))
            .build()
        val landscape = portrait.toBuilder().setRows(0, Monitor.Row.newBuilder().setItemsPerRow(5)).setOffsetYDp(12)
            .setItems(0, portrait.getItems(0).toBuilder().setEnabled(false)).build()
        val config = Monitor.Configuration.newBuilder().addItems(Monitor.Item.newBuilder().setId("gpu").setIntervalMs(800))
            .setPortraitProfile(portrait).setLandscapeProfile(landscape).build()

        val copyToLandscape = config.toBuilder().also {
            DisplayProfiles.copyProfile(it, DisplaySlot(false), DisplaySlot(true))
        }.build()
        assertEquals(config.toBuilder().setLandscapeProfile(portrait).build(), copyToLandscape)
        val copyToPortrait = config.toBuilder().also {
            DisplayProfiles.copyProfile(it, DisplaySlot(true), DisplaySlot(false))
        }.build()
        assertEquals(config.toBuilder().setPortraitProfile(landscape).build(), copyToPortrait)
    }

    @Test fun dragOrderKeepsDisabledItemsAndTheirLayoutSettings() {
        val cpu = Monitor.ItemLayout.newBuilder().setId("cpu").setOrder(0).setEnabled(true).build()
        val gpu = Monitor.ItemLayout.newBuilder().setId("gpu").setOrder(1).setOffsetXDp(-5).build()
        val time = Monitor.ItemLayout.newBuilder().setId("time").setOrder(2).setEnabled(true).build()
        val profile = Monitor.DisplayProfile.newBuilder().addRows(Monitor.Row.newBuilder().setItemsPerRow(7))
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
        assertEquals(7, DisplayProfiles.rowLimit(profile.build(), 0))
    }

    @Test fun resettingOneItemRestoresItsSlotWithoutBreakingOrderPermutation() {
        val defaults = Monitor.DisplayProfile.newBuilder()
            .addItems(Monitor.ItemLayout.newBuilder().setId("cpu").setOrder(0).setOffsetXDp(0))
            .addItems(Monitor.ItemLayout.newBuilder().setId("gpu").setOrder(1))
            .addItems(Monitor.ItemLayout.newBuilder().setId("ram").setOrder(2))
            .build()
        val current = defaults.toBuilder().clearItems()
            .addItems(Monitor.ItemLayout.newBuilder().setId("cpu").setOrder(2).setOffsetXDp(50))
            .addItems(Monitor.ItemLayout.newBuilder().setId("gpu").setOrder(0))
            .addItems(Monitor.ItemLayout.newBuilder().setId("ram").setOrder(1))
            .build()

        val reset = DisplayProfiles.resetItem(current, defaults, "cpu")

        assertEquals(listOf("cpu", "gpu", "ram"), reset.itemsList.sortedBy { it.order }.map { it.id })
        assertEquals(0, reset.itemsList.first { it.id == "cpu" }.offsetXDp)
        assertEquals(listOf(0, 1, 2), reset.itemsList.map { it.order }.sorted())
    }
}
