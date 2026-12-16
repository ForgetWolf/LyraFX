package io.github.proify.lyricon.xposed.systemui.util

import android.graphics.Bitmap
import android.graphics.Color

/** Original mean-color pipeline for the regular package. */
internal object SpectrumArtworkPalette {
    fun color(bitmap: Bitmap): Int? = CoverColorExtractor.dominantColorOrNull(bitmap)?.let {
        val hsv = FloatArray(3)
        Color.colorToHSV(it, hsv)
        hsv[2] = maxOf(hsv[2], 0.8f)
        Color.HSVToColor(hsv)
    }
}
