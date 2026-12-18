package com.forgetwolf.lyrafx.visualizer.config

/** Pure Kotlin wire contract shared by the app and SystemUI. */
object LyraFXKeys {
    const val GROUP = "lyrafx_visualizer"
    const val SCHEMA = "schema_version"
    const val VERSION = 1
    const val ENABLED = "enabled"
    const val ISLAND = "island_enabled"
    const val COLOR_MODE = "color_mode"
    const val FIXED_COLOR = "fixed_color"
    const val BACKEND = "capture_backend"
    const val LAYER = "display_layer"
    const val HEIGHT = "height_percent"
    const val COUNT = "bar_count"
    const val WIDTH = "bar_width_percent"
}
enum class ColorMode(val wire: Int) { COVER(0), FIXED(1), MONET(2) }
enum class CaptureBackend(val wire: Int) { AUDIO_POLICY(0), VISUALIZER(1) }
enum class DisplayLayer(val wire: Int) { BACKGROUND(0), FOREGROUND(1) }

data class VisualizerConfig(
    val enabled: Boolean = false,
    val islandEnabled: Boolean = false,
    val colorMode: ColorMode = ColorMode.COVER,
    val fixedColor: Int = 0xFF90CAF9.toInt(),
    val backend: CaptureBackend = CaptureBackend.AUDIO_POLICY,
    val layer: DisplayLayer = DisplayLayer.BACKGROUND,
    val heightPercent: Int = 100,
    val barCount: Int = 32,
    val barWidthPercent: Int = 88,
) {
    fun normalized() = copy(heightPercent = heightPercent.coerceIn(10, 100),
        barCount = barCount.coerceIn(8, 96), barWidthPercent = barWidthPercent.coerceIn(20, 100))

    fun encode(): Map<String, Any> = normalized().let { c -> mapOf(
        LyraFXKeys.SCHEMA to LyraFXKeys.VERSION, LyraFXKeys.ENABLED to c.enabled, LyraFXKeys.ISLAND to c.islandEnabled,
        LyraFXKeys.COLOR_MODE to c.colorMode.wire, LyraFXKeys.FIXED_COLOR to c.fixedColor,
        LyraFXKeys.BACKEND to c.backend.wire, LyraFXKeys.LAYER to c.layer.wire,
        LyraFXKeys.HEIGHT to c.heightPercent, LyraFXKeys.COUNT to c.barCount,
        LyraFXKeys.WIDTH to c.barWidthPercent,
    ) }
    companion object {
        fun decode(values: Map<String, *>): VisualizerConfig {
            if (values[LyraFXKeys.SCHEMA] != LyraFXKeys.VERSION) return VisualizerConfig()
            return VisualizerConfig(
                enabled = values[LyraFXKeys.ENABLED] as? Boolean ?: false,
                islandEnabled = values[LyraFXKeys.ISLAND] as? Boolean ?: false,
                colorMode = ColorMode.entries.firstOrNull { it.wire == values[LyraFXKeys.COLOR_MODE] } ?: ColorMode.COVER,
                fixedColor = values[LyraFXKeys.FIXED_COLOR] as? Int ?: 0xFF90CAF9.toInt(),
                backend = CaptureBackend.entries.firstOrNull { it.wire == values[LyraFXKeys.BACKEND] } ?: CaptureBackend.AUDIO_POLICY,
                layer = DisplayLayer.entries.firstOrNull { it.wire == values[LyraFXKeys.LAYER] } ?: DisplayLayer.BACKGROUND,
                heightPercent = values[LyraFXKeys.HEIGHT] as? Int ?: 100,
                barCount = values[LyraFXKeys.COUNT] as? Int ?: 32,
                barWidthPercent = values[LyraFXKeys.WIDTH] as? Int ?: 88,
            ).normalized()
        }
    }
}
