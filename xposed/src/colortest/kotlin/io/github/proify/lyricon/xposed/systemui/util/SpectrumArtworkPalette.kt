package io.github.proify.lyricon.xposed.systemui.util

import android.graphics.Bitmap

/** Compiled only for the colortest package; no shared mutable scratch buffers. */
internal object SpectrumArtworkPalette {
    fun color(bitmap: Bitmap): Int? = CoverColorExtractor.samplePixelsOrNull(bitmap)
        ?.let { VibrantArtworkColor.pick(it) }
}
