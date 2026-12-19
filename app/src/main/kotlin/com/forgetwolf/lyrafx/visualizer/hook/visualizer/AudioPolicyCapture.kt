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
import com.forgetwolf.lyrafx.visualizer.hook.IslandDiagnostics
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
    private val diagnosticTag: String? = null,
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
    private var pendingAt = 0L
    private var lastDeliveryAt = 0L
    private var lastDeliveryWarningAt = 0L
    @Volatile private var coalescedFrames = 0L
    @Volatile private var maxQueueDelay = 0L
    private fun diagnostic(event: String, details: String) {
        if (diagnosticTag != null) IslandDiagnostics.trace(event, "capture=${System.identityHashCode(this)} tag=$diagnosticTag generation=${generation.get()} $details")
    }
    private var pending = false
    private var pendingGeneration = 0
    private var pendingCount = SpectrumLimits.DEFAULT_BAR_COUNT
    @Volatile private var barCount = SpectrumLimits.DEFAULT_BAR_COUNT
    @Volatile private var activeSession: Session? = null
    @Volatile private var closed = false

    private val deliver = Runnable {
        val ticket: Int
        val count: Int
        val queuedAt: Long
        synchronized(lock) {
            count = pendingCount
            latest.copyInto(delivery, endIndex = count)
            ticket = pendingGeneration
            queuedAt = pendingAt
            pending = false
        }
        if (!closed && generation.get() == ticket) {
            if (diagnosticTag != null) {
                val now = SystemClock.uptimeMillis()
                val delay = now - queuedAt
                maxQueueDelay = maxOf(maxQueueDelay, delay)
                val gap = if (lastDeliveryAt == 0L) 0L else now - lastDeliveryAt
                if ((delay > 120L || gap > 120L) && now - lastDeliveryWarningAt > 1000L) {
                    diagnostic("captureDeliveryGap", "ticket=$ticket queueMs=$delay gapMs=$gap coalesced=$coalescedFrames")
                    lastDeliveryWarningAt = now
                }
                lastDeliveryAt = now
            }
            onLevels(delivery, count)
        } else if (diagnosticTag != null) {
            IslandDiagnostics.count("islandStaleLevelCallbacks")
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
        diagnostic("policyStartRequested", "uid=$uid ticket=$ticket")
        lastDeliveryAt = 0L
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
        if (current != null) diagnostic("policyStopRequested", "session=${current.identity()}")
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
        private val cancelled = AtomicBoolean(false)
        private val recordLock = Any()
        private var record: AudioRecord? = null
        fun identity(): String = "uid=$uid ticket=$ticket cancelled=${cancelled.get()}"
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
            if (cancelled.get()) { diagnostic("policyCancelledBeforeRun", identity()); return }
            diagnostic("policyWorkerStarted", identity())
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
                    diagnostic("policyRetry", "${identity()} cause=${cause.javaClass.simpleName}:${cause.message}")
                    HookLog.warning(TAG, "Privileged AudioPolicy rejected uid=$uid (${cause.javaClass.simpleName}); retrying unprivileged")
                    attempt(manager, privileged = false, onStarted = { started = true })
                }
            } catch (error: Exception) {
                val cause = unwrap(error)
                if (cause !is Exception && cause !is LinkageError) throw cause
                if (!cancelled.get()) { diagnostic("policyFailure", "${identity()} cause=${cause.javaClass.simpleName}:${cause.message}"); HookLog.error(TAG, "AudioPolicy session failed uid=$uid", cause) }
            } catch (error: LinkageError) {
                if (!cancelled.get()) { diagnostic("policyFailure", "${identity()} cause=${error.javaClass.simpleName}:${error.message}"); HookLog.error(TAG, "AudioPolicy linkage unavailable uid=$uid", error) }
            } finally {
                diagnostic("policyWorkerFinished", identity())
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
                val result = AudioManager::class.java.getMethod("registerAudioPolicy", pClass).invoke(manager, policy) as Int
                check(result == 0) { "registerAudioPolicy returned $result" }
                registered = true
                diagnostic("policyRegistered", "${identity()} privileged=$privileged")

                val sink = pClass.getMethod("createAudioRecordSink", mixClass).invoke(policy, mix) as AudioRecord?
                    ?: error("createAudioRecordSink returned null")

                val startedOk = synchronized(recordLock) {
                    if (cancelled.get()) {
                        runCatching { sink.release() }
                        false
                    } else {
                        record = sink
                        check(sink.state == AudioRecord.STATE_INITIALIZED) { "AudioRecord not initialized" }
                        sink.startRecording()
                        check(sink.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "AudioRecord did not start" }
                        true
                    }
                }
                if (!startedOk) return

                onStarted()
                diagnostic("policyRecordStarted", "${identity()} record=${System.identityHashCode(sink)} privileged=$privileged")
                notifyReady(true)
                HookLog.info(TAG, "AudioPolicy capture active uid=$uid privileged=$privileged")

                val readBuf = ShortArray(PcmFftEngine.HOP_SIZE)
                val levels = FloatArray(SpectrumLimits.MAX_BAR_COUNT)
                val fft = PcmFftEngine(AudioPolicyPrivilegeHooker.SAMPLE_RATE)

                var summaryAt = SystemClock.uptimeMillis()
                var reads = 0L
                var zeroReads = 0L
                var maxReadMs = 0L
                var peak = 0
                var firstRead = true
                var firstNonzero = true
                while (!cancelled.get() && generation.get() == ticket) {
                    val readAt = if (diagnosticTag != null) SystemClock.uptimeMillis() else 0L
                    val read = sink.read(readBuf, 0, readBuf.size, AudioRecord.READ_BLOCKING)
                    if (cancelled.get() || generation.get() != ticket) break
                    check(read > 0) { "AudioRecord.read returned $read" }
                    if (diagnosticTag != null) {
                        val now = SystemClock.uptimeMillis()
                        maxReadMs = maxOf(maxReadMs, now - readAt)
                        var currentPeak = 0
                        for (i in 0 until read) currentPeak = maxOf(currentPeak, kotlin.math.abs(readBuf[i].toInt()))
                        reads++
                        if (currentPeak == 0) zeroReads++
                        peak = maxOf(peak, currentPeak)
                        if (firstRead || (firstNonzero && currentPeak > 0)) {
                            diagnostic("policyFirstRead", "${identity()} first=$firstRead firstNonzero=${currentPeak > 0 && firstNonzero} samples=$read peak=$currentPeak readMs=${now - readAt}")
                            firstRead = false
                            if (currentPeak > 0) firstNonzero = false
                        }
                        if (now - summaryAt >= 5000L) {
                            val merged = synchronized(lock) { coalescedFrames }
                            diagnostic("policyReadSummary", "${identity()} windowMs=${now - summaryAt} reads=$reads zeroReads=$zeroReads peak=$peak maxReadMs=$maxReadMs maxQueueMs=$maxQueueDelay coalescedTotal=$merged")
                            summaryAt = now; reads = 0; zeroReads = 0; peak = 0; maxReadMs = 0L
                        }
                    }
                    val count = barCount
                    fft.process(readBuf, read, levels, count)
                    synchronized(lock) {
                        if (generation.get() != ticket) return
                        levels.copyInto(latest, endIndex = count)
                        pendingCount = count
                        pendingGeneration = ticket
                        if (!pending) {
                            pending = true
                            pendingAt = if (diagnosticTag != null) SystemClock.uptimeMillis() else 0L
                            main.post(deliver)
                        } else if (diagnosticTag != null) { coalescedFrames++ }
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
                diagnostic("policyRecordReleased", identity())
                if (registered && policy != null && policyClass != null) {
                    runCatching {
                        AudioManager::class.java.getMethod("unregisterAudioPolicy", policyClass)
                            .invoke(manager, policy)
                    }.onSuccess { diagnostic("policyUnregistered", identity()) }
                        .onFailure { diagnostic("policyUnregisterFailed", "${identity()} cause=${it.javaClass.simpleName}:${it.message}") }
                }
            }
        }

        private fun notifyReady(ready: Boolean) {
            val postedAt = SystemClock.uptimeMillis()
            main.post {
                val accepted = !closed && generation.get() == ticket
                diagnostic("policyReadyDispatch", "${identity()} available=$ready accepted=$accepted queueMs=${SystemClock.uptimeMillis() - postedAt}")
                if (accepted) onReady(ready)
            }
        }

        private fun unwrap(error: Throwable): Throwable =
            if (error is InvocationTargetException) error.targetException ?: error else error
    }

    companion object {
        private const val TAG = "AudioPolicyCapture"
    }
}
