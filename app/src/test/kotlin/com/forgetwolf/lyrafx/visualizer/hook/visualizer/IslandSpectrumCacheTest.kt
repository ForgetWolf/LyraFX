package com.forgetwolf.lyrafx.visualizer.hook.visualizer

import org.junit.Assert.*
import org.junit.Test

class IslandSpectrumCacheTest {
    @Test fun newSubscriberGetsLatestFrameWithoutAliasingCaptureBuffer() {
        val cache = IslandSpectrumCache()
        cache.begin(10309, 1L)
        val input = floatArrayOf(0.2f, 0.8f)
        assertTrue(cache.update(10309, 1L, input, 2))
        input.fill(0f)
        val first = FloatArray(32)
        val second = FloatArray(32)
        assertEquals(2, cache.copyLatest(10309, 1L, first))
        first.fill(1f)
        assertEquals(2, cache.copyLatest(10309, 1L, second))
        assertArrayEquals(floatArrayOf(0.2f, 0.8f), second.copyOf(2), 0f)
        assertEquals(1L, cache.sequence)
    }

    @Test fun newSessionRejectsLateOldFramesAndHasNoOldImage() {
        val cache = IslandSpectrumCache()
        cache.begin(10309, 1L)
        cache.update(10309, 1L, floatArrayOf(0.8f), 1)
        cache.begin(10309, 2L)
        assertFalse(cache.update(10309, 1L, floatArrayOf(1f), 1))
        assertEquals(0, cache.copyLatest(10309, 2L, FloatArray(32)))
        assertFalse(cache.update(10310, 2L, floatArrayOf(1f), 1))
        assertTrue(cache.update(10309, 2L, floatArrayOf(0.4f), 1))
        cache.clear()
        assertEquals(0, cache.copyLatest(10309, 2L, FloatArray(32)))
    }

    @Test fun replacesInsteadOfQueuingAndSupportsRealSilence() {
        val cache = IslandSpectrumCache()
        cache.begin(10309, 1L)
        cache.update(10309, 1L, floatArrayOf(0.8f), 1)
        cache.update(10309, 1L, floatArrayOf(0f), 1)
        val output = FloatArray(32)
        assertEquals(1, cache.copyLatest(10309, 1L, output))
        assertEquals(0f, output[0], 0f)
        assertEquals(2L, cache.sequence)
    }
}
