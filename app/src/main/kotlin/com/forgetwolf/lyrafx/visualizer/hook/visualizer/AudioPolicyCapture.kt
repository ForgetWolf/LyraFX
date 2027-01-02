package com.forgetwolf.lyrafx.visualizer.hook.visualizer

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import com.forgetwolf.lyrafx.visualizer.hook.visualizer.SpectrumLimits
import com.forgetwolf.lyrafx.visualizer.hook.engine.AudioPolicyPrivilegeHooker
import com.forgetwolf.lyrafx.visualizer.hook.engine.HookLog
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 基于 AudioPolicy + AudioMixingRule (RENDER | LOOP_BACK) 的单 UID 音频回环采集器。
 * - 保留原声输出；Offload 能否进入回环仍取决于目标 ROM 的音频策略；
 * - 停止与释放全部在后台线程完成，绝不阻塞 SystemUI 主线程。
 */
internal class AudioPolicyCapture(
    private val context: Context,
    private val onLevels: (FloatArray, Int) -> Unit,
    private val onReady: (Boolean) -> Unit,
    private val onDiagnosticFrame: ((ticket: Int, readIndex: Int) -> Unit)? = null,
) : SpectrumCapture {

    private val main = Handler(Looper.getMainLooper())
    // A replacement session cannot register until its predecessor has unregistered.
    private val captureExecutor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "LyraFX-PolicyCapture").apply { isDaemon = true }
    }
    private val stopExecutor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "LyraFX-PolicyStop").apply { isDaemon = true }
    }
    private val generation = AtomicInteger()
    private val lock = Any()
    private val latest = FloatArray(SpectrumLimits.MAX_BAR_COUNT)
    private val delivery = FloatArray(SpectrumLimits.MAX_BAR_COUNT)
    private var pending = false
    private var tracedDeliveryTicket = -1
    private var pendingGeneration = 0
    private var pendingReadIndex = 0
    private var pendingCount = SpectrumLimits.DEFAULT_BAR_COUNT
    @Volatile private var barCount = SpectrumLimits.DEFAULT_BAR_COUNT
    @Volatile private var activeSession: Session? = null
    @Volatile private var closed = false

    private val deliver = Runnable {
        val ticket: Int
        val count: Int
        val readIndex: Int
        synchronized(lock) {
            count = pendingCount
            latest.copyInto(delivery, endIndex = count)
            ticket = pendingGeneration
            readIndex = pendingReadIndex
            pending = false
        }
        if (!closed && generation.get() == ticket) {
            if (tracedDeliveryTicket != ticket) {
                tracedDeliveryTicket = ticket
                PanelTiming.event("policy.first-main-delivery", "capture=${PanelTiming.id(this)} ticket=$ticket packet=$readIndex count=$count")
            }
            onDiagnosticFrame?.invoke(ticket, readIndex)
            onLevels(delivery, count)
        }
    }

    override fun setBarCount(count: Int) {
        barCount = SpectrumLimits.clampBarCount(count)
    }

    override fun start(uid: Int) {
        if (closed) return
        stop()
        val ticket = generation.incrementAndGet()
        if (uid < 10000) {
            main.post { if (!closed && generation.get() == ticket) onReady(false) }
            return
        }
        val session = Session(uid, ticket)
        activeSession = session
        session.start()
    }

    override fun stop() {
        if (closed) return
        generation.incrementAndGet()
        main.removeCallbacks(deliver)
        synchronized(lock) { pending = false }
        val current = activeSession
        activeSession = null
        current?.cancel()
    }

    override fun close() {
        if (closed) return
        stop()
        closed = true
        captureExecutor.shutdown()
        stopExecutor.shutdown()
    }

    private inner class Session(
        private val uid: Int,
        private val ticket: Int,
    ) : Runnable {
        private val queuedAt = SystemClock.uptimeMillis()
        private val cancelled = AtomicBoolean(false)
        private val recordLock = Any()
        private var record: AudioRecord? = null
        fun start() { captureExecutor.execute(this) }

        fun cancel() {
            if (!cancelled.compareAndSet(false, true)) return
            stopExecutor.execute {
                synchronized(recordLock) {
                    runCatching { record?.stop() }
                }
            }
        }

        override fun run() {
            if (cancelled.get()) return
            trace("worker-enter", "queueMs=${SystemClock.uptimeMillis() - queuedAt}")
            var started = false
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
                val manager = context.getSystemService(AudioManager::class.java)
                    ?: error("AudioManager unavailable")
                try {
                    attempt(manager, privileged = true, onStarted = { started = true })
                } catch (error: Throwable) {
                    val cause = unwrap(error)
                    // A retry must never swallow VM/framework failures or restart a live stream.
                    if (cause !is Exception && cause !is LinkageError) throw cause
                    if (cancelled.get()) return
                    if (started) throw cause
                    HookLog.warning(TAG, "Privileged AudioPolicy rejected uid=$uid (${cause.javaClass.simpleName}); retrying unprivileged")
                    attempt(manager, privileged = false, onStarted = { started = true })
                }
            } catch (error: Exception) {
                val cause = unwrap(error)
                if (cause !is Exception && cause !is LinkageError) throw cause
                if (!cancelled.get()) HookLog.error(TAG, "AudioPolicy session failed uid=$uid", cause)
            } catch (error: LinkageError) {
                if (!cancelled.get()) HookLog.error(TAG, "AudioPolicy linkage unavailable uid=$uid", error)
            } finally {
                notifyReady(false)
            }
        }

        @SuppressLint("BlockedPrivateApi")
        private fun attempt(manager: AudioManager, privileged: Boolean, onStarted: () -> Unit) {
            if (cancelled.get()) return
            var policy: Any? = null
            var policyClass: Class<*>? = null
            var registered = false
            try {
                val ruleClass = Class.forName("android.media.audiopolicy.AudioMixingRule")
                val ruleBuilderClass = Class.forName("android.media.audiopolicy.AudioMixingRule\$Builder")
                val ruleBuilder = ruleBuilderClass.getConstructor().newInstance()
                ruleBuilderClass.getMethod("setTargetMixRole", Int::class.javaPrimitiveType).invoke(ruleBuilder, 0)
                ruleBuilderClass.getMethod("addMixRule", Int::class.javaPrimitiveType, Any::class.java).invoke(ruleBuilder, 4, uid)

                val attrBuilder = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                if (privileged) {
                    AudioAttributes.Builder::class.java
                        .getMethod("addTag", String::class.java)
                        .invoke(attrBuilder, AudioPolicyPrivilegeHooker.RULE_TAG)
                }
                val attrs = attrBuilder.build()
                ruleBuilderClass.getMethod("addRule", AudioAttributes::class.java, Int::class.javaPrimitiveType)
                    .invoke(ruleBuilder, attrs, 1)
                ruleBuilderClass.getMethod("allowPrivilegedPlaybackCapture", Boolean::class.javaPrimitiveType)
                    .invoke(ruleBuilder, privileged)
                val rule = ruleBuilderClass.getMethod("build").invoke(ruleBuilder)

                val mixClass = Class.forName("android.media.audiopolicy.AudioMix")
                val mixBuilderClass = Class.forName("android.media.audiopolicy.AudioMix\$Builder")
                val mixBuilder = mixBuilderClass.getConstructor(ruleClass).newInstance(rule)
                val format = AudioFormat.Builder()
                    .setSampleRate(AudioPolicyPrivilegeHooker.SAMPLE_RATE)
                    .setEncoding(AudioPolicyPrivilegeHooker.ENCODING)
                    .setChannelMask(AudioPolicyPrivilegeHooker.CHANNEL_MASK)
                    .build()
                mixBuilderClass.getMethod("setFormat", AudioFormat::class.java).invoke(mixBuilder, format)
                mixBuilderClass.getMethod("setRouteFlags", Int::class.javaPrimitiveType)
                    .invoke(mixBuilder, AudioPolicyPrivilegeHooker.ROUTE_RENDER_LOOPBACK)
                val mix = mixBuilderClass.getMethod("build").invoke(mixBuilder)

                val pClass = Class.forName("android.media.audiopolicy.AudioPolicy")
                policyClass = pClass
                val policyBuilderClass = Class.forName("android.media.audiopolicy.AudioPolicy\$Builder")
                val policyBuilder = policyBuilderClass.getConstructor(Context::class.java).newInstance(context)
                policyBuilderClass.getMethod("setLooper", Looper::class.java).invoke(policyBuilder, Looper.getMainLooper())
                policyBuilderClass.getMethod("addMix", mixClass).invoke(policyBuilder, mix)
                policy = policyBuilderClass.getMethod("build").invoke(policyBuilder)

                if (cancelled.get()) return
                trace("register-begin", "privileged=$privileged")
                val result = AudioManager::class.java.getMethod("registerAudioPolicy", pClass).invoke(manager, policy) as Int
                check(result == 0) { "registerAudioPolicy returned $result" }
                registered = true
                trace("register-end")

                val sink = pClass.getMethod("createAudioRecordSink", mixClass).invoke(policy, mix) as AudioRecord?
                    ?: error("createAudioRecordSink returned null")
                trace("sink-created")

                val startedOk = synchronized(recordLock) {
                    if (cancelled.get()) {
                        runCatching { sink.release() }
                        false
                    } else {
                        record = sink
                        check(sink.state == AudioRecord.STATE_INITIALIZED) { "AudioRecord not initialized" }
                        // Diagnostic getters must never fail an otherwise working capture session.
                        runCatching {
                            val rate = sink.sampleRate
                            val frames = sink.bufferSizeInFrames
                            val minBytes = AudioRecord.getMinBufferSize(rate, sink.channelConfiguration, sink.audioFormat)
                            // This ROM's AudioPolicy queries the stereo minimum even for a mono mix.
                            val policyMinBytes = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_STEREO, sink.audioFormat)
                            trace("buffer-config", "rate=$rate channels=${sink.channelCount} channelMask=${sink.channelConfiguration} encoding=${sink.audioFormat} frames=$frames capacityMs=${frames * 1000L / rate.coerceAtLeast(1)} minBytes=$minBytes policyStereoMinBytes=$policyMinBytes readSamples=${PcmFftEngine.HOP_SIZE} fftSamples=${PcmFftEngine.FFT_SIZE}")
                        }
                        trace("start-begin")
                        sink.startRecording()
                        check(sink.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "AudioRecord did not start" }
                        trace("start-end")
                        true
                    }
                }
                if (!startedOk) return

                onStarted()
                notifyReady(true)
                HookLog.info(TAG, "AudioPolicy capture active uid=$uid privileged=$privileged")

                val readBuf = ShortArray(PcmFftEngine.HOP_SIZE)
                val levels = FloatArray(SpectrumLimits.MAX_BAR_COUNT)
                val fft = PcmFftEngine(AudioPolicyPrivilegeHooker.SAMPLE_RATE)

                var tracedPcm = false
                var tracedFft = false
                var tracedNonSilent = false
                var tracedNonZero = false
                var readIndex = 0
                while (!cancelled.get() && generation.get() == ticket) {
                    val readStartedAt = if (readIndex < 8) SystemClock.uptimeMillis() else 0L
                    val read = sink.read(readBuf, 0, readBuf.size, AudioRecord.READ_BLOCKING)
                    val readFinishedAt = if (readIndex < 8) SystemClock.uptimeMillis() else 0L
                    if (cancelled.get() || generation.get() != ticket) break
                    check(read > 0) { "AudioRecord.read returned $read" }
                    readIndex++
                    if (readIndex <= 8) {
                        // Counts only: distinguish actual zero PCM from FFT thresholding,
                        // without recording audio samples or amplitudes.
                        var nonZeroSamples = 0
                        for (i in 0 until read) if (readBuf[i] != 0.toShort()) nonZeroSamples++
                        trace("startup-read", "packet=$readIndex samples=$read readMs=${readFinishedAt - readStartedAt} nonZeroSamples=$nonZeroSamples")
                    }
                    if (!tracedPcm) {
                        tracedPcm = true
                        PanelTiming.event("policy.first-pcm", "capture=${PanelTiming.id(this@AudioPolicyCapture)} ticket=$ticket packet=$readIndex samples=$read")
                    }
                    val count = barCount
                    fft.process(readBuf, read, levels, count)
                    if (!tracedFft) {
                        tracedFft = true
                        PanelTiming.event("policy.first-process-returned", "capture=${PanelTiming.id(this@AudioPolicyCapture)} ticket=$ticket packet=$readIndex count=$count")
                    }
                    if (!tracedNonSilent && fft.lastWindowNonSilent) {
                        tracedNonSilent = true
                        PanelTiming.event("policy.first-nonsilent-window", "capture=${PanelTiming.id(this@AudioPolicyCapture)} ticket=$ticket packet=$readIndex")
                    }
                    if (!tracedNonZero && (0 until count).any { levels[it] > 0f }) {
                        tracedNonZero = true
                        PanelTiming.event("policy.first-nonzero-fft", "capture=${PanelTiming.id(this@AudioPolicyCapture)} ticket=$ticket packet=$readIndex")
                    }
                    synchronized(lock) {
                        if (generation.get() != ticket) return
                        levels.copyInto(latest, endIndex = count)
                        pendingCount = count
                        pendingReadIndex = readIndex
                        pendingGeneration = ticket
                        if (!pending) {
                            pending = true
                            main.post(deliver)
                        }
                    }
                }
            } finally {
                synchronized(recordLock) {
                    val current = record
                    record = null
                    if (current != null) {
                        runCatching { current.stop() }
                        runCatching { current.release() }
                    }
                }
                if (registered && policy != null && policyClass != null) {
                    runCatching {
                        AudioManager::class.java.getMethod("unregisterAudioPolicy", policyClass)
                            .invoke(manager, policy)
                    }
                }
            }
        }

        private fun notifyReady(ready: Boolean) {
            main.post {
                if (!closed && generation.get() == ticket) onReady(ready)
            }
        }

        private fun trace(stage: String, detail: String = "") {
            PanelTiming.event("policy.$stage", "capture=${PanelTiming.id(this@AudioPolicyCapture)} ticket=$ticket elapsedMs=${SystemClock.uptimeMillis() - queuedAt} $detail")
        }

        private fun unwrap(error: Throwable): Throwable =
            if (error is InvocationTargetException) error.targetException ?: error else error
    }

    companion object {
        private const val TAG = "AudioPolicyCapture"
    }
}
