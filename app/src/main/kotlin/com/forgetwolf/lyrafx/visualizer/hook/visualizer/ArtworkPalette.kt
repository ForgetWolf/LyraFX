package com.forgetwolf.lyrafx.visualizer.hook.visualizer

import android.graphics.Bitmap
import android.graphics.Color

internal object ArtworkPalette {
    fun color(bitmap: Bitmap): Int? {
        if (bitmap.isRecycled || bitmap.width < 1 || bitmap.height < 1) return null
        var red = 0L; var green = 0L; var blue = 0L; var weight = 0L
        // At most 32x32 samples, independent of artwork resolution.
        for (y in 0 until minOf(32, bitmap.height)) {
            for (x in 0 until minOf(32, bitmap.width)) {
                val pixel = bitmap.getPixel(x * bitmap.width / minOf(32, bitmap.width),
                    y * bitmap.height / minOf(32, bitmap.height))
                val alpha = Color.alpha(pixel)
                if (alpha < 80) continue
                red += Color.red(pixel) * alpha.toLong()
                green += Color.green(pixel) * alpha.toLong()
                blue += Color.blue(pixel) * alpha.toLong()
                weight += alpha
            }
        }
        if (weight == 0L) return null
        val hsv = FloatArray(3)
        Color.colorToHSV(Color.rgb((red / weight).toInt(), (green / weight).toInt(), (blue / weight).toInt()), hsv)
        hsv[2] = maxOf(hsv[2], 0.8f)
        return Color.HSVToColor(hsv)
    }
}
