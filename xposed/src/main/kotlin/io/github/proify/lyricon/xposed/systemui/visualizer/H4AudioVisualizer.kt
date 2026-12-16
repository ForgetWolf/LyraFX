package io.github.proify.lyricon.xposed.systemui.visualizer

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import io.github.libxposed.api.XposedModule
import io.github.proify.lyricon.lyric.style.AudioVisualizerPrefs
import io.github.proify.lyricon.lyric.style.BasicStyle
import io.github.proify.lyricon.xposed.hook.BaseHook
import io.github.proify.lyricon.xposed.hook.HostAccess
import io.github.proify.lyricon.xposed.logger.YLog
import io.github.proify.lyricon.xposed.systemui.lyric.LyricPrefs
import io.github.proify.lyricon.xposed.systemui.util.SpectrumArtworkPalette
import io.github.proify.lyricon.xposed.systemui.util.SystemUIMediaUtils
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** H4-only adapter. Missing contracts disable this feature without changing the host. */
object H4AudioVisualizer {
    private const val TAG = "AudioVisualizer"
    private val main = Handler(Looper.getMainLooper())
    private val access = HostAccess()
    private var binding: Binding? = null
    private var installedHandle: AutoCloseable? = null
    private var installed = false
    private var ready = false
    private var active = false
    private var pendingBinding: (() -> Unit)? = null

    fun install(module: XposedModule, loader: ClassLoader) {
        if (installed) return
        installed = true
        val hook = BaseHook(module, TAG)
        installedHandle = hook.transaction("h4-visualizer") {
            // H4-specific clock contract; deliberately do not load this adapter on H3.
            val tracker = loader.loadClass("com.android.keyguard.clock.animation.AnimationTracker")
            val aodMethod = loader.loadClass("com.android.keyguard.clock.KeyguardClockContainer").getDeclaredMethod(
                "doAnimationToAod", Boolean::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType, tracker
            )
            val injector = loader.loadClass("com.android.systemui.shade.NotificationPanelViewControllerInjector")
            val constructors = injector.declaredConstructors
            require(constructors.size == 1) { "Unexpected H4 panel constructor contract" }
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
                        }.onFailure { YLog.error(TAG, "H4 panel binding unavailable", it) }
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
        if (installedHandle != null) {
            ready = true
            YLog.info(TAG, "H4 panel visualizer adapter installed")
        }
    }

