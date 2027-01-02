package com.forgetwolf.lyrafx.visualizer.hook.visualizer

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenOffPolicyTest {
    @Test fun interactiveWakeIgnoresOldOffWithoutWaitingForDisplayOn() {
        // The recorded wake=1 case still had Display.DOZE; no Display.ON gate here.
        assertTrue(ScreenOffPolicy.shouldIgnore(1, true))
        assertTrue(ScreenOffPolicy.shouldIgnore(2, true))
    }

    @Test fun sleepAndAodStillHonorScreenOffEvenIfAnotherSourceLags() {
        for (wake in listOf(0, 3)) {
            assertFalse(ScreenOffPolicy.shouldIgnore(wake, false))
            assertFalse(ScreenOffPolicy.shouldIgnore(wake, true))
        }
        for (wake in listOf(1, 2)) {
            assertFalse(ScreenOffPolicy.shouldIgnore(wake, false))
        }
    }

    @Test fun missingOrUnknownStateKeepsExistingStopBehavior() {
        for (wake in listOf(null, -1, 4)) {
            assertFalse(ScreenOffPolicy.shouldIgnore(wake, true))
        }
        for (wake in listOf(0, 1, 2, 3)) {
            assertFalse(ScreenOffPolicy.shouldIgnore(wake, null))
        }
    }

    @Test fun rapidReversalDoesNotRetainPermissionFromAnEarlierWake() {
        assertTrue(ScreenOffPolicy.shouldIgnore(1, true))
        assertFalse(ScreenOffPolicy.shouldIgnore(3, false))
        assertFalse(ScreenOffPolicy.shouldIgnore(0, false))
        assertTrue(ScreenOffPolicy.shouldIgnore(1, true))
        assertTrue(ScreenOffPolicy.shouldIgnore(2, true))
        assertFalse(ScreenOffPolicy.shouldIgnore(2, false))
    }
}
