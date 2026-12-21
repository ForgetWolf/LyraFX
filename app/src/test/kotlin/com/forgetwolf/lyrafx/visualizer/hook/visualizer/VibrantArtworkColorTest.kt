package com.forgetwolf.lyrafx.visualizer.hook.visualizer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VibrantArtworkColorTest {
    @Test fun transparentArtworkHasNoAccent() {
        assertNull(VibrantArtworkColor.pick(intArrayOf(0x00FF0000, 0x000000FF)))
        assertNull(VibrantArtworkColor.pick(intArrayOf()))
    }

    @Test fun grayscaleStaysNeutralInsteadOfBecomingTinted() {
        val color = VibrantArtworkColor.pick(intArrayOf(0xFF000000.toInt(), 0xFFFFFFFF.toInt()))!!
        val r = (color ushr 16) and 255
        assertEquals(r, (color ushr 8) and 255)
        assertEquals(r, color and 255)
        assertTrue(r >= 216)
    }

    @Test fun neutralBackgroundDoesNotWashOutRedAccent() {
        val pixels = IntArray(576) { 0xFF888888.toInt() }
        for (i in 0 until 40) pixels[i] = 0xFFFF0000.toInt()
        val color = VibrantArtworkColor.pick(pixels)!!
        assertTrue(((color ushr 16) and 255) > 220)
        assertTrue(((color ushr 8) and 255) < 60)
        assertTrue((color and 255) < 60)
    }

    @Test fun opposingColorsChooseAnAccentInsteadOfMixingIntoGray() {
        val color = VibrantArtworkColor.pick(intArrayOf(0xFFFF0000.toInt(), 0xFF00FFFF.toInt()))!!
        val channels = listOf((color ushr 16) and 255, (color ushr 8) and 255, color and 255)
        assertTrue(channels.max() - channels.min() > 150)
    }
}
