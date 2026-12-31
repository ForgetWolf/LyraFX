package com.forgetwolf.lyrafx.visualizer.hook.visualizer

import org.junit.Assert.*
import org.junit.Test

class IslandBandsTest {
    @Test fun preservesFrequencyOrderAndInput() {
        val input = floatArrayOf(0.1f, 0.2f, 0.3f, 0.4f, 0.5f, 0.6f, 0.7f, 0.8f, 0.9f, 1f)
        val before = input.copyOf()
        val result = FloatArray(5)
        IslandBands.map(input, input.size, result)
        assertArrayEquals(floatArrayOf(0.2f, 0.4f, 0.6f, 0.8f, 1f), result, 0f)
        assertArrayEquals(before, input, 0f)
    }
    @Test fun invalidSamplesAndEmptyInputStayFinite() {
        val result = FloatArray(5) { 1f }
        IslandBands.map(floatArrayOf(Float.NaN, Float.POSITIVE_INFINITY, -1f, 2f, 0f), 5, result)
        assertArrayEquals(floatArrayOf(0f, 0f, 0f, 1f, 0f), result, 0f)
        IslandBands.map(floatArrayOf(), 0, result)
        assertArrayEquals(FloatArray(5), result, 0f)
    }
}
