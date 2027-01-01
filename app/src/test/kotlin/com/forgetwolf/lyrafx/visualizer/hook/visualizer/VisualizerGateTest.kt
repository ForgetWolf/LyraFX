package com.forgetwolf.lyrafx.visualizer.hook.visualizer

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

    @Test fun passwordHidesBackgroundButKeepsCaptureAcrossLayerAndPasswordChanges() {
        val password = locked.copy(bouncer = true, notificationVisible = true, backgroundLayer = true)
        assertTrue(password.capture)
        assertFalse(password.visible)
        val foreground = password.copy(backgroundLayer = false)
        assertTrue(foreground.capture)
        assertTrue(foreground.visible)
        val returned = password.copy(bouncer = false)
        assertTrue(returned.capture)
        assertTrue(returned.visible)
    }

    @Test fun hiddenPasswordStillStopsCaptureOutsideEligiblePlaybackAndScreenStates() {
        val password = locked.copy(keyguard = false, bouncer = true, backgroundLayer = true)
        assertTrue(password.capture)
        assertFalse(password.visible)
        listOf(
            password.copy(enabled = false), password.copy(attached = false),
            password.copy(awake = false), password.copy(dozing = true),
            password.copy(blocked = true), password.copy(controlCenterVisible = true),
            password.copy(playing = false), password.copy(bouncer = false),
        ).forEach {
            assertFalse(it.toString(), it.capture)
            assertFalse(it.toString(), it.visible)
        }
    }

    @Test fun foregroundPasswordStillRespectsCaptureSafetyConditions() {
        val password = locked.copy(keyguard = false, bouncer = true, backgroundLayer = false)
        assertTrue(password.capture)
        listOf(
            password.copy(enabled = false), password.copy(attached = false),
            password.copy(awake = false), password.copy(dozing = true),
            password.copy(blocked = true), password.copy(controlCenterVisible = true),
            password.copy(playing = false),
        ).forEach { assertFalse(it.toString(), it.capture) }
    }
    @Test fun acceptedBouncerExitRestoresOnlyPresentationAndNeverOverridesSafety() {
        val password = locked.copy(bouncer = true, backgroundLayer = true)
        val exiting = password.copy(bouncerExiting = true)
        assertTrue(exiting.capture)
        assertTrue(exiting.visible)
        assertFalse(password.visible)
        assertTrue(exiting.copy(backgroundLayer = false).visible)
        listOf(
            exiting.copy(enabled = false), exiting.copy(attached = false),
            exiting.copy(awake = false), exiting.copy(dozing = true),
            exiting.copy(blocked = true), exiting.copy(controlCenterVisible = true),
            exiting.copy(playing = false),
        ).forEach {
            assertFalse(it.toString(), it.capture)
            assertFalse(it.toString(), it.visible)
        }
    }

    @Test fun initialNotificationDragCapturesBeforePresentationAndKeepsTheSessionOnReveal() {
        val preparing = locked.copy(keyguard = false, notificationPreparing = true)
        assertTrue(preparing.capture)
        assertFalse(preparing.visible)
        val revealed = preparing.copy(notificationVisible = true)
        assertTrue(revealed.capture)
        assertTrue(revealed.visible)
        // Collapsing past the appearance threshold hides but keeps capture until closed.
        assertTrue(revealed.copy(notificationVisible = false).capture)
        assertFalse(revealed.copy(notificationVisible = false).visible)
        val closed = preparing.copy(notificationPreparing = false)
        assertFalse(closed.capture)
        assertFalse(closed.visible)
    }

    @Test fun notificationPreparationNeverOverridesCaptureSafetyOrPasswordVisibility() {
        val preparing = locked.copy(keyguard = false, notificationPreparing = true)
        listOf(
            preparing.copy(enabled = false), preparing.copy(attached = false),
            preparing.copy(awake = false), preparing.copy(dozing = true),
            preparing.copy(blocked = true), preparing.copy(controlCenterVisible = true),
            preparing.copy(playing = false),
        ).forEach {
            assertFalse(it.toString(), it.capture)
            assertFalse(it.toString(), it.visible)
        }
        val password = preparing.copy(bouncer = true, backgroundLayer = true)
        assertTrue(password.capture)
        assertFalse(password.visible)
        assertTrue(password.copy(bouncerExiting = true).visible)
    }

    @Test fun lockscreenWakePreparesWhileDisplayIsStillGated() {
        val waking = locked.copy(awake = false, dozing = true, wakingPreparation = true)
        assertTrue(waking.capture)
        assertFalse(waking.visible)
        val finishing = waking.copy(awake = true)
        assertTrue(finishing.capture)
        assertFalse(finishing.visible)
        val ready = finishing.copy(dozing = false, wakingPreparation = false)
        assertTrue(ready.capture)
        assertTrue(ready.visible)
        assertFalse(waking.copy(wakingPreparation = false).capture)
        assertFalse(waking.copy(keyguard = false, notificationPreparing = true).capture)
    }

    @Test fun wakePreparationStillRespectsPlaybackAttachmentAndHostSafety() {
        val waking = locked.copy(awake = false, dozing = true, wakingPreparation = true)
        listOf(
            waking.copy(enabled = false), waking.copy(attached = false),
            waking.copy(blocked = true), waking.copy(controlCenterVisible = true),
            waking.copy(playing = false),
        ).forEach {
            assertFalse(it.toString(), it.capture)
            assertFalse(it.toString(), it.visible)
        }
        val password = waking.copy(bouncer = true, backgroundLayer = true)
        assertTrue(password.capture)
        assertFalse(password.visible)
        assertFalse(password.copy(awake = true, dozing = false).visible)
    }
}
