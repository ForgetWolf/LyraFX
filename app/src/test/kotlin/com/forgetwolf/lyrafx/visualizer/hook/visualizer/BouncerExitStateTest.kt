package com.forgetwolf.lyrafx.visualizer.hook.visualizer

import org.junit.Assert.*
import org.junit.Test

class BouncerExitStateTest {
    @Test fun acceptsOnlyNewNonNullTokenAndSameOwner() {
        val state = BouncerExitState()
        val owner = Any()
        val token = Any()
        assertFalse(state.accept(owner, null, null))
        assertFalse(state.accept(owner, token, token))
        assertTrue(state.accept(owner, null, token))
        assertTrue(state.isActive(owner, token))
        assertFalse(state.isActive(Any(), token))
        assertFalse(state.isActive(owner, Any()))
        assertFalse(state.isActive(owner, null))
    }

    @Test fun reshowRevokesExitEvenWhenHostRetainsOldToken() {
        val state = BouncerExitState()
        val owner = Any()
        val old = Any()
        assertTrue(state.accept(owner, null, old))
        state.clear()
        assertFalse(state.isActive(owner, old))
        assertFalse(state.accept(owner, old, old))
        val next = Any()
        assertTrue(state.accept(owner, old, next))
        assertFalse(state.isActive(owner, old))
        assertTrue(state.isActive(owner, next))
    }
}
