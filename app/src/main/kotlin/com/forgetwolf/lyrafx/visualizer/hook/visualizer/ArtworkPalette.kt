package com.forgetwolf.lyrafx.visualizer.hook.visualizer

import android.graphics.Bitmap

/** Bitmap sampling adapter for our original ColorTest accent selector. Called on the artwork worker. */
internal object ArtworkPalette {
    private const val SAMPLE_SIZE = 24

    fun color(bitmap: Bitmap): Int? {
        var software: Bitmap? = null
        var thumbnail: Bitmap? = null
        return try {
            if (bitmap.isRecycled || bitmap.width < 1 || bitmap.height < 1) return null
            // Hardware bitmaps cannot be read with getPixels. Never recycle session-owned artwork.
            val readable = if (bitmap.config == Bitmap.Config.HARDWARE) {
                bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return null
            } else bitmap
            software = readable
            val small = Bitmap.createScaledBitmap(readable, SAMPLE_SIZE, SAMPLE_SIZE, true)
            thumbnail = small
            val pixels = IntArray(SAMPLE_SIZE * SAMPLE_SIZE)
            small.getPixels(pixels, 0, SAMPLE_SIZE, 0, 0, SAMPLE_SIZE, SAMPLE_SIZE)
            VibrantArtworkColor.pick(pixels)
        } catch (_: Exception) {
            null
        } finally {
            if (thumbnail !== bitmap && thumbnail !== software) thumbnail?.recycle()
            if (software !== bitmap) software?.recycle()
        }
    }
}
