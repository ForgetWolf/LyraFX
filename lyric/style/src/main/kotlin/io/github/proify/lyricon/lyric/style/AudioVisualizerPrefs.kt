package io.github.proify.lyricon.lyric.style

/** Shared by the settings UI and the H4 SystemUI renderer. */
object AudioVisualizerPrefs {
    const val KEY_CAPTURE_BACKEND = "lyric_style_base_visualizer_capture_backend"
    const val BACKEND_AUDIO_POLICY = 0
    const val BACKEND_VISUALIZER = 1
    const val KEY_DISPLAY_LAYER = "lyric_style_base_visualizer_display_layer"
    const val LAYER_BACKGROUND = 0
    const val LAYER_FOREGROUND = 1
    const val KEY_COLOR_MODE = "lyric_style_base_visualizer_color_mode"
    const val KEY_FIXED_COLOR = "lyric_style_base_visualizer_fixed_color"
    const val COLOR_COVER = 0
    const val COLOR_FIXED = 1
    const val COLOR_MONET = 2
    const val DEFAULT_COLOR = 0xFF90CAF9.toInt()

    const val KEY_MAX_HEIGHT_PERCENT = "lyric_style_base_visualizer_max_height_percent"
    const val KEY_BAR_COUNT = "lyric_style_base_visualizer_bar_count"
    const val KEY_BAR_WIDTH_PERCENT = "lyric_style_base_visualizer_bar_width_percent"
    const val MIN_HEIGHT_PERCENT = 10
    const val MAX_HEIGHT_PERCENT = 100
    const val DEFAULT_HEIGHT_PERCENT = 100
    const val MIN_BAR_COUNT = 8
    const val MAX_BAR_COUNT = 96
    const val DEFAULT_BAR_COUNT = 32
    const val MIN_BAR_WIDTH_PERCENT = 20
    const val MAX_BAR_WIDTH_PERCENT = 100
    const val DEFAULT_BAR_WIDTH_PERCENT = 88
    val HEIGHT_PERCENT_RANGE = MIN_HEIGHT_PERCENT..MAX_HEIGHT_PERCENT
    val BAR_COUNT_RANGE = MIN_BAR_COUNT..MAX_BAR_COUNT
    val BAR_WIDTH_PERCENT_RANGE = MIN_BAR_WIDTH_PERCENT..MAX_BAR_WIDTH_PERCENT
    fun clampHeightPercent(value: Int): Int = value.coerceIn(HEIGHT_PERCENT_RANGE)
    fun clampBarCount(value: Int): Int = value.coerceIn(BAR_COUNT_RANGE)
    fun clampBarWidthPercent(value: Int): Int = value.coerceIn(BAR_WIDTH_PERCENT_RANGE)
}
