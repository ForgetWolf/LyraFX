package io.github.proify.lyricon.xposed.systemui.visualizer

import io.github.proify.lyricon.lyric.style.AudioVisualizerPrefs
import kotlin.math.ln
import kotlin.math.sqrt

/** Disjoint positive-frequency buckets: single low bins, increasingly wider high bands. */
internal class FftBands {
    private var captureSize = 0
    private var cachedBarCount = 0
    private var cachedRate = 0
    private var starts = IntArray(AudioVisualizerPrefs.MAX_BAR_COUNT)
    private var ends = IntArray(AudioVisualizerPrefs.MAX_BAR_COUNT)

    fun project(
        fft: ByteArray,
        output: FloatArray,
        barCount: Int = output.size,
        samplingRateMhz: Int = DEFAULT_SAMPLING_RATE_MHZ,
    ) {
        require(fft.size >= 4 && fft.size % 2 == 0 && barCount in 1..output.size)
        val rate = if (samplingRateMhz > 0) samplingRateMhz else DEFAULT_SAMPLING_RATE_MHZ
        if (captureSize != fft.size || cachedBarCount != barCount || cachedRate != rate) {
            if (starts.size < barCount) {
                starts = IntArray(barCount)
                ends = IntArray(barCount)
            }
            val bins = fft.size / 2
            val minUpper = minOf(bins.toLong(), 1L + barCount)
            // The 16 kHz ceiling is extended only if necessary to give each bar one bin.
            val upper = (TARGET_MAX_FREQ_MHZ * fft.size / rate + 1L)
                .coerceIn(minUpper, bins.toLong()).toInt()
            val available = upper - 1
            var cursor = 1
            for (band in 0 until barCount) {
                if (available < barCount) {
                    val bin = (1L + band.toLong() * available / barCount).toInt()
                        .coerceIn(1, bins - 1)
                    starts[band] = bin
                    ends[band] = bin + 1
                } else {
                    val remaining = barCount - band
                    val end = if (remaining == 1) upper else {
                        val ratio = Math.pow(upper.toDouble() / cursor, 1.0 / remaining)
                        Math.round(cursor * ratio).toInt()
                            .coerceIn(cursor + 1, upper - (remaining - 1))
                    }
                    starts[band] = cursor
                    ends[band] = end
                    cursor = end
                }
            }
            captureSize = fft.size
            cachedBarCount = barCount
            cachedRate = rate
        }
        for (band in 0 until barCount) {
            var peak = 0f
            for (bin in starts[band] until ends[band]) {
                val real = fft[bin * 2].toFloat()
                val imaginary = fft[bin * 2 + 1].toFloat()
                peak = maxOf(peak, sqrt(real * real + imaginary * imaginary))
            }
            output[band] = (ln(1f + peak) / 5.2f).coerceIn(0f, 1f)
        }
    }

    companion object {
        const val DEFAULT_SAMPLING_RATE_MHZ = 48_000_000
        private const val TARGET_MAX_FREQ_MHZ = 16_000_000L
    }
}
