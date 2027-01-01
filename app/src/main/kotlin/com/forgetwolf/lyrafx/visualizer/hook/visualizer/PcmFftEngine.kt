package com.forgetwolf.lyrafx.visualizer.hook.visualizer

import com.forgetwolf.lyrafx.visualizer.hook.visualizer.SpectrumLimits
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 纯 Kotlin 零 GC 原地基-2 FFT 与单调无重复频段投影引擎。
 * 48 kHz / 4096 点 => 11.72 Hz/bin，覆盖 0..16 kHz 约 1365 个独立正频率 bin。
 */
internal class PcmFftEngine(
    private val sampleRate: Int = SAMPLE_RATE,
) {
    init { require(sampleRate > 0) }

    private val ringPcm = FloatArray(FFT_SIZE)
    private var writePos = 0
    /** Diagnostic state of the most recently processed, DC-removed PCM window. */
    var lastWindowNonSilent = false
        private set

    private val hann = FloatArray(FFT_SIZE) { i ->
        (0.5 - 0.5 * cos(2.0 * PI * i / FFT_SIZE)).toFloat()
    }
    private val bitReverse = IntArray(FFT_SIZE).also { table ->
        val bits = Integer.numberOfTrailingZeros(FFT_SIZE)
        for (i in 0 until FFT_SIZE) {
            table[i] = Integer.reverse(i) ushr (32 - bits)
        }
    }
    private val cosTable = FloatArray(FFT_SIZE / 2) { k ->
        cos(2.0 * PI * k / FFT_SIZE).toFloat()
    }
    private val sinTable = FloatArray(FFT_SIZE / 2) { k ->
        (-sin(2.0 * PI * k / FFT_SIZE)).toFloat()
    }

    private val real = FloatArray(FFT_SIZE)
    private val imag = FloatArray(FFT_SIZE)

    private var cachedBarCount = 0
    private var starts = IntArray(SpectrumLimits.MAX_BAR_COUNT)
    private var ends = IntArray(SpectrumLimits.MAX_BAR_COUNT)

    fun reset() {
        ringPcm.fill(0f)
        writePos = 0
        lastWindowNonSilent = false
    }

    fun process(pcm: ShortArray, samplesRead: Int, output: FloatArray, barCount: Int) {
        require(samplesRead in 0..pcm.size)
        require(barCount in 1..minOf(output.size, SpectrumLimits.MAX_BAR_COUNT))
        val mask = FFT_SIZE - 1
        for (i in 0 until samplesRead) {
            ringPcm[writePos] = pcm[i] * PCM16_INV
            writePos = (writePos + 1) and mask
        }

        // A DC offset is not an audible frequency; remove it before windowing.
        var mean = 0f
        for (sample in ringPcm) mean += sample
        mean /= FFT_SIZE
        var maxAbs = 0f
        var idx = writePos
        for (i in 0 until FFT_SIZE) {
            val s = ringPcm[idx] - mean
            val a = abs(s)
            if (a > maxAbs) maxAbs = a
            val dst = bitReverse[i]
            real[dst] = s * hann[i]
            imag[dst] = 0f
            idx = (idx + 1) and mask
        }

        lastWindowNonSilent = maxAbs >= SILENCE_THRESHOLD
        if (maxAbs < SILENCE_THRESHOLD) {
            output.fill(0f, 0, barCount)
            return
        }

        fftInPlace()
        ensureBuckets(barCount)

        for (band in 0 until barCount) {
            var peak = 0f
            for (bin in starts[band] until ends[band]) {
                val re = real[bin]
                val im = imag[bin]
                val mag = sqrt(re * re + im * im)
                if (mag > peak) peak = mag
            }
            val norm = peak * MAG_NORM
            output[band] = (ln(1f + norm * LOG_GAIN) / LOG_DIVISOR).coerceIn(0f, 1f)
        }
    }

    private fun fftInPlace() {
        var len = 2
        while (len <= FFT_SIZE) {
            val half = len ushr 1
            val step = FFT_SIZE / len
            var i = 0
            while (i < FFT_SIZE) {
                var tw = 0
                for (j in 0 until half) {
                    val wr = cosTable[tw]
                    val wi = sinTable[tw]
                    val even = i + j
                    val odd = even + half
                    val or = real[odd]
                    val oi = imag[odd]
                    val tr = wr * or - wi * oi
                    val ti = wr * oi + wi * or
                    real[odd] = real[even] - tr
                    imag[odd] = imag[even] - ti
                    real[even] += tr
                    imag[even] += ti
                    tw += step
                }
                i += len
            }
            len = len shl 1
        }
    }

    private fun ensureBuckets(barCount: Int) {
        if (cachedBarCount == barCount) return
        if (starts.size < barCount) {
            starts = IntArray(barCount)
            ends = IntArray(barCount)
        }
        val bins = FFT_SIZE / 2
        val minUpper = minOf(bins.toLong(), 1L + barCount)
        val upper = (TARGET_MAX_FREQ_HZ.toLong() * FFT_SIZE / sampleRate + 1L)
            .coerceIn(minUpper, bins.toLong()).toInt()
        var cursor = 1
        for (band in 0 until barCount) {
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
        cachedBarCount = barCount
    }

    companion object {
        const val SAMPLE_RATE = 48_000
        const val FFT_SIZE = 4096
        const val HOP_SIZE = 1536
        private const val TARGET_MAX_FREQ_HZ = 16_000
        private const val PCM16_INV = 1f / 32768f
        private const val SILENCE_THRESHOLD = 1e-4f
        private const val MAG_NORM = 4f / FFT_SIZE
        private const val LOG_GAIN = 128f
        private const val LOG_DIVISOR = 4.86f
    }
}
