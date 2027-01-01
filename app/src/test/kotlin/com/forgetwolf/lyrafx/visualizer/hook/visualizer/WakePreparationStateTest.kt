package com.forgetwolf.lyrafx.visualizer.hook.visualizer

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WakePreparationStateTest {
    @Test fun wakeMustBeObservedAndSteadyAodNeverArmsIt() {
        val state = WakePreparationState()
        assertFalse(state.eligible(0, true, false, true))
        assertFalse(state.eligible(1, true, false, true))
        assertFalse(state.eligible(2, true, false, true))
    }

    @Test fun preparationSpansAodExitWithoutRestartAtFinishedWake() {
        val state = WakePreparationState()
        state.begin()
        assertTrue(state.eligible(1, true, false, true))
        assertTrue(state.eligible(1, true, false, false))
        assertTrue(state.eligible(2, true, true, true))
        // The regular awake capture gate takes over once display and doze are ready.
        assertFalse(state.eligible(2, true, true, false))
        assertFalse(state.active)
    }

    @Test fun sleepCancellationAndUnlockRevokePreparation() {
        for (wakeState in listOf(0, 3)) {
            val state = WakePreparationState()
            state.begin()
            assertFalse(state.eligible(wakeState, true, false, true))
            assertFalse(state.eligible(1, true, false, false))
        }
        val state = WakePreparationState()
        state.begin()
        assertFalse(state.eligible(1, false, false, false))
        state.begin()
        state.clear()
        assertFalse(state.eligible(1, true, false, true))
    }
}
