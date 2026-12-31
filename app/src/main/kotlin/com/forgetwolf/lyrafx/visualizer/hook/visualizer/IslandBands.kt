package com.forgetwolf.lyrafx.visualizer.hook.visualizer

/** Aggregate into five contiguous frequency regions without mutating the capture delivery buffer. */
internal object IslandBands {
    fun map(input: FloatArray, count: Int, output: FloatArray) {
        val valid = count.coerceIn(0, input.size)
        for (bar in 0..4) {
            val start = bar * valid / 5
            val end = (bar + 1) * valid / 5
            var peak = 0f
            for (i in start until end) if (input[i].isFinite()) peak = maxOf(peak, input[i])
            output[bar] = peak.coerceIn(0f, 1f)
        }
    }
}
