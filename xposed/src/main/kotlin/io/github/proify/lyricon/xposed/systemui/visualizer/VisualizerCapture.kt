package io.github.proify.lyricon.xposed.systemui.visualizer

import android.media.audiofx.Visualizer
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import io.github.proify.lyricon.xposed.logger.YLog
import io.github.proify.lyricon.lyric.style.AudioVisualizerPrefs
import java.util.concurrent.atomic.AtomicInteger

/** All native effect operations run on a serial worker, never on the SystemUI main thread. */
internal class VisualizerCapture(
    private val onLevels: (FloatArray, Int) -> Unit,
    private val onReady: (Boolean) -> Unit,
) : SpectrumCapture {
    private val main = Handler(Looper.getMainLooper())
    // Visualizer delivers capture callbacks to the constructing thread's Looper.
    private val workerThread = HandlerThread("LyraFX-Visualizer").apply { start() }
    private val worker = Handler(workerThread.looper)
    private val generation = AtomicInteger()
    private var effect: Visualizer? = null // worker only
    private var closed = false // main only
    private val lock = Any()
    private val latest = FloatArray(AudioVisualizerPrefs.MAX_BAR_COUNT)
    private val delivery = FloatArray(AudioVisualizerPrefs.MAX_BAR_COUNT)
    private var pending = false
    private var pendingGeneration = 0
    private var pendingCount = AudioVisualizerPrefs.DEFAULT_BAR_COUNT
    @Volatile private var barCount = AudioVisualizerPrefs.DEFAULT_BAR_COUNT
    private val deliver = Runnable {
        val ticket: Int
        val count: Int
        synchronized(lock) {
            count = pendingCount
            latest.copyInto(delivery, endIndex = count)
            ticket = pendingGeneration
            pending = false
        }
        if (!closed && generation.get() == ticket) onLevels(delivery, count)
    }

    override fun setBarCount(count: Int) {
        barCount = AudioVisualizerPrefs.clampBarCount(count)
    }

    override fun start(uid: Int) {
        if (closed) return
        val ticket = generation.incrementAndGet()
        worker.post {
            releaseEffect()
            if (generation.get() != ticket) return@post
            try {
                val visualizer = Visualizer(0)
                effect = visualizer // release even when any subsequent setup operation fails
                check(visualizer.setEnabled(false) == Visualizer.SUCCESS)
                check(visualizer.setCaptureSize(Visualizer.getCaptureSizeRange()[1]) == Visualizer.SUCCESS)
                check(visualizer.setScalingMode(Visualizer.SCALING_MODE_NORMALIZED) == Visualizer.SUCCESS)
                val hasPeakMeter = runCatching {
                    visualizer.setMeasurementMode(Visualizer.MEASUREMENT_MODE_PEAK_RMS) == Visualizer.SUCCESS
                }.getOrDefault(false)
                val measurement = Visualizer.MeasurementPeakRms()
                val levels = FloatArray(AudioVisualizerPrefs.MAX_BAR_COUNT)
                val bands = FftBands()
                check(visualizer.setDataCaptureListener(object : Visualizer.OnDataCaptureListener {
                    override fun onWaveFormDataCapture(v: Visualizer, bytes: ByteArray, rate: Int) = Unit
                    override fun onFftDataCapture(v: Visualizer, fft: ByteArray, rate: Int) {
                        if (generation.get() != ticket || fft.size < 4 || fft.size % 2 != 0) return
                        val count = barCount
                        val silent = hasPeakMeter && runCatching {
                            v.getMeasurementPeakRms(measurement) == Visualizer.SUCCESS &&
                                measurement.mPeak < SILENCE_PEAK_MB
                        }.getOrDefault(false)
                        if (silent) {
                            levels.fill(0f, 0, count)
                        } else {
                            bands.project(fft, levels, count, rate)
                        }
                        synchronized(lock) {
                            if (generation.get() != ticket) return
                            levels.copyInto(latest, endIndex = count)
                            pendingCount = count
                            pendingGeneration = ticket
                            if (!pending) {
                                pending = true
                                main.post(deliver)
                            }
                        }
                    }
                }, Visualizer.getMaxCaptureRate().coerceAtMost(30_000), false, true) == Visualizer.SUCCESS)
                check(visualizer.setEnabled(true) == Visualizer.SUCCESS)
                if (generation.get() != ticket) releaseEffect()
                else main.post { if (generation.get() == ticket && !closed) onReady(true) }
            } catch (error: Exception) {
                captureFailed(ticket, error)
            } catch (error: LinkageError) {
                captureFailed(ticket, error)
            }
        }
    }

    override fun stop() {
        if (closed) return
        generation.incrementAndGet()
        main.removeCallbacks(deliver)
        synchronized(lock) { pending = false }
        worker.post { releaseEffect() }
    }

    override fun close() {
        if (closed) return
        stop()
        closed = true
        workerThread.quitSafely() // queued release completes asynchronously
    }

    private fun captureFailed(ticket: Int, error: Throwable) {
        releaseEffect()
        YLog.error("AudioVisualizer", "Global FFT capture unavailable", error)
        main.post { if (generation.get() == ticket && !closed) onReady(false) }
    }

    private fun releaseEffect() {
        val current = effect
        effect = null
        if (current != null) {
            runCatching { current.setEnabled(false) }
            runCatching { current.release() }
        }
    }

    companion object {
        // -60 dBFS: suppresses normalized mixer quantization noise when playback is offloaded.
        private const val SILENCE_PEAK_MB = -6000
    }
}
