package com.forgetwolf.lyrafx.visualizer.hook.visualizer

/** Bounds used to allocate reusable FFT/render buffers. No preferences are read here. */
internal object SpectrumLimits {
    const val MIN_BAR_COUNT = 8
    const val MAX_BAR_COUNT = 96
    const val DEFAULT_BAR_COUNT = 32
    const val DEFAULT_HEIGHT_PERCENT = 100
    const val DEFAULT_BAR_WIDTH_PERCENT = 88
    fun clampHeightPercent(value: Int) = value.coerceIn(10, 100)
    fun clampBarWidthPercent(value: Int) = value.coerceIn(20, 100)
    fun clampBarCount(value: Int) = value.coerceIn(MIN_BAR_COUNT, MAX_BAR_COUNT)
}
