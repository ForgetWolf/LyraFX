package com.forgetwolf.lyrafx.visualizer.hook.visualizer

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.Display
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import io.github.libxposed.api.XposedModule
import com.forgetwolf.lyrafx.visualizer.hook.engine.BaseHook
import com.forgetwolf.lyrafx.visualizer.hook.engine.HostAccess
import com.forgetwolf.lyrafx.visualizer.hook.engine.HookLog
import com.forgetwolf.lyrafx.visualizer.config.*
import com.forgetwolf.lyrafx.visualizer.hook.HyperOsProfile
import com.forgetwolf.lyrafx.visualizer.hook.SystemMediaSessions
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** H3/H4 adapters use verified private contracts. A missing contract disables this feature only. */
object PanelVisualizer {
    private const val TAG = "AudioVisualizer"
    private val main = Handler(Looper.getMainLooper())
    private val access = HostAccess()
    private var configuration = VisualizerConfig()
    private var binding: Binding? = null

    fun setConfiguration(config: VisualizerConfig) {
        configuration = config.normalized()
        binding?.configurationChanged()
    }
    private var installedHandle: AutoCloseable? = null
    private var installed = false
    private var ready = false
    private var active = false
    private var pendingBinding: (() -> Unit)? = null

    fun install(module: XposedModule, loader: ClassLoader, version: HyperOsVersion) {
        if (installed) return
        installed = true
        val hook = BaseHook(module, TAG)
        installedHandle = hook.transaction("panel-visualizer-${version.name}") {
            val aodMethod = HyperOsProfile.aodMethod(loader, version)
            val injector = loader.loadClass("com.android.systemui.shade.NotificationPanelViewControllerInjector")
            val constructors = injector.declaredConstructors
            require(constructors.size == 1) { "Unexpected HyperOS panel constructor contract" }
            after(constructors.single(), "panel-ctor") { chain, _ ->
                val owner = chain.thisObject ?: return@after
                main.post {
                    if (!ready) return@post
                    val bind: () -> Unit = {
                        runCatching {
                            val panel = read(owner, "panelView") as FrameLayout
                            if (binding?.owner !== owner) {
                                binding?.dispose()
                                binding = Binding(owner, panel, loader).also { it.attach() }
                            }
                        }.onFailure { HookLog.error(TAG, "HyperOS panel binding unavailable", it) }
                        Unit
                    }
                    if (active) bind() else pendingBinding = bind
                }
            }
            before(aodMethod, "aod") { chain ->
                val entering = chain.args[0] as Boolean
                if (Looper.myLooper() == Looper.getMainLooper()) binding?.setAodTransition(entering)
                else main.post { binding?.setAodTransition(entering) }
            }
        }
        if (version == HyperOsVersion.HYPER4) {
            BouncerExitHook.install(module, loader)
            BouncerExitDiagnostics.install(module, loader)
            ShadeEntryDiagnostics.install(module, loader)
        }
        if (installedHandle != null) {
            ready = true
            HookLog.info(TAG, "HyperOS panel visualizer adapter installed")
        }
    }

    internal fun matchesDiagnosticKeyguard(source: Any): Boolean = binding?.matchesDiagnosticKeyguard(source) == true

    internal fun onBouncerExitAccepted(keyguard: Any, source: Any, previous: Any?, token: Any?) {
        binding?.acceptBouncerExit(keyguard, source, previous, token)
    }

    internal fun onBouncerExitRevoked(keyguard: Any) { binding?.revokeBouncerExit(keyguard) }

    internal fun observeShadeEntry(source: Any, stage: String, extra: String = "") {
        binding?.observeShadeEntry(source, stage, extra)
    }

    /** Activate after host application context, configuration and media setup are ready. */
    fun activate() {
        active = true
        pendingBinding?.invoke()
        pendingBinding = null
    }

