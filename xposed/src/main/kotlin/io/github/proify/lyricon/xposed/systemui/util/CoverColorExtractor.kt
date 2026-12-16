/*
 * Copyright 2026 Proify, Tomakino
 * Licensed under the Apache License, Version 2.0
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.proify.lyricon.xposed.systemui.util

import android.graphics.Bitmap
import android.graphics.Color
import androidx.core.graphics.scale
import io.github.proify.lyricon.xposed.logger.YLog

/**
 * 封面取色辅助：解码封面、统计占优色并生成暗化背景色。
 *
 * 采用简单可靠的像素统计（缩小采样 + 平均），不依赖 ColorExtractorImpl 的 K-means 算法，
 * 保证在 SystemUI 进程内稳定运行。
 *
 * @author Tomakino
 * @since 2026
 */
internal object CoverColorExtractor {

    private const val TAG = "CoverColorExtractor"

    /** 采样尺寸（宽=高）。 */
    private const val SAMPLE_SIZE = 24

    /** 忽略低于该透明度的像素。 */
    private const val MIN_ALPHA = 80

    /** 暗化系数：保留色相，略压暗亮度。 */
    private const val DARKEN_FACTOR = 0.5f

    /** 无有效像素时的回退颜色（深靛蓝黑）。 */
    private const val DEFAULT_COLOR = 0xFF20242E.toInt()

    /** 封面主色暗化后的卡片背景色。 */
    fun backdropColor(bitmap: Bitmap): Int = darken(dominantColorOrNull(bitmap) ?: DEFAULT_COLOR, DARKEN_FACTOR)

    /**
     * 像素级占优色统计：缩小到 ~24x24 采样求平均，归一到完整 alpha。
     */
    internal fun dominantColorOrNull(src: Bitmap): Int? {
        val pixels = samplePixelsOrNull(src) ?: return null
        var r = 0L
        var g = 0L
        var b = 0L
        var n = 0L
        for (pixel in pixels) {
            if ((pixel ushr 24) < MIN_ALPHA) continue
            r += (pixel ushr 16) and 0xFF
            g += (pixel ushr 8) and 0xFF
            b += pixel and 0xFF
            n++
        }
        return if (n == 0L) null else Color.rgb((r / n).toInt(), (g / n).toInt(), (b / n).toInt())
    }

    /** Shared worker-only bitmap conversion; only owned copies are recycled. */
    internal fun samplePixelsOrNull(src: Bitmap): IntArray? {
        var snapshot: Bitmap? = null
        var thumbnail: Bitmap? = null
        return try {
            if (src.isRecycled || src.width <= 0 || src.height <= 0) return null
            val copy = src.copy(Bitmap.Config.ARGB_8888, false) ?: return null
            snapshot = copy
            val small = copy.scale(SAMPLE_SIZE, SAMPLE_SIZE)
            thumbnail = small
            IntArray(SAMPLE_SIZE * SAMPLE_SIZE).also {
                small.getPixels(it, 0, SAMPLE_SIZE, 0, 0, SAMPLE_SIZE, SAMPLE_SIZE)
            }
        } catch (_: Exception) {
            YLog.warning(TAG, "cover sampling failed")
            null
        } finally {
            if (thumbnail !== snapshot) thumbnail?.recycle()
            snapshot?.recycle()
        }
    }

    /** 把颜色压暗到深色区间（保留色相，仅降低亮度）。 */
    private fun darken(color: Int, factor: Float): Int {
        val r = (Color.red(color) * factor).toInt().coerceIn(0, 255)
        val g = (Color.green(color) * factor).toInt().coerceIn(0, 255)
        val b = (Color.blue(color) * factor).toInt().coerceIn(0, 255)
        return Color.argb(255, r, g, b)
    }
}
