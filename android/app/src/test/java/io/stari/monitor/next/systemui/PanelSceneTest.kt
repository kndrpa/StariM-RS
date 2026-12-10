package io.stari.monitor.next.systemui

import io.stari.monitor.next.protocol.Monitor.PanelScene
import org.junit.Assert.assertEquals
import org.junit.Test

class PanelSceneTest {
    @Test fun visibleLockscreenUsesNormalLayout() {
        assertEquals(PanelScene.NORMAL, activePanelScene(true, false, false, true))
        assertEquals(PanelScene.NOTIFICATIONS, activePanelScene(true, false, false, false))
        assertEquals(PanelScene.NORMAL, activePanelScene(false, false, false, false))
    }

    @Test fun controlsWinOverTheNotificationWindowAndKeyguard() {
        assertEquals(PanelScene.CONTROLS, activePanelScene(true, true, false, true))
        assertEquals(PanelScene.CONTROLS, activePanelScene(false, false, true, true))
        assertEquals(PanelScene.CONTROLS, activePanelScene(true, false, true, false))
        assertEquals(PanelScene.NOTIFICATIONS, activePanelScene(true, false, false, false))
    }
}