    private class Binding(val owner: Any, val panel: FrameLayout, val loader: ClassLoader) :
        View.OnAttachStateChangeListener {
        private var session: Session? = null
        fun attach() {
            panel.addOnAttachStateChangeListener(this)
            if (panel.isAttachedToWindow) onViewAttachedToWindow(panel)
        }
        override fun onViewAttachedToWindow(view: View) {
            if (session != null) return
            val candidate = runCatching { Session(owner, panel, loader) }.getOrElse {
                HookLog.error(TAG, "HyperOS visualizer session unavailable", it)
                return
            }
            session = candidate
            runCatching { candidate.attach() }.onFailure {
                candidate.close()
                session = null
                HookLog.error(TAG, "HyperOS visualizer attachment failed", it)
            }
        }
        override fun onViewDetachedFromWindow(view: View) {
            session?.close()
            session = null
        }
        fun dispose() {
            panel.removeOnAttachStateChangeListener(this)
            onViewDetachedFromWindow(panel)
        }
        fun setAodTransition(entering: Boolean) = session?.setAodTransition(entering)
        fun configurationChanged() = session?.configurationChanged()
        fun observeShadeEntry(source: Any, stage: String, extra: String) =
            session?.observeShadeEntry(source, stage, extra)
        fun acceptBouncerExit(keyguard: Any, source: Any, previous: Any?, token: Any?) =
            session?.acceptBouncerExit(keyguard, source, previous, token)
        fun revokeBouncerExit(keyguard: Any) = session?.revokeBouncerExit(keyguard)
        fun matchesDiagnosticKeyguard(source: Any) = session?.matchesDiagnosticKeyguard(source) == true
    }

