package io.github.proify.lyricon.xposed.systemui.visualizer

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.graphics.Color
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
import io.github.proify.lyricon.xposed.logger.YLog
import io.github.proify.lyricon.xposed.systemui.lyric.LyricPrefs
import io.github.proify.lyricon.xposed.systemui.util.CoverColorExtractor
import io.github.proify.lyricon.xposed.systemui.util.SystemUIMediaUtils
import java.lang.reflect.Proxy
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** H4-only adapter. Missing contracts disable this feature without changing the host. */
object H4AudioVisualizer {
    private const val TAG = "AudioVisualizer"
    private val main = Handler(Looper.getMainLooper())
    private var binding: Binding? = null
    private var installed = false
    private var ready = false
    private var active = false
    private var pendingBinding: (() -> Unit)? = null
    private val fields = ConcurrentHashMap<Pair<Class<*>, String>, Field>()
    private val methods = ConcurrentHashMap<Pair<Class<*>, String>, Method>()

    fun install(module: XposedModule, loader: ClassLoader) {
        if (installed) return
        installed = true
        try {
            // H4-specific clock contract; deliberately do not load this adapter on H3.
            val tracker = loader.loadClass("com.android.keyguard.clock.animation.AnimationTracker")
            val aodMethod = loader.loadClass("com.android.keyguard.clock.KeyguardClockContainer").getDeclaredMethod(
                "doAnimationToAod", Boolean::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType, tracker
            )
            val injector = loader.loadClass("com.android.systemui.shade.NotificationPanelViewControllerInjector")
            val constructors = injector.declaredConstructors
            require(constructors.size == 1) { "Unexpected H4 panel constructor contract" }
            module.hook(constructors.single()).intercept { chain ->
                val result = chain.proceed()
                val owner = chain.thisObject ?: return@intercept result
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
                result
            }
            module.hook(aodMethod).intercept { chain ->
                val entering = chain.args[0] as Boolean
                if (Looper.myLooper() == Looper.getMainLooper()) binding?.setAodTransition(entering)
                else main.post { binding?.setAodTransition(entering) }
                chain.proceed()
            }
            ready = true
            YLog.info(TAG, "H4 panel visualizer adapter installed")
        } catch (error: Exception) {
            YLog.error(TAG, "H4 visualizer contract unavailable; feature disabled", error)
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
        private val capture = VisualizerCapture(
            onLevels = { values, count -> if (requested && !closed) spectrum.submit(values, count) },
            onReady = { if (!closed) spectrum.setRunning(requested && it) },
        )
        private var closed = false
        private var requested = false
        private var playingToken: android.media.session.MediaSession.Token? = null
        private var coverToken: android.media.session.MediaSession.Token? = null
        private var coverMetadata: MediaMetadata? = null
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
            override fun onMediaChanged(controller: MediaController, metadata: MediaMetadata) = schedule()
            override fun onPlaybackStateChanged(controller: MediaController, state: PlaybackState) = schedule()
            override fun onSessionDestroyed(controller: MediaController) = schedule()
        }

        fun attach() {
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

            // Above theme background, below panel content. Missing/late backgrounds are handled
            // again on layout. Never change host notification order or touch handlers.
            panel.addView(spectrum, 0, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            ))
            panel.addOnLayoutChangeListener(layoutListener)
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
                    attached = panel.isAttachedToWindow && panel.isShown,
                    awake = panel.display?.state == Display.STATE_ON &&
                        (read(wakefulness, "mWakefulness") as Int) == 2,
                    dozing = aodTransition || invoke(status, "isDozing") as Boolean ||
                        (invoke(status, "getDozeAmount") as Float) > 0f,
                    keyguard = showing && state == 1,
                    blocked = read(keyguard, "mOccluded") as Boolean ||
                        read(keyguard, "mPrimaryBouncerShowing") as Boolean ||
                        read(keyguard, "mKeyguardGoingAway") as Boolean ||
                        read(keyguard, "mKeyguardFadingAway") as Boolean,
                    notificationVisible = invoke(expand, "getVisible") as Boolean &&
                        invoke(expand, "getAppearance") as Boolean &&
                        (invoke(expand, "getExpandHeight") as Float) > 0f,
                    controlCenterVisible = invoke(controlCenter, "getExpanded") as Boolean ||
                        invoke(shade, "getSwitching") as Boolean,
                    playing = controller != null,
                )
                if (!gate.capture) {
                    stop()
                    return
                }
                updateConfig()
                updateColor(controller!!)
                if (!requested || playingToken != controller.sessionToken) {
                    stop()
                    requested = true
                    playingToken = controller.sessionToken
                    capture.start()
                    YLog.info(TAG, "FFT requested for ${controller.packageName} (global mix)")
                }
            } catch (error: Exception) {
                stop()
                YLog.error(TAG, "H4 state unavailable; visualizer hidden", error)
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
            spectrum.setConfig(height, count, width)
            capture.setBarCount(count)
        }

        private fun positionLayer() {
            val background = hostField(owner, "themeBackgroundView").get(owner) as? View
            if (background?.parent === panel) {
                val current = panel.indexOfChild(spectrum)
                val backgroundIndex = panel.indexOfChild(background)
                if (current <= backgroundIndex) {
                    panel.removeView(spectrum)
                    panel.addView(spectrum, panel.indexOfChild(background) + 1)
                }
            }
        }

        private fun monetColor(): Int = context.getColor(android.R.color.system_accent1_200)

        private fun updateColor(controller: MediaController) {
            val mode = prefs.getInt(AudioVisualizerPrefs.KEY_COLOR_MODE, AudioVisualizerPrefs.COLOR_COVER)
            val metadata = controller.metadata
            if (mode == AudioVisualizerPrefs.COLOR_COVER &&
                (coverToken != controller.sessionToken || coverMetadata !== metadata)) {
                coverToken = controller.sessionToken
                coverMetadata = metadata
                coverColor = null
                val ticket = ++colorTicket
                val bitmap = metadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                    ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_ART)
                    ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
                if (bitmap != null) paletteWorker.execute {
                    val color = runCatching {
                        val hsv = FloatArray(3)
                        Color.colorToHSV(CoverColorExtractor.backdropColor(bitmap), hsv)
                        hsv[2] = maxOf(hsv[2], 0.8f)
                        Color.HSVToColor(hsv)
                    }.getOrNull()
                    main.post {
                        if (!closed && ticket == colorTicket) {
                            coverColor = color
                            schedule()
                        }
                    }
                }
            }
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
                capture.stop()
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
            panel.removeOnLayoutChangeListener(layoutListener)
            runCatching { prefs.unregisterOnSharedPreferenceChangeListener(preferenceListener) }
            SystemUIMediaUtils.unregisterListener(mediaListener)
            if (receiverRegistered) runCatching { context.unregisterReceiver(receiver) }
            (spectrum.parent as? ViewGroup)?.removeView(spectrum)
            capture.close()
            paletteWorker.shutdown()
        }
    }

    private fun hostField(owner: Any, name: String): Field = fields.getOrPut(owner.javaClass to name) {
        var type: Class<*>? = owner.javaClass
        var found: Field? = null
        while (type != null) {
            val field = runCatching { type!!.getDeclaredField(name) }.getOrNull()
            if (field != null) { found = field; break }
            type = type.superclass
        }
        (found ?: throw NoSuchFieldException("${owner.javaClass.name}.$name"))
            .apply { isAccessible = true }
    }

    private fun read(owner: Any, name: String): Any = hostField(owner, name).get(owner)
        ?: throw IllegalStateException("Null H4 member $name")

    private fun invoke(owner: Any, name: String): Any = methods.getOrPut(owner.javaClass to name) {
        owner.javaClass.getMethod(name)
    }.invoke(owner)
        ?: throw IllegalStateException("Null H4 result $name")
}