    /** Called only after the existing SystemUI crash safety check and media setup. */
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
                YLog.error(TAG, "H4 visualizer session unavailable", it)
                return
            }
            session = candidate
            runCatching { candidate.attach() }.onFailure {
                candidate.close()
                session = null
                YLog.error(TAG, "H4 visualizer attachment failed", it)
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
        private var currentBarCount = AudioVisualizerPrefs.DEFAULT_BAR_COUNT
        private var closed = false
        private var requested = false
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
        private var aodTransition = false
        private lateinit var expand: Any
        private lateinit var status: Any
        private lateinit var keyguard: Any
        private lateinit var wakefulness: Any
        private lateinit var shade: Any
        private lateinit var controlCenter: Any
        private val prefs by lazy { LyricPrefs.baseStylePrefs }
        private val refresh = Runnable { if (!closed) update() }
        private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> schedule() }
        private val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_SCREEN_OFF) stop()
                schedule()
            }
        }
        private val layoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> schedule() }
        private val mediaListener = object : SystemUIMediaUtils.MediaControllerCallback {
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
            window.addOnLayoutChangeListener(layoutListener)
            prefs.registerOnSharedPreferenceChangeListener(preferenceListener)
            SystemUIMediaUtils.registerListener(mediaListener)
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
                        // Stop before scheduling when sleep begins, without waiting for a frame.
                        if (method.name == "onStartedGoingToSleep" && Looper.myLooper() == Looper.getMainLooper()) stop()
                        if (method.name == "onStartedWakingUp") {
                            main.post { if (!closed) { aodTransition = false; schedule() } }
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

        private fun schedule() {
            main.removeCallbacks(refresh)
            main.post(refresh)
        }

        private fun update() {
            try {
                positionLayer()
                val controller = SystemUIMediaUtils.getPlayingController()
                val state = (invoke(status, "getState") as Number).toInt()
                val showing = read(keyguard, "mShowing") as Boolean
                val gate = VisualizerGate(
                    enabled = prefs.getBoolean(BasicStyle.KEY_AUDIO_VISUALIZATION_ENABLED, false),
                    attached = window.isAttachedToWindow && window.isShown,
                    awake = window.display?.state == Display.STATE_ON &&
                        (read(wakefulness, "mWakefulness") as Int) == 2,
                    dozing = aodTransition || invoke(status, "isDozing") as Boolean ||
                        (invoke(status, "getDozeAmount") as Float) > 0f,
                    keyguard = showing && state == 1,
                    blocked = read(keyguard, "mOccluded") as Boolean ||
                        read(keyguard, "mKeyguardGoingAway") as Boolean ||
                        read(keyguard, "mKeyguardFadingAway") as Boolean,
                    notificationVisible = invoke(expand, "getVisible") as Boolean &&
                        invoke(expand, "getAppearance") as Boolean &&
                        (invoke(expand, "getExpandHeight") as Float) > 0f,
                    controlCenterVisible = invoke(controlCenter, "getExpanded") as Boolean ||
                        invoke(shade, "getSwitching") as Boolean,
                    playing = controller != null,
                    bouncer = read(keyguard, "mPrimaryBouncerShowing") as Boolean,
                )
                if (!gate.capture) {
                    stop()
                    return
                }
                updateConfig()
                val selectedController = controller!!
                val backend = prefs.getInt(
                    AudioVisualizerPrefs.KEY_CAPTURE_BACKEND,
                    AudioVisualizerPrefs.BACKEND_AUDIO_POLICY,
                ).coerceIn(AudioVisualizerPrefs.BACKEND_AUDIO_POLICY, AudioVisualizerPrefs.BACKEND_VISUALIZER)
                val uid = resolveUid(selectedController.packageName)
                if (!requested ||
                    playingToken != selectedController.sessionToken ||
                    activeBackend != backend ||
                    activeUid != uid
                ) {
                    stop()
                    requested = true
                    playingToken = selectedController.sessionToken
                    activeBackend = backend
                    activeUid = uid
                    val capture = captureFor(backend)
                    activeCapture = capture
                    capture.setBarCount(currentBarCount)
                    capture.start(uid)
                    val modeName = if (backend == AudioVisualizerPrefs.BACKEND_AUDIO_POLICY) "AudioPolicy uid=$uid" else "Visualizer(0)"
                    YLog.info(TAG, "FFT requested for ${selectedController.packageName} ($modeName)")
                }
                updateColor(selectedController)
            } catch (error: Exception) {
                stop()
                YLog.error(TAG, "H4 state unavailable; visualizer hidden", error)
            } catch (error: LinkageError) {
                stop()
                YLog.error(TAG, "H4 state linkage unavailable; visualizer hidden", error)
            }
        }

        private fun updateConfig() {
            val height = AudioVisualizerPrefs.clampHeightPercent(prefs.getInt(
                AudioVisualizerPrefs.KEY_MAX_HEIGHT_PERCENT, AudioVisualizerPrefs.DEFAULT_HEIGHT_PERCENT
            ))
            val count = AudioVisualizerPrefs.clampBarCount(prefs.getInt(
                AudioVisualizerPrefs.KEY_BAR_COUNT, AudioVisualizerPrefs.DEFAULT_BAR_COUNT
            ))
            val width = AudioVisualizerPrefs.clampBarWidthPercent(prefs.getInt(
                AudioVisualizerPrefs.KEY_BAR_WIDTH_PERCENT, AudioVisualizerPrefs.DEFAULT_BAR_WIDTH_PERCENT
            ))
            currentBarCount = count
            spectrum.setConfig(height, count, width)
            activeCapture?.setBarCount(count)
        }

        private fun captureFor(backend: Int): SpectrumCapture =
            if (backend == AudioVisualizerPrefs.BACKEND_VISUALIZER) {
                visualizerCapture ?: VisualizerCapture(
                    onLevels = { values, count ->
                        if (requested && !closed && activeBackend == backend) spectrum.submit(values, count)
                    },
                    onReady = { captureReady(backend, it) },
                ).also { visualizerCapture = it }
            } else {
                policyCapture ?: AudioPolicyCapture(
                    context = context,
                    onLevels = { values, count ->
                        if (requested && !closed && activeBackend == backend) spectrum.submit(values, count)
                    },
                    onReady = { captureReady(backend, it) },
                ).also { policyCapture = it }
            }

        private fun captureReady(backend: Int, ready: Boolean) {
            if (closed || !requested || activeBackend != backend) return
            if (ready) spectrum.setRunning(true)
            else stop() // invalidate pending frames; retry only on a later host/media event
        }

        private fun resolveUid(packageName: String?): Int {
            if (packageName.isNullOrBlank()) return -1
            return uidCache.getOrPut(packageName) {
                runCatching { context.packageManager.getApplicationInfo(packageName, 0).uid }
                    .getOrDefault(-1)
            }
        }

        private fun positionLayer() {
            val foreground = prefs.getInt(AudioVisualizerPrefs.KEY_DISPLAY_LAYER,
                AudioVisualizerPrefs.LAYER_BACKGROUND) == AudioVisualizerPrefs.LAYER_FOREGROUND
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
            val mode = prefs.getInt(AudioVisualizerPrefs.KEY_COLOR_MODE, AudioVisualizerPrefs.COLOR_COVER)
            if (coverToken != controller.sessionToken) {
                coverToken = controller.sessionToken
                coverMetadata = controller.metadata // once per selection; updates arrive as events
                invalidateCover()
            }
            if (lastColorMode != mode) {
                invalidateCover()
                lastColorMode = mode
            }
            if (mode == AudioVisualizerPrefs.COLOR_COVER && coverDirty) requestCoverColor()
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
                    bitmap?.let { SpectrumArtworkPalette.color(it) }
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
            val mode = prefs.getInt(AudioVisualizerPrefs.KEY_COLOR_MODE, AudioVisualizerPrefs.COLOR_COVER)
            spectrum.setSpectrumColor(when (mode) {
                AudioVisualizerPrefs.COLOR_FIXED -> prefs.getInt(
                    AudioVisualizerPrefs.KEY_FIXED_COLOR, AudioVisualizerPrefs.DEFAULT_COLOR
                )
                AudioVisualizerPrefs.COLOR_MONET -> monetColor()
                else -> coverColor ?: monetColor()
            })
        }

        private fun stop() {
            spectrum.setRunning(false)
            if (requested) {
                requested = false
                playingToken = null
                activeUid = -1
                activeCapture?.stop()
                invalidateCover()
            }
        }

        fun setAodTransition(entering: Boolean) {
            aodTransition = entering
            if (entering) stop()
            schedule()
        }

        fun close() {
            if (closed) return
            closed = true
            stop()
            colorTicket++
            main.removeCallbacks(refresh)
            removals.asReversed().forEach { runCatching { it() } }
            removals.clear()
            if (::window.isInitialized) window.removeOnLayoutChangeListener(layoutListener)
            runCatching { prefs.unregisterOnSharedPreferenceChangeListener(preferenceListener) }
            SystemUIMediaUtils.unregisterListener(mediaListener)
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