    private class Session(
        private val owner: Any,
        private val panel: FrameLayout,
        private val loader: ClassLoader,
    ) {
        private val context = panel.context
        private val spectrum = LineSpectrumView(context)
        private val removals = mutableListOf<() -> Unit>()
        private val paletteWorker = Executors.newSingleThreadExecutor { task ->
            Thread(task, "LyraFX-CoverColor").apply { isDaemon = true }
        }
        private val uidCache = ConcurrentHashMap<String, Int>()
        private var policyCapture: AudioPolicyCapture? = null
        private var visualizerCapture: VisualizerCapture? = null
        private var activeCapture: SpectrumCapture? = null
        private var activeBackend = -1
        private var activeUid = -1
        private var currentBarCount = SpectrumLimits.DEFAULT_BAR_COUNT
        private var closed = false
        private var requested = false
        private var captureEpoch = 0
        private var firstFft = false
        private var lastGate: VisualizerGate? = null
        private var lastHostState = ""
        private var lastHostLog = 0L
        private val callbackTimes = ConcurrentHashMap<String, Long>()
        private var playingToken: android.media.session.MediaSession.Token? = null
        private var coverToken: android.media.session.MediaSession.Token? = null
        private var coverMetadata: MediaMetadata? = null // latest event snapshot
        private var coverDirty = true
        private var lastColorMode = -1
        private var paletteTask: Future<*>? = null
        private lateinit var window: FrameLayout
        private var colorTicket = 0
        private var coverColor: Int? = null
        private var receiverRegistered = false
        private var shadeDiagnosticsFailed = false
        private var shadeEntrySequence = 0
        private var shadeEntryOpen = false
        private val shadeEntryStages = mutableSetOf<String>()
        private var aodTransition = false
        // Diagnostic sequence only; never used to accept/reject host events.
        private var lifecycleSequence = 0
        private var lastLifecycleEvent = "unobserved"
        private var lastLifecycleAt = 0L
        private val bouncerExit = BouncerExitState()
        private val wakePreparation = WakePreparationState()
        private lateinit var expand: Any
        private lateinit var status: Any
        private lateinit var keyguard: Any
        private lateinit var wakefulness: Any
        private lateinit var shade: Any
        private lateinit var controlCenter: Any
        private val config get() = configuration
        @Volatile private var refreshQueuedAt = 0L
        private val refresh = Runnable {
            val queued = refreshQueuedAt
            refreshQueuedAt = 0L
            if (queued != 0L && SystemClock.uptimeMillis() - queued >= 50) {
                PanelTiming.event("refresh.delayed", "waitMs=${SystemClock.uptimeMillis() - queued}")
            }
            if (!closed) update()
        }
        private val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_SCREEN_OFF) {
                    val obsolete = isObsoleteScreenOff()
                    traceTransition("screen.broadcast", "action=screen-off ignored=$obsolete")
                    if (!obsolete) {
                        bouncerExit.clear()
                        wakePreparation.clear()
                        stop("screen-off")
                    }
                } else if (intent.action == Intent.ACTION_SCREEN_ON) {
                    traceTransition("screen.broadcast", "action=screen-on")
                }
                schedule()
            }
        }
        private val layoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> schedule() }
        private val mediaListener = object : SystemMediaSessions.MediaControllerCallback {
            override fun onSessionsChanged() = schedule()
            override fun onMediaChanged(controller: MediaController, metadata: MediaMetadata) {
                if (controller.sessionToken == coverToken) {
                    coverMetadata = metadata
                    invalidateCover()
                }
                schedule()
            }
            override fun onMetadataCleared(controller: MediaController) {
                if (controller.sessionToken == coverToken) {
                    coverMetadata = null
                    invalidateCover(clearColor = true)
                }
                schedule()
            }
            override fun onPlaybackStateChanged(controller: MediaController, state: PlaybackState) = schedule()
            override fun onSessionDestroyed(controller: MediaController) = schedule()
        }

        fun attach() {
            window = read(owner, "mNotificationShadeWindowView") as FrameLayout
            expand = read(owner, "expandHelper")
            status = read(owner, "statusBarStateController")
            keyguard = read(owner, "keyguardStateController")
            wakefulness = read(owner, "wakefulnessLifecycle")
            shade = read(owner, "shadeSwitchController")
            controlCenter = read(read(owner, "controlCenterController"), "controlCenter")
            subscribe(expand, "com.android.systemui.plugins.miui.shade.PanelExpandController\$Callback", "addCallback", "removeCallback")
            subscribe(status, "com.android.systemui.plugins.statusbar.StatusBarStateController\$StateListener", "addCallback", "removeCallback")
            subscribe(keyguard, "com.android.systemui.statusbar.policy.KeyguardStateController\$Callback", "addCallback", "removeCallback")
            subscribe(wakefulness, "com.android.systemui.keyguard.WakefulnessLifecycle\$Observer", "addObserver", "removeObserver")
            subscribe(shade, "com.android.systemui.plugins.miui.shade.ShadeSwitchController\$OnShadeSwitchChangedListener", "addOnShadeSwitchChangedListener", "removeOnShadeSwitchChangedListener")

            // Use the outer shade window so ordering includes clock, notifications and bouncer.
            // Reorder only our own child; host touch handlers remain in control.
            window.addView(spectrum, 0, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            ))
            PanelTiming.event("panel.attached", "view=${PanelTiming.id(spectrum)} window=${PanelTiming.id(window)} layer=${config.layer}")
            window.addOnLayoutChangeListener(layoutListener)
            SystemMediaSessions.registerListener(mediaListener)
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_USER_PRESENT)
                addAction(Intent.ACTION_CONFIGURATION_CHANGED)
                addAction(Intent.ACTION_WALLPAPER_CHANGED)
            }
            if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            else context.registerReceiver(receiver, filter)
            receiverRegistered = true
            schedule()
        }

        private fun subscribe(source: Any, name: String, add: String, remove: String) {
            val type = loader.loadClass(name)
            val proxy = Proxy.newProxyInstance(loader, arrayOf(type)) { instance, method, args ->
                when (method.name) {
                    "hashCode" -> System.identityHashCode(instance)
                    "equals" -> instance === args?.getOrNull(0)
                    "toString" -> "LyraFX:$name"
                    else -> {
                        if (source === wakefulness && when (method.name) {
                                "onStartedGoingToSleep", "onFinishedGoingToSleep",
                                "onStartedWakingUp", "onFinishedWakingUp" -> true
                                else -> false
                            }) {
                            val event = method.name
                            val receivedAt = SystemClock.uptimeMillis()
                            val observe = Runnable { observeLifecycle(event, receivedAt) }
                            if (Looper.myLooper() == Looper.getMainLooper()) observe.run() else main.post(observe)
                        }
                        if (Looper.myLooper() == Looper.getMainLooper()) {
                            if (method.name == "onVisibleChanged") observeShadeEntry(source, "visible-callback", "")
                            if (method.name == "onExpansionChanged") {
                                val progress = args?.getOrNull(0) as? Float
                                if (progress != null && progress.isFinite() && progress > 0f && progress <= 1f) {
                                    observeShadeEntry(source, "clock-first-positive", "progress=$progress")
                                }
                            }
                        }
                        val now = SystemClock.uptimeMillis()
                        val callbackKey = "${source.javaClass.name}:${method.name}"
                        val previous = callbackTimes[callbackKey]
                        if (previous == null || now - previous >= 100) {
                            callbackTimes[callbackKey] = now
                            PanelTiming.event("host.callback", "source=${source.javaClass.simpleName} method=${method.name}")
                        }
                        // Stop before scheduling when sleep begins, without waiting for a frame.
                        if (method.name == "onStartedGoingToSleep" && Looper.myLooper() == Looper.getMainLooper()) {
                            bouncerExit.clear()
                            wakePreparation.clear()
                            stop("sleep-start")
                        }
                        if (method.name == "onStartedWakingUp") {
                            val prepare = Runnable {
                                if (!closed) {
                                    aodTransition = false
                                    wakePreparation.begin()
                                    PanelTiming.event("wake.prepare.begin", "view=${PanelTiming.id(spectrum)}")
                                    // Prime the worker at this lifecycle edge rather than
                                    // waiting for the remaining wake animation and refresh queue.
                                    update()
                                }
                            }
                            if (Looper.myLooper() == Looper.getMainLooper()) prepare.run() else main.post(prepare)
                        }
                        schedule()
                        null
                    }
                }
            }
            val addMethod = runCatching { source.javaClass.getMethod(add, type) }
                .getOrElse { source.javaClass.getMethod(add, Any::class.java) }
            val removeMethod = runCatching { source.javaClass.getMethod(remove, type) }
                .getOrElse { source.javaClass.getMethod(remove, Any::class.java) }
            addMethod.invoke(source, proxy)
            removals += { removeMethod.invoke(source, proxy) }
        }

        fun observeShadeEntry(source: Any, stage: String, extra: String) {
            if (shadeDiagnosticsFailed || Looper.myLooper() != Looper.getMainLooper()) return
            try {
                traceShadeEntry(source, stage, extra)
            } catch (error: Exception) {
                shadeDiagnosticsFailed = true
                HookLog.error(TAG, "Shade entry diagnostics unavailable; preserving panel behavior", error)
            } catch (error: LinkageError) {
                shadeDiagnosticsFailed = true
                HookLog.error(TAG, "Shade entry diagnostics linkage unavailable; preserving panel behavior", error)
            }
        }

        private fun traceShadeEntry(source: Any, stage: String, extra: String) {
            if (closed || !::expand.isInitialized || source !== expand) return
            // Ignore subsequent per-frame height writes after the eligibility edge.
            if (stage == "height-set" && "eligible" in shadeEntryStages) return
            if (stage == "clock-first-positive" && stage in shadeEntryStages) return
            val visible = invoke(expand, "getVisible") as Boolean
            val height = invoke(expand, "getExpandHeight") as Float
            if (!shadeEntryOpen) {
                if (stage != "show-request" && !visible && height <= 0f) return
                shadeEntryOpen = true
                shadeEntrySequence++
                shadeEntryStages.clear()
            }
            fun record(name: String) {
                if (shadeEntryStages.add(name)) {
                    PanelTiming.event("shade.entry.$name", "entry=$shadeEntrySequence expand=${PanelTiming.id(expand)} view=${PanelTiming.id(spectrum)} visible=$visible height=$height $extra")
                }
            }
            if (stage == "show-request" || (visible && stage != "height-set")) record(stage)
            if (visible && height > 0f) record("eligible")
        }

        fun matchesDiagnosticKeyguard(source: Any) = ::keyguard.isInitialized && keyguard === source

        fun acceptBouncerExit(sourceKeyguard: Any, source: Any, previous: Any?, token: Any?) {
            if (closed || !matchesDiagnosticKeyguard(sourceKeyguard)) return
            if (bouncerExit.accept(source, previous, token)) {
                PanelTiming.event("bouncer.exit-accepted", "token=${token?.let { PanelTiming.id(it) }}")
                update()
            }
        }

        fun revokeBouncerExit(sourceKeyguard: Any) {
            if (closed || !matchesDiagnosticKeyguard(sourceKeyguard)) return
            bouncerExit.clear()
            schedule()
        }

        private fun bouncerExiting(): Boolean {
            val source = bouncerExit.source ?: return false
            return try {
                val repository = read(source, "repository")
                val token = access.callNullable(read(repository, "primaryBouncerStartingBackAnimation"), "getValue")
                bouncerExit.isActive(source, token).also { if (!it) bouncerExit.clear() }
            } catch (error: Exception) {
                bouncerExit.clear()
                HookLog.error(TAG, "Bouncer exit token unavailable; preserving password visibility gate", error)
                false
            } catch (error: LinkageError) {
                bouncerExit.clear()
                HookLog.error(TAG, "Bouncer exit linkage unavailable; preserving password visibility gate", error)
                false
            }
        }

        fun configurationChanged() {
            if (!config.enabled) stop("config-disabled")
            schedule()
        }

        private fun schedule() {
            if (refreshQueuedAt == 0L) refreshQueuedAt = SystemClock.uptimeMillis()
            main.removeCallbacks(refresh)
            main.post(refresh)
        }

        private fun update() {
            try {
                positionLayer()
                val controller = SystemMediaSessions.getPlayingController()
                val state = (invoke(status, "getState") as Number).toInt()
                val showing = read(keyguard, "mShowing") as Boolean
                val panelVisible = invoke(expand, "getVisible") as Boolean
                val appearance = invoke(expand, "getAppearance") as Boolean
                val expandHeight = invoke(expand, "getExpandHeight") as Float
                // This observes the gate evaluation; setter/callback timestamps are separate.
                observeShadeEntry(expand, "gate-evaluation", "")
                if (shadeEntryOpen && !panelVisible && expandHeight <= 0f) {
                    PanelTiming.event("shade.entry.end", "entry=$shadeEntrySequence expand=${PanelTiming.id(expand)} view=${PanelTiming.id(spectrum)}")
                    shadeEntryOpen = false
                    shadeEntryStages.clear()
                }
                val wakeState = read(wakefulness, "mWakefulness") as Int
                val hostDozing = invoke(status, "isDozing") as Boolean
                val dozeAmount = invoke(status, "getDozeAmount") as Float
                val occluded = read(keyguard, "mOccluded") as Boolean
                val goingAway = read(keyguard, "mKeyguardGoingAway") as Boolean
                val fadingAway = read(keyguard, "mKeyguardFadingAway") as Boolean
                val displayState = window.display?.state ?: Display.STATE_UNKNOWN
                val displayReady = displayState == Display.STATE_ON && wakeState == 2
                val dozing = aodTransition || hostDozing || dozeAmount > 0f
                val locked = showing && state == 1
                val wasPreparing = wakePreparation.active
                val preparingWake = wakePreparation.eligible(
                    wakeState, locked && controller != null && config.enabled &&
                        !occluded && !goingAway && !fadingAway,
                    displayReady, dozing,
                )
                if (wasPreparing && !wakePreparation.active) {
                    PanelTiming.event("wake.prepare.end", "wake=$wakeState display=$displayState dozing=$dozing view=${PanelTiming.id(spectrum)}")
                }
                val gate = VisualizerGate(
                    enabled = config.enabled,
                    attached = window.isAttachedToWindow && window.isShown,
                    awake = displayReady,
                    dozing = dozing,
                    keyguard = locked,
                    wakingPreparation = preparingWake,
                    blocked = occluded || goingAway || fadingAway,
                    // The header clock already expands during the initial positive drag,
                    // before appearance starts the notification cards. Reveal here too;
                    // collapse/cancellation still ends at zero height.
                    notificationPreparing = panelVisible && expandHeight > 0f,
                    notificationVisible = panelVisible && expandHeight > 0f,
                    controlCenterVisible = invoke(controlCenter, "getExpanded") as Boolean ||
                        invoke(shade, "getSwitching") as Boolean,
                    playing = controller != null,
                    bouncer = read(keyguard, "mPrimaryBouncerShowing") as Boolean,
                    backgroundLayer = config.layer == DisplayLayer.BACKGROUND,
                    bouncerExiting = bouncerExiting(),
                )
                if (!gate.capture || !gate.bouncer) bouncerExit.clear()
                val hostState = "panelVisible=$panelVisible appearance=$appearance height=${expandHeight.toInt()} state=$state showing=$showing wake=$wakeState display=$displayState aod=$aodTransition dozing=$hostDozing dozeAmount=$dozeAmount occluded=$occluded goingAway=$goingAway fadingAway=$fadingAway"
                val now = SystemClock.uptimeMillis()
                if (gate != lastGate || (hostState != lastHostState && now - lastHostLog >= 100)) {
                    PanelTiming.event("gate", "$hostState gate=$gate capture=${gate.capture} visible=${gate.visible} requested=$requested epoch=$captureEpoch view=${PanelTiming.id(spectrum)}")
                    lastGate = gate
                    lastHostState = hostState
                    lastHostLog = now
                }
                IslandVisualizer.setControlCenterVisible(gate.controlCenterVisible)
                IslandVisualizer.setPanelBlocked(showing || (gate.notificationVisible && !gate.controlCenterVisible) || gate.dozing)
                spectrum.setPresentationVisible(gate.visible)
                if (!gate.capture) {
                    stop("gate-denied")
                    return
                }
                updateConfig()
                val selectedController = controller!!
                val backend = config.backend.wire
                val uid = resolveUid(selectedController.packageName)
                val tokenChanged = playingToken != selectedController.sessionToken
                val backendChanged = activeBackend != backend
                val uidChanged = activeUid != uid
                if (!requested || tokenChanged || backendChanged || uidChanged) {
                    if (requested) {
                        traceTransition("capture.reconfigure", "tokenChanged=$tokenChanged backendChanged=$backendChanged uidChanged=$uidChanged")
                    }
                    stop("session-reconfigure")
                    IslandVisualizer.setPanelActive(true)
                    requested = true
                    playingToken = selectedController.sessionToken
                    activeBackend = backend
                    activeUid = uid
                    val capture = captureFor(backend)
                    activeCapture = capture
                    capture.setBarCount(currentBarCount)
                    captureEpoch++
                    firstFft = false
                    PanelTiming.event("capture.start", "epoch=$captureEpoch entry=$shadeEntrySequence backend=$backend view=${PanelTiming.id(spectrum)}")
                    capture.start(uid)
                    val modeName = if (backend == CaptureBackend.AUDIO_POLICY.wire) "AudioPolicy uid=$uid" else "Visualizer(0)"
                    HookLog.info(TAG, "FFT requested for ${selectedController.packageName} ($modeName)")
                }
                updateColor(selectedController)
            } catch (error: Exception) {
                wakePreparation.clear()
                stop("host-state-exception", "error=${error.javaClass.simpleName}")
                IslandVisualizer.setPanelBlocked(true)
                HookLog.error(TAG, "HyperOS state unavailable; visualizer hidden", error)
            } catch (error: LinkageError) {
                wakePreparation.clear()
                stop("host-state-linkage", "error=${error.javaClass.simpleName}")
                IslandVisualizer.setPanelBlocked(true)
                HookLog.error(TAG, "HyperOS state linkage unavailable; visualizer hidden", error)
            }
        }

        private fun updateConfig() {
            val height = config.heightPercent
            val count = config.barCount
            val width = config.barWidthPercent
            currentBarCount = count
            spectrum.setConfig(height, count, width)
            activeCapture?.setBarCount(count)
        }

        private fun captureFor(backend: Int): SpectrumCapture =
            if (backend == CaptureBackend.VISUALIZER.wire) {
                visualizerCapture ?: VisualizerCapture(
                    onLevels = { values, count ->
                        if (requested && !closed && activeBackend == backend) {
                            if (!firstFft) {
                                firstFft = true
                                PanelTiming.event("fft.first-delivered", "epoch=$captureEpoch count=$count view=${PanelTiming.id(spectrum)}")
                            }
                            spectrum.submit(values, count)
                        }
                    },
                    onReady = { captureReady(backend, it) },
                ).also { visualizerCapture = it }
            } else {
                policyCapture ?: AudioPolicyCapture(
                    context = context,
                    onDiagnosticFrame = { ticket, readIndex -> spectrum.setDiagnosticFrame(ticket, readIndex) },
                    onLevels = { values, count ->
                        if (requested && !closed && activeBackend == backend) {
                            if (!firstFft) {
                                firstFft = true
                                PanelTiming.event("fft.first-delivered", "epoch=$captureEpoch count=$count view=${PanelTiming.id(spectrum)}")
                            }
                            spectrum.submit(values, count)
                        }
                    },
                    onReady = { captureReady(backend, it) },
                ).also { policyCapture = it }
            }

        private fun captureReady(backend: Int, ready: Boolean) {
            PanelTiming.event("capture.ready", "epoch=$captureEpoch backend=$backend ready=$ready requested=$requested closed=$closed")
            if (closed || !requested || activeBackend != backend) return
            if (ready) spectrum.setRunning(true)
            else stop("capture-not-ready") // invalidate pending frames; retry only on a later host/media event
        }

        private fun resolveUid(packageName: String?): Int {
            if (packageName.isNullOrBlank()) return -1
            uidCache[packageName]?.let { return it }
            val uid = runCatching { context.packageManager.getApplicationInfo(packageName, 0).uid }.getOrDefault(-1)
            if (uid >= 0) uidCache[packageName] = uid
            return uid
        }

        private fun positionLayer() {
            val foreground = config.layer == DisplayLayer.FOREGROUND
            if (foreground) {
                var highestZ = 0f
                for (i in 0 until window.childCount) {
                    val child = window.getChildAt(i)
                    if (child !== spectrum) highestZ = maxOf(highestZ, child.z)
                }
                spectrum.translationZ = highestZ + context.resources.displayMetrics.density
                if (window.indexOfChild(spectrum) != window.childCount - 1) window.bringChildToFront(spectrum)
            } else {
                spectrum.translationZ = 0f
                fun directChild(name: String): View? {
                    val id = context.resources.getIdentifier(name, "id", context.packageName)
                    if (id == 0) return null
                    for (i in 0 until window.childCount) {
                        val child = window.getChildAt(i)
                        if (child !== spectrum && child.id == id) return child
                    }
                    return null
                }
                // Backgrounds also exist inside notification_panel. Draw above that panel,
                // but below the separate clock, notification and bouncer content roots.
                val content = directChild("keyguard_root_view")
                    ?: directChild("shared_notification_container")
                val anchor = content ?: directChild("notification_panel")
                    ?: panel.takeIf { it.parent === window }
                val insertAfter = content == null
                var target = 0
                if (anchor != null) {
                    for (i in 0 until window.childCount) {
                        val child = window.getChildAt(i)
                        if (child === spectrum) continue
                        if (child === anchor) {
                            if (insertAfter) target++
                            break
                        }
                        target++
                    }
                }
                if (window.indexOfChild(spectrum) != target) {
                    window.removeView(spectrum)
                    window.addView(spectrum, target)
                }
            }
        }

        private fun monetColor(): Int = context.getColor(android.R.color.system_accent1_200)

        private fun invalidateCover(clearColor: Boolean = false) {
            colorTicket++
            paletteTask?.cancel(false)
            coverDirty = true
            // Keep the last artwork color until the replacement task has a real result.
            // Explicit metadata clearing still falls back to Monet immediately on update.
            if (clearColor) coverColor = null
        }

        private fun updateColor(controller: MediaController) {
            val mode = config.colorMode.wire
            if (coverToken != controller.sessionToken) {
                coverToken = controller.sessionToken
                coverMetadata = controller.metadata // once per selection; updates arrive as events
                invalidateCover()
            }
            if (lastColorMode != mode) {
                invalidateCover()
                lastColorMode = mode
            }
            if (mode == ColorMode.COVER.wire && coverDirty) requestCoverColor()
            applyColor()
        }

        private fun requestCoverColor() {
            coverDirty = false
            val ticket = ++colorTicket
            val metadata = coverMetadata
            paletteTask = paletteWorker.submit {
                val color = runCatching {
                    val bitmap = metadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                        ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_ART)
                        ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
                    bitmap?.let { ArtworkPalette.color(it) }
                }.getOrNull()
                main.post {
                    if (!closed && ticket == colorTicket) {
                        coverColor = color
                        applyColor() // no schedule(): completion must not trigger another request
                    }
                }
            }
        }

        private fun applyColor() {
            val mode = config.colorMode.wire
            spectrum.setSpectrumColor(when (mode) {
                ColorMode.FIXED.wire -> config.fixedColor
                ColorMode.MONET.wire -> monetColor()
                else -> coverColor ?: monetColor()
            })
        }

        private fun isObsoleteScreenOff(): Boolean = try {
            val wake = read(wakefulness, "mWakefulness") as? Int
            val interactive = context.getSystemService(PowerManager::class.java)?.isInteractive
            // Display can still be DOZE/OFF during an already interactive wake.
            // Require both current sources to agree; diagnostic sequence/age is not authority.
            ScreenOffPolicy.shouldIgnore(wake, interactive)
        } catch (_: Exception) {
            false
        } catch (_: LinkageError) {
            false
        }

        private fun observeLifecycle(event: String, receivedAt: Long) {
            if (closed) return
            if (event == "onStartedGoingToSleep" || event == "onStartedWakingUp") lifecycleSequence++
            lastLifecycleEvent = event
            lastLifecycleAt = receivedAt
            traceTransition("screen.lifecycle", "event=$event dispatchMs=${SystemClock.uptimeMillis() - receivedAt}")
        }

        private fun diagnosticValue(readValue: () -> Any?): String = try {
            readValue()?.toString() ?: "unavailable"
        } catch (_: Exception) {
            "unavailable"
        } catch (_: LinkageError) {
            "unavailable"
        }

        /** Edge-only snapshots: never turn a failed diagnostic read into a host state change. */
        private fun traceTransition(stage: String, detail: String = "") {
            try {
                val wake = diagnosticValue { read(wakefulness, "mWakefulness") }
                val interactive = diagnosticValue { context.getSystemService(PowerManager::class.java)?.isInteractive }
                val display = diagnosticValue { window.display?.state }
                val displayId = diagnosticValue { window.display?.displayId }
                val dozing = diagnosticValue { invoke(status, "isDozing") }
                val amount = diagnosticValue { invoke(status, "getDozeAmount") }
                val attached = diagnosticValue { window.isAttachedToWindow }
                val shown = diagnosticValue { window.isShown }
                val age = if (lastLifecycleAt == 0L) -1L else SystemClock.uptimeMillis() - lastLifecycleAt
                PanelTiming.event(stage, "$detail epoch=$captureEpoch requested=$requested closed=$closed lifecycleSeq=$lifecycleSequence lastLifecycle=$lastLifecycleEvent lifecycleAgeMs=$age wake=$wake pmInteractive=$interactive display=$display displayId=$displayId hostDozing=$dozing dozeAmount=$amount aod=$aodTransition preparingWake=${wakePreparation.active} attached=$attached shown=$shown view=${PanelTiming.id(spectrum)}")
            } catch (_: Exception) {
                // Diagnostics do not own capture or presentation decisions.
            } catch (_: LinkageError) {
                // A missing diagnostic getter must not affect a working host adapter.
            }
        }

        private fun stop(reason: String, detail: String = "") {
            spectrum.setRunning(false)
            if (requested) {
                traceTransition("capture.stop-context", "reason=$reason $detail")
                PanelTiming.event("capture.stop", "epoch=$captureEpoch reason=$reason view=${PanelTiming.id(spectrum)} gate=$lastGate")
                requested = false
                IslandVisualizer.setPanelActive(false)
                playingToken = null
                activeUid = -1
                activeCapture?.stop()
                invalidateCover()
            }
        }

        fun setAodTransition(entering: Boolean) {
            traceTransition("aod.transition", "entering=$entering previous=$aodTransition")
            aodTransition = entering
            if (entering) {
                bouncerExit.clear()
                wakePreparation.clear()
                stop("aod-enter")
            }
            schedule()
        }

        fun close() {
            if (closed) return
            closed = true
            wakePreparation.clear()
            bouncerExit.clear()
            stop("session-close")
            colorTicket++
            main.removeCallbacks(refresh)
            removals.asReversed().forEach { runCatching { it() } }
            removals.clear()
            if (::window.isInitialized) window.removeOnLayoutChangeListener(layoutListener)
            SystemMediaSessions.unregisterListener(mediaListener)
            if (receiverRegistered) runCatching { context.unregisterReceiver(receiver) }
            (spectrum.parent as? ViewGroup)?.removeView(spectrum)
            activeCapture = null
            policyCapture?.close()
            policyCapture = null
            visualizerCapture?.close()
            visualizerCapture = null
            paletteTask?.cancel(false)
            paletteWorker.shutdownNow()
        }
    }

    private fun read(owner: Any, name: String): Any = access.field(owner, name)

    private fun invoke(owner: Any, name: String): Any = access.call(owner, name)
}
