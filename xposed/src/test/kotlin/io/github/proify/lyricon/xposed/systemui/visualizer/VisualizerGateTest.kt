package io.github.proify.lyricon.xposed.systemui.visualizer

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VisualizerGateTest {
    private val locked = VisualizerGate(true, true, true, false, true, false, false, false, true)

    @Test fun lockscreenAndNotificationCenterAreIndependentSurfaces() {
        assertTrue(locked.capture)
        assertTrue(locked.copy(keyguard = false, notificationVisible = true).capture)
        assertFalse(locked.copy(keyguard = false).capture)
    }

    @Test fun passwordSurfaceAllowsSpectrumButControlCenterAndAodStillOverrideIt() {
        val password = locked.copy(keyguard = false, notificationVisible = false, bouncer = true)
        assertTrue(password.capture)
        assertFalse(password.copy(controlCenterVisible = true).capture)
        assertFalse(password.copy(dozing = true).capture)
        assertFalse(password.copy(awake = false).capture)
        assertFalse(password.copy(blocked = true).capture)
    }

    @Test fun sleepAodAndBlockedStatesOverrideBothSurfaces() {
        val both = locked.copy(notificationVisible = true)
        listOf(
            both.copy(enabled = false), both.copy(attached = false), both.copy(awake = false),
            both.copy(dozing = true), both.copy(blocked = true),
            both.copy(controlCenterVisible = true), both.copy(playing = false),
        ).forEach { assertFalse(it.toString(), it.capture) }
    }
}
