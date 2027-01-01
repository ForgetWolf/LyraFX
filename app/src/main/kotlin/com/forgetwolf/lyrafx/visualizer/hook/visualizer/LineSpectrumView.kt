package com.forgetwolf.lyrafx.visualizer.hook.visualizer

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.view.View
import com.forgetwolf.lyrafx.visualizer.hook.visualizer.SpectrumLimits
import kotlin.math.exp

/** Flat-ended bars spanning the entire host panel; no additional insets or margins. */
internal class LineSpectrumView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val targets = FloatArray(SpectrumLimits.MAX_BAR_COUNT)
    private val levels = FloatArray(SpectrumLimits.MAX_BAR_COUNT)
    private val lines = FloatArray(SpectrumLimits.MAX_BAR_COUNT * 4)
    private var heightPercent = SpectrumLimits.DEFAULT_HEIGHT_PERCENT
    private var barCount = SpectrumLimits.DEFAULT_BAR_COUNT
    private var barWidthPercent = SpectrumLimits.DEFAULT_BAR_WIDTH_PERCENT
    private var lastFrame = 0L
    private var lastSample = 0L
    private var running = false
    private var presentationVisible = true
    private var traceFirstDraw = false
    private var traceFirstSampleDraw = false
    private var traceFirstPixelDraw = false
    private var traceFirstPixelTarget = false
    private var diagnosticTicket = -1
    private var diagnosticPacket = 0

    fun setDiagnosticFrame(ticket: Int, readIndex: Int) {
        if (diagnosticTicket != ticket) traceFirstPixelTarget = true
        diagnosticTicket = ticket
        diagnosticPacket = readIndex
    }

    private fun tracePixelTarget() {
        if (!traceFirstPixelTarget || height <= 0) return
        val maxHeight = height * (heightPercent / 100f)
        if ((0 until barCount).any { targets[it] * maxHeight >= 1f }) {
            traceFirstPixelTarget = false
            PanelTiming.event("view.first-pixel-height-target", "view=${PanelTiming.id(this)} ticket=$diagnosticTicket packet=$diagnosticPacket")
        }
    }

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
        val height = SpectrumLimits.clampHeightPercent(heightPercent)
        val count = SpectrumLimits.clampBarCount(barCount)
        val width = SpectrumLimits.clampBarWidthPercent(barWidthPercent)
        if (this.heightPercent == height && this.barCount == count && this.barWidthPercent == width) return
        if (this.barCount != count) {
            targets.fill(0f)
            levels.fill(0f)
        }
        this.heightPercent = height
        this.barCount = count
        this.barWidthPercent = width
        paint.isAntiAlias = width < 100
        if (running && presentationVisible) postInvalidateOnAnimation()
    }

    fun submit(values: FloatArray, count: Int) {
        if (count != barCount) return
        values.copyInto(targets, endIndex = count)
        lastSample = SystemClock.uptimeMillis()
        tracePixelTarget()
        if (running && presentationVisible) postInvalidateOnAnimation()
    }

    /** Hide without stopping capture; incoming samples keep the next visible frame current. */
    fun setPresentationVisible(value: Boolean) {
        if (presentationVisible == value) return
        PanelTiming.event("view.presentation", "view=${PanelTiming.id(this)} visible=$value running=$running sampleAge=${if (lastSample == 0L) -1 else SystemClock.uptimeMillis() - lastSample}")
        presentationVisible = value
        traceFirstDraw = value
        traceFirstSampleDraw = value
        traceFirstPixelDraw = value
        lastFrame = 0L
        if (value && running) targets.copyInto(levels)
        visibility = if (running && value) VISIBLE else GONE
        if (running && value) postInvalidateOnAnimation()
    }

    fun setRunning(value: Boolean) {
        if (running == value) return
        PanelTiming.event("view.running", "view=${PanelTiming.id(this)} running=$value presentation=$presentationVisible")
        running = value
        traceFirstDraw = value
        traceFirstSampleDraw = value
        traceFirstPixelDraw = value
        targets.fill(0f)
        levels.fill(0f)
        lastFrame = 0L
        lastSample = 0L
        visibility = if (value && presentationVisible) VISIBLE else GONE
        if (value && presentationVisible) {
            postInvalidateOnAnimation()
        }
    }

    override fun onDraw(canvas: Canvas) {
        if (!running || !presentationVisible) return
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
        if (traceFirstDraw) {
            traceFirstDraw = false
            PanelTiming.event("view.first-draw", "view=${PanelTiming.id(this)} width=$width height=$height sampleAge=${if (lastSample == 0L) -1 else now - lastSample} shown=$isShown alpha=$alpha")
        }
        if (traceFirstSampleDraw && lastSample != 0L) {
            traceFirstSampleDraw = false
            PanelTiming.event("view.first-sample-draw", "view=${PanelTiming.id(this)} sampleAge=${now - lastSample}")
        }
        tracePixelTarget()
        paint.strokeWidth = barWidth
        var moving = false
        var pixelHeightBar = false
        for (i in 0 until barCount) {
            val target = if (now - lastSample > 350) 0f else targets[i]
            val tau = if (target > levels[i]) 45f else 150f
            levels[i] += (target - levels[i]) * (1f - exp(-elapsed / tau))
            if (levels[i] < 0.001f && target == 0f) levels[i] = 0f
            moving = moving || levels[i] > 0f || target > 0f
            pixelHeightBar = pixelHeightBar || levels[i] * maxHeight >= 1f
            val x = i * step + barWidth * 0.5f
            val offset = i * 4
            lines[offset] = x
            lines[offset + 1] = bottom
            lines[offset + 2] = x
            lines[offset + 3] = bottom - levels[i] * maxHeight
        }
        if (traceFirstPixelDraw && pixelHeightBar) {
            traceFirstPixelDraw = false
            PanelTiming.event("view.first-pixel-height-draw", "view=${PanelTiming.id(this)} ticket=$diagnosticTicket packet=$diagnosticPacket sampleAge=${now - lastSample}")
        }
        canvas.drawLines(lines, 0, barCount * 4, paint)
        // New samples restart drawing; silence does not keep a permanent frame loop alive.
        if (moving) postInvalidateOnAnimation()
    }
}
