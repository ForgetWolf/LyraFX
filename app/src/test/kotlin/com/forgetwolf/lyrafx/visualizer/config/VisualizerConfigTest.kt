package com.forgetwolf.lyrafx.visualizer.config

import org.junit.Assert.*
import org.junit.Test

class VisualizerConfigTest {
    @Test fun oldBackupsKeepIslandDisabled() {
        val data = VisualizerConfig(enabled = true).encode() - LyraFXKeys.ISLAND
        assertFalse(VisualizerConfig.decode(data).islandEnabled)
    }

    @Test fun roundTripPreservesAllSettings() {
        val input = VisualizerConfig(enabled = true, islandEnabled = true, colorMode = ColorMode.FIXED,
            fixedColor = 0xFF123456.toInt(), backend = CaptureBackend.VISUALIZER,
            layer = DisplayLayer.FOREGROUND, heightPercent = 65, barCount = 48, barWidthPercent = 70)
        assertEquals(input, VisualizerConfig.decode(input.encode()))
    }
    @Test fun missingOrUnknownSchemaDisablesFeature() {
        assertEquals(VisualizerConfig(), VisualizerConfig.decode(emptyMap<String, Any>()))
        val data = VisualizerConfig(enabled = true).encode() + (LyraFXKeys.SCHEMA to 999)
        assertFalse(VisualizerConfig.decode(data).enabled)
    }
    @Test fun invalidEnumsAndTypesUseDefaults() {
        val data = VisualizerConfig().encode() + mapOf(
            LyraFXKeys.COLOR_MODE to 99, LyraFXKeys.BACKEND to -1,
            LyraFXKeys.LAYER to "1", LyraFXKeys.ENABLED to "true",
            LyraFXKeys.FIXED_COLOR to "invalid", LyraFXKeys.COUNT to "48")
        assertEquals(VisualizerConfig(), VisualizerConfig.decode(data))
    }
    @Test fun outOfRangeInputIsClampedForBothReadersAndWriters() {
        val input = VisualizerConfig(heightPercent = -1, barCount = 999, barWidthPercent = 1)
        val expected = VisualizerConfig(heightPercent = 10, barCount = 96, barWidthPercent = 20)
        assertEquals(expected, input.normalized())
        assertEquals(expected, VisualizerConfig.decode(input.encode()))
        val remote = VisualizerConfig().encode() + mapOf(
            LyraFXKeys.HEIGHT to 500, LyraFXKeys.COUNT to -1, LyraFXKeys.WIDTH to 1000)
        assertEquals(VisualizerConfig(heightPercent = 100, barCount = 8, barWidthPercent = 100),
            VisualizerConfig.decode(remote))
    }
    @Test fun removingASettingRestoresItsDefault() {
        val data = VisualizerConfig(barCount = 80).encode() - LyraFXKeys.COUNT
        assertEquals(32, VisualizerConfig.decode(data).barCount)
    }
}
