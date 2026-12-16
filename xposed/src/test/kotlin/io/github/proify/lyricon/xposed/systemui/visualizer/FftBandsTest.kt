package io.github.proify.lyricon.xposed.systemui.visualizer

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test

class FftBandsTest {
    @Test fun everyBinBelow16kBelongsToExactlyOneBar() {
        val fft = ByteArray(1024)
        val result = FloatArray(96)
        val bands = FftBands()
        for (count in listOf(8, 32, 64, 96)) {
            for (bin in 1..341) {
                fft.fill(0)
                fft[bin * 2] = 127
                bands.project(fft, result, count, 48_000_000)
                assertEquals("count=$count bin=$bin", 1, (0 until count).count { result[it] > 0f })
                if (bin == 1) assertTrue(result[0] > 0f)
                if (bin == 2 && count >= 32) assertTrue(result[1] > 0f)
            }
            fft.fill(0)
            fft[900] = 127 // bin 450: above the 16 kHz ceiling at 48 kHz
            bands.project(fft, result, count, 48_000_000)
            assertTrue((0 until count).all { result[it] == 0f })
        }
    }

    @Test fun tinyFftsAndInvalidRatesRemainFiniteWithReusableOutput() {
        val bands = FftBands()
        val result = FloatArray(96)
        for (size in listOf(4, 128, 1024)) {
            for (rate in listOf(0, -1, 44_100_000, 48_000_000, 192_000_000)) {
                for (count in listOf(96, 8, 32, 64, 96)) {
                    result.fill(-7f)
                    bands.project(ByteArray(size) { (-128).toByte() }, result, count, rate)
                    assertTrue((0 until count).all { result[it].isFinite() && result[it] in 0f..1f })
                    assertTrue((count until result.size).all { result[it] == -7f })
                }
            }
        }
    }

    @Test fun highRateExtendsCeilingToRetainOneBinPerBar() {
        val bands = FftBands()
        val fft = ByteArray(1024)
        val result = FloatArray(96)
        for (bin in 1..96) {
            fft.fill(0)
            fft[bin * 2] = 127
            bands.project(fft, result, 96, 192_000_000)
            assertTrue(result[bin - 1] > 0f)
            assertEquals(1, result.count { it > 0f })
        }
        fft.fill(0)
        fft[194] = 127 // bin 97 must lie outside the expanded range
        bands.project(fft, result, 96, 192_000_000)
        assertArrayEquals(FloatArray(96), result, 0f)
    }

    @Test fun silenceAndDcDoNotCreateFakeActivity() {
        val fft = ByteArray(1024)
        val result = FloatArray(32)
        val bands = FftBands()
        bands.project(fft, result)
        assertArrayEquals(FloatArray(32), result, 0f)
        fft[0] = 127
        fft[1] = 127
        bands.project(fft, result)
        assertArrayEquals(FloatArray(32), result, 0f)
    }

    @Test fun signedComplexBinsProduceBoundedLevelsAndClearOnSilence() {
        val fft = ByteArray(1024)
        val result = FloatArray(32)
        val bands = FftBands()
        fft[20] = (-128).toByte()
        fft[21] = (-128).toByte()
        bands.project(fft, result)
        assertTrue(result.any { it > 0f })
        assertTrue(result.all { it.isFinite() && it in 0f..1f })
        bands.project(ByteArray(256), result) // format changes rebuild the bin ranges
        assertArrayEquals(FloatArray(32), result, 0f)
    }
}
