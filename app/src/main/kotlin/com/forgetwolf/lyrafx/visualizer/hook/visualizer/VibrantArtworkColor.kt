package com.forgetwolf.lyrafx.visualizer.hook.visualizer

import kotlin.math.abs
import kotlin.math.roundToInt

/** Experimental cover accent selection. All scratch arrays are local to a single request. */
internal object VibrantArtworkColor {
    fun pick(pixels: IntArray): Int? {
        val weights = FloatArray(24)
        val reds = FloatArray(24)
        val greens = FloatArray(24)
        val blues = FloatArray(24)
        val hsv = FloatArray(3)
        var totalR = 0L
        var totalG = 0L
        var totalB = 0L
        var count = 0
        for (pixel in pixels) {
            if ((pixel ushr 24) < 80) continue
            val r = (pixel ushr 16) and 255
            val g = (pixel ushr 8) and 255
            val b = pixel and 255
            totalR += r
            totalG += g
            totalB += b
            count++
            toHsv(r.toFloat(), g.toFloat(), b.toFloat(), hsv)
            if (hsv[1] < 0.15f || hsv[2] < 0.15f) continue
            val bucket = (hsv[0] / 15f).toInt().coerceIn(0, 23)
            val weight = hsv[1] * hsv[1] * hsv[2]
            weights[bucket] += weight
            reds[bucket] += r * weight
            greens[bucket] += g * weight
            blues[bucket] += b * weight
        }
        if (count == 0) return null
        var best = 0
        for (i in 1 until weights.size) if (weights[i] > weights[best]) best = i
        val weight = weights[best]
        if (weight > 0f) {
            toHsv(reds[best] / weight, greens[best] / weight, blues[best] / weight, hsv)
            hsv[1] = hsv[1].coerceIn(0.45f, 0.90f)
        } else {
            toHsv(totalR.toFloat() / count, totalG.toFloat() / count, totalB.toFloat() / count, hsv)
        }
        hsv[2] = maxOf(hsv[2], 0.85f)
        return fromHsv(hsv)
    }

    private fun toHsv(r: Float, g: Float, b: Float, hsv: FloatArray) {
        val high = maxOf(r, g, b)
        val low = minOf(r, g, b)
        val delta = high - low
        var hue = when {
            delta == 0f -> 0f
            high == r -> 60f * ((g - b) / delta % 6f)
            high == g -> 60f * ((b - r) / delta + 2f)
            else -> 60f * ((r - g) / delta + 4f)
        }
        if (hue < 0f) hue += 360f
        hsv[0] = hue
        hsv[1] = if (high == 0f) 0f else delta / high
        hsv[2] = high / 255f
    }

    private fun fromHsv(hsv: FloatArray): Int {
        val chroma = hsv[2] * hsv[1]
        val h = hsv[0] / 60f
        val x = chroma * (1f - abs(h % 2f - 1f))
        val base = hsv[2] - chroma
        val r: Float
        val g: Float
        val b: Float
        when (h.toInt().coerceIn(0, 5)) {
            0 -> { r = chroma; g = x; b = 0f }
            1 -> { r = x; g = chroma; b = 0f }
            2 -> { r = 0f; g = chroma; b = x }
            3 -> { r = 0f; g = x; b = chroma }
            4 -> { r = x; g = 0f; b = chroma }
            else -> { r = chroma; g = 0f; b = x }
        }
        fun channel(value: Float): Int = ((value + base) * 255f).roundToInt().coerceIn(0, 255)
        return (255 shl 24) or (channel(r) shl 16) or (channel(g) shl 8) or channel(b)
    }
}
