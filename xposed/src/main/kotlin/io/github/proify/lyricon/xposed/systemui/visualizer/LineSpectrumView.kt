package io.github.proify.lyricon.xposed.systemui.visualizer

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.view.View
import io.github.proify.lyricon.lyric.style.AudioVisualizerPrefs
import kotlin.math.exp

/** Flat-ended bars spanning the entire host panel; no additional insets or margins. */
internal class LineSpectrumView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val targets = FloatArray(AudioVisualizerPrefs.MAX_BAR_COUNT)
    private val levels = FloatArray(AudioVisualizerPrefs.MAX_BAR_COUNT)
    private val lines = FloatArray(AudioVisualizerPrefs.MAX_BAR_COUNT * 4)
    private var heightPercent = AudioVisualizerPrefs.DEFAULT_HEIGHT_PERCENT
    private var barCount = AudioVisualizerPrefs.DEFAULT_BAR_COUNT
    private var barWidthPercent = AudioVisualizerPrefs.DEFAULT_BAR_WIDTH_PERCENT
    private var lastFrame = 0L
    private var lastSample = 0L
    private var running = false

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        visibility = GONE
        setWillNotDraw(false)
    }

    fun setSpectrumColor(color: Int) {
        paint.color = color
        // Preserve user alpha while retaining the translucent Lineage appearance.
        paint.alpha = (android.graphics.Color.alpha(color) * 0.65f).toInt()
        invalidate()
    }

    fun setConfig(heightPercent: Int, barCount: Int, barWidthPercent: Int) {
        val height = AudioVisualizerPrefs.clampHeightPercent(heightPercent)
        val count = AudioVisualizerPrefs.clampBarCount(barCount)
        val width = AudioVisualizerPrefs.clampBarWidthPercent(barWidthPercent)
        if (this.heightPercent == height && this.barCount == count && this.barWidthPercent == width) return
        if (this.barCount != count) {
            targets.fill(0f)
            levels.fill(0f)
        }
        this.heightPercent = height
        this.barCount = count
        this.barWidthPercent = width
        paint.isAntiAlias = width < 100
        if (running) postInvalidateOnAnimation()
    }

    fun submit(values: FloatArray, count: Int) {
        if (count != barCount) return
        values.copyInto(targets, endIndex = count)
        lastSample = SystemClock.uptimeMillis()
        if (running) postInvalidateOnAnimation()
    }

    fun setRunning(value: Boolean) {
        if (running == value) return
        running = value
        targets.fill(0f)
        levels.fill(0f)
        lastFrame = 0L
        lastSample = 0L
        visibility = if (value) VISIBLE else GONE
        if (value) {
            postInvalidateOnAnimation()
        }
    }

    override fun onDraw(canvas: Canvas) {
        if (!running) return
        val now = SystemClock.uptimeMillis()
        val elapsed = if (lastFrame == 0L) 16f else (now - lastFrame).coerceIn(1, 64).toFloat()
        lastFrame = now
        val totalWidth = width.toFloat()
        val bottom = height.toFloat()
        val maxHeight = bottom * (heightPercent / 100f)
        if (totalWidth <= 0f || maxHeight <= 0f) return
        val duty = barWidthPercent / 100f
        val step = totalWidth / (barCount - 1 + duty)
        val barWidth = step * duty
        paint.strokeWidth = barWidth
        var moving = false
        for (i in 0 until barCount) {
            val target = if (now - lastSample > 350) 0f else targets[i]
            val tau = if (target > levels[i]) 45f else 150f
            levels[i] += (target - levels[i]) * (1f - exp(-elapsed / tau))
            if (levels[i] < 0.001f && target == 0f) levels[i] = 0f
            moving = moving || levels[i] > 0f || target > 0f
            val x = i * step + barWidth * 0.5f
            val offset = i * 4
            lines[offset] = x
            lines[offset + 1] = bottom
            lines[offset + 2] = x
            lines[offset + 3] = bottom - levels[i] * maxHeight
        }
        canvas.drawLines(lines, 0, barCount * 4, paint)
        // New samples restart drawing; silence does not keep a permanent frame loop alive.
        if (moving) postInvalidateOnAnimation()
    }
}
