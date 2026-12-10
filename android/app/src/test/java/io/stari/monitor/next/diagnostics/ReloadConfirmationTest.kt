package io.stari.monitor.next.diagnostics

import io.stari.monitor.next.BuildConfig
import io.stari.monitor.next.protocol.Monitor
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReloadConfirmationTest {
    private val configuration = Monitor.Configuration.newBuilder().setEnabled(true)
        .setShowPortrait(true).setDisplayMode("status_bar")
        .addItems(Monitor.Item.newBuilder().setId("fps"))
        .setPortraitProfile(Monitor.DisplayProfile.newBuilder()
            .addItems(Monitor.ItemLayout.newBuilder().setId("fps").setEnabled(true)))
        .build()
    private val backend = Monitor.State.newBuilder().setConfig(configuration).setRevision(7)
        .setBackendVersion(BuildConfig.VERSION_NAME).setSessionId("root-session").build()
    private val display = Monitor.DisplayReport.newBuilder().setAppliedRevision(7).setInteractive(true)
        .addExpectedItems("fps").addDisplayedItems("fps").build()
    private val host = Monitor.HostReport.newBuilder().setAttached(true).setMode("status_bar")
        .setVersion("${BuildConfig.VERSION_NAME}+${BuildConfig.VERSION_CODE}").setReloadToken("request")
        .setBoottimeMs(15).setDisplay(display).build()

    private fun confirmed(report: Monitor.HostReport? = host, state: Monitor.State = backend): Boolean =
        confirmsReload(state, report, "request", requestedAt = 10, now = 20)

    @Test
    fun requiresMatchingRequestBuildAndRevisionAcrossBackendReconnects() {
        assertTrue(confirmed())
        assertFalse(confirmed(null))
        assertFalse(confirmed(host.toBuilder().setReloadToken("another").build()))
        assertFalse(confirmed(host.toBuilder().setBoottimeMs(9).build()))
        assertFalse(confirmed(host.toBuilder().setBoottimeMs(21).build()))
        assertFalse(confirmed(host.toBuilder().setVersion("older").build()))
        assertTrue(confirmed(state = backend.toBuilder().setSessionId("restarted").build()))
        assertFalse(confirmed(state = backend.toBuilder().clearSessionId().build()))
        assertFalse(confirmed(state = backend.toBuilder().setBackendVersion("older").build()))
        assertFalse(confirmed(state = backend.toBuilder().setRevision(8).build()))
    }

    @Test
    fun requiresDisplayToMatchCurrentSettings() {
        val noItems = display.toBuilder().clearDisplayedItems()
        val absent = host.toBuilder().setAttached(false).setDisplay(noItems).build()
        assertFalse(confirmed(absent))
        assertFalse(confirmed(host.toBuilder().setDisplay(noItems).build()))
        assertFalse(confirmed(host.toBuilder().setMode("overlay").build()))

        val disabled = backend.toBuilder().setConfig(configuration.toBuilder().setEnabled(false)).build()
        assertTrue(confirmed(absent, disabled))
        assertFalse(confirmed(host, disabled))
    }
}
