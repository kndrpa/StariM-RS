package io.stari.monitor.next.systemui

import io.stari.monitor.next.protocol.Monitor
import io.stari.monitor.next.layout.DisplayProfiles
import io.stari.monitor.next.layout.DisplaySlot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class HostDisplayStateTest {
    private val fps = Monitor.ItemLayout.newBuilder().setId("fps").setEnabled(true).build()
    private val cpu = Monitor.ItemLayout.newBuilder().setId("cpu").setEnabled(true)
        .setShowUsage(true).setChargingOnly(true).setChargingReplaces("fps").build()
    private val portrait = Monitor.DisplayProfile.newBuilder().addItems(fps).addItems(cpu).build()
    private val landscape = Monitor.DisplayProfile.newBuilder().addItems(fps).build()
    private val config = Monitor.Configuration.newBuilder().setEnabled(true).setShowPortrait(true)
        .setShowLandscape(true).setDisplayMode("status_bar")
        .addItems(Monitor.Item.newBuilder().setId("fps").setIntervalMs(1000))
        .addItems(Monitor.Item.newBuilder().setId("cpu").setIntervalMs(500))
        .setPortraitProfile(portrait).setLandscapeProfile(landscape).build()

    @Test
    fun previewChangesRenderedLayoutWithoutChangingSampling() {
        val preview = Monitor.LayoutPreview.newBuilder().setLandscape(false).setProfile(landscape).build()
        val state = HostDisplayState.resolve(config, null, landscape = false, charging = true)
        val subscription = state.subscription
        state.updatePreview(preview)
        assertEquals(listOf(cpu.id), state.activeProfile.itemsList.map { it.id })
        assertEquals(landscape, state.renderedProfile)
        assertEquals(listOf(cpu.id), state.subscription.demandsList.map { it.metricId })
        assertEquals(500, state.subscription.getDemands(0).intervalMs)
        assertEquals("status_bar", state.mode)
        assertNull(state.hiddenReason(interactive = true))
        state.updatePreview(preview.toBuilder().setLandscape(true).build())
        assertEquals(state.activeProfile, state.renderedProfile)
        state.updatePreview(preview)
        state.updatePreview(null)
        assertEquals(state.activeProfile, state.renderedProfile)
        assertSame(subscription, state.subscription)
    }

    @Test
    fun visibilityFollowsEnabledDirectionAndScreen() {
        val change = config.toBuilder().setShowLandscape(false).build()
        val state = HostDisplayState.resolve(change, null, landscape = true, charging = false)
        assertEquals("当前屏幕方向已隐藏", state.hiddenReason(interactive = true))
        val portraitState = HostDisplayState.resolve(change, null, landscape = false, charging = false)
        assertEquals("屏幕关闭，采样已释放", portraitState.hiddenReason(interactive = false))
        val screenOff = change.toBuilder().setShowScreenOff(true).build()
        val visible = HostDisplayState.resolve(screenOff, null, landscape = false, charging = false)
        assertNull(visible.hiddenReason(interactive = false))
    }

    @Test
    fun panelLayoutsKeepFollowedSettingsAndMatchScenePreviews() {
        val slot = DisplaySlot(false, Monitor.PanelScene.NOTIFICATIONS)
        val builder = config.toBuilder()
        val edited = landscape.toBuilder().setOffsetYDp(42).build()
        DisplayProfiles.saveProfile(builder, slot, edited)
        DisplayProfiles.setPanelMode(builder, slot, Monitor.PanelMode.FOLLOW_NORMAL)
        assertEquals(portrait, DisplayProfiles.stored(builder.build(), slot))
        DisplayProfiles.setPanelMode(builder, slot, Monitor.PanelMode.INDEPENDENT)
        val state = HostDisplayState.resolve(builder.build(), null, false, false, slot.scene)
        assertEquals(edited, state.activeProfile)
        val preview = Monitor.LayoutPreview.newBuilder().setProfile(portrait)
        state.updatePreview(preview.build())
        assertEquals(edited, state.renderedProfile)
        state.updatePreview(preview.setScene(slot.scene).build())
        assertEquals(DisplayProfiles.resolveCharging(config, portrait, charging = false), state.renderedProfile)
        DisplayProfiles.setPanelMode(builder, slot, Monitor.PanelMode.HIDDEN)
        val hidden = HostDisplayState.resolve(builder.build(), null, false, false, slot.scene)
        assertEquals("竖屏 · 通知中心 已隐藏监视条", hidden.hiddenReason(interactive = true))
        assertEquals(emptyList<String>(), hidden.expectedItems)
    }

    @Test
    fun controlsUseNormalLayoutAndKeepTheirSavedSettings() {
        val saved = portrait.toBuilder().setOffsetYDp(42).build()
        for (isLandscape in listOf(false, true)) {
            val slot = DisplaySlot(isLandscape, Monitor.PanelScene.CONTROLS)
            val builder = config.toBuilder()
            DisplayProfiles.saveProfile(builder, slot, saved)
            DisplayProfiles.setPanelMode(builder, slot, Monitor.PanelMode.HIDDEN)
            val configured = builder.build()
            val state = HostDisplayState.resolve(configured, null, isLandscape, false, slot.scene)
            assertEquals(slot, state.slot)
            val normal = DisplayProfiles.stored(configured, isLandscape)
            assertEquals(DisplayProfiles.resolveCharging(configured, normal, false), state.renderedProfile)
            assertNull(state.hiddenReason(interactive = true))
            assertEquals(saved, DisplayProfiles.panel(configured, slot).profile)
        }
    }

    @Test
    fun rowInsetsScaleOnlyWhenContentExceedsWidth() {
        assertEquals(1f, StripMeasure.scale(naturalWidth = 120, visibleWidth = 160))
        assertEquals(0.75f, StripMeasure.scale(naturalWidth = 160, visibleWidth = 120))
        assertEquals(StripMeasure.Insets(30, 10), StripMeasure.insets(80, 30, 10))
        assertEquals(StripMeasure.Insets(15, 5), StripMeasure.insets(21, 30, 10))
        assertEquals(StripMeasure.Insets(30, 10), StripMeasure.insets(null, 30, 10))
        assertEquals(-6, StripMeasure.rowOffset(-6, null, null))
        assertEquals(-3, StripMeasure.rowOffset(-6, -3, 9))
        assertEquals(9, StripMeasure.rowOffset(12, -3, 9))
    }
}
