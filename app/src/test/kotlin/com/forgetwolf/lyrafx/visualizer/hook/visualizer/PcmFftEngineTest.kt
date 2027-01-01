package com.forgetwolf.lyrafx.visualizer.hook.visualizer

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class PcmFftEngineTest {
    @Test fun silenceProducesZeroLevels() {
        val engine = PcmFftEngine()
        val pcm = ShortArray(PcmFftEngine.HOP_SIZE)
        val out = FloatArray(96) { 1f }
        engine.process(pcm, pcm.size, out, 32)
        assertArrayEquals(FloatArray(32), out.copyOf(32), 0f)
        assertFalse(engine.lastWindowNonSilent)
    }

    @Test fun sineWavesActivateExpectedFrequencyOrder() {
        val outLow = FloatArray(32)
        val outHigh = FloatArray(32)

        runSine(120.0, outLow, 32)
        runSine(6000.0, outHigh, 32)

        assertTrue(outLow.all { it.isFinite() && it in 0f..1f })
        assertTrue(outHigh.all { it.isFinite() && it in 0f..1f })
        val lowPeakIndex = outLow.indices.maxBy { outLow[it] }
        val highPeakIndex = outHigh.indices.maxBy { outHigh[it] }
        assertTrue("Expected low peak > 0.3, was ${outLow[lowPeakIndex]}", outLow[lowPeakIndex] > 0.3f)
        assertTrue("Expected high peak > 0.3, was ${outHigh[highPeakIndex]}", outHigh[highPeakIndex] > 0.3f)
        assertTrue("Expected low index ($lowPeakIndex) < high index ($highPeakIndex)", lowPeakIndex < highPeakIndex)
    }

    @Test fun dynamicBarCountsRemainBounded() {
        val engine = PcmFftEngine()
        val pcm = ShortArray(PcmFftEngine.FFT_SIZE) { i ->
            (sin(2.0 * PI * 440.0 * i / PcmFftEngine.SAMPLE_RATE) * 16000.0).toInt().toShort()
        }
        val out = FloatArray(96)
        for (bars in intArrayOf(8, 32, 64, 96)) {
            engine.process(pcm, pcm.size, out, bars)
            for (i in 0 until bars) {
                assertTrue(out[i].isFinite() && out[i] in 0f..1f)
            }
            assertTrue((0 until bars).any { out[it] > 0.2f })
        }
    }

    @Test fun constantDcOffsetIsSilent() {
        val engine = PcmFftEngine()
        val pcm = ShortArray(PcmFftEngine.FFT_SIZE) { 4000 }
        val output = FloatArray(32) { 1f }
        engine.process(pcm, pcm.size, output, output.size)
        assertArrayEquals(FloatArray(32), output, 0f)
        assertFalse(engine.lastWindowNonSilent)
    }

    @Test fun dcOffsetDoesNotChangeToneSpectrum() {
        val pcm = ShortArray(PcmFftEngine.FFT_SIZE) { i ->
            (sin(2.0 * PI * 440.0 * i / PcmFftEngine.SAMPLE_RATE) * 10000).toInt().toShort()
        }
        val offset = ShortArray(pcm.size) { (pcm[it] + 4000).toShort() }
        val expected = FloatArray(32)
        val actual = FloatArray(32)
        PcmFftEngine().process(pcm, pcm.size, expected, 32)
        PcmFftEngine().process(offset, offset.size, actual, 32)
        assertArrayEquals(expected, actual, 0.001f)
    }

    @Test fun resetDropsPreviousTrackSamples() {
        val engine = PcmFftEngine()
        val pcm = ShortArray(PcmFftEngine.FFT_SIZE) { i ->
            (sin(2.0 * PI * 440.0 * i / PcmFftEngine.SAMPLE_RATE) * 16000).toInt().toShort()
        }
        val output = FloatArray(32)
        engine.process(pcm, pcm.size, output, 32)
        assertTrue(output.any { it > 0.2f })
        assertTrue(engine.lastWindowNonSilent)
        engine.reset()
        assertFalse(engine.lastWindowNonSilent)
        engine.process(ShortArray(0), 0, output, 32)
        assertArrayEquals(FloatArray(32), output, 0f)
    }

    private fun runSine(freqHz: Double, out: FloatArray, barCount: Int) {
        val engine = PcmFftEngine()
        val pcm = ShortArray(PcmFftEngine.FFT_SIZE) { i ->
            (sin(2.0 * PI * freqHz * i / PcmFftEngine.SAMPLE_RATE) * 20000.0).toInt().toShort()
        }
        engine.process(pcm, pcm.size, out, barCount)
    }
}
