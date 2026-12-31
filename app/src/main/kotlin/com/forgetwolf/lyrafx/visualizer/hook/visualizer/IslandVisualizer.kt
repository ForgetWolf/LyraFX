package com.forgetwolf.lyrafx.visualizer.hook.visualizer

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.graphics.Rect
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.view.View
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import com.forgetwolf.lyrafx.visualizer.config.VisualizerConfig
import com.forgetwolf.lyrafx.visualizer.hook.engine.BaseHook
import com.forgetwolf.lyrafx.visualizer.hook.engine.HostAccess
import com.forgetwolf.lyrafx.visualizer.hook.engine.HookLog
import io.github.libxposed.api.XposedModule
import java.util.IdentityHashMap

/** H4 plugin adapter. All holder/view/capture ownership changes run on SystemUI's main thread. */
internal object IslandVisualizer {
    private const val PLUGIN = "miui.systemui.plugin"
    private const val HOLDER = "miui.systemui.dynamicisland.module.IslandIconViewHolder"
    private val main = Handler(Looper.getMainLooper())
    private val reflect = HostAccess()
    private val entries = IdentityHashMap<Any, Entry>()
    private val installed = mutableSetOf<ClassLoader>()
    private val handles = mutableListOf<AutoCloseable>()
    private var configuration = VisualizerConfig()
    private var engine: BaseHook? = null
    private var panelBlocked = true
    private var panelActive = false
    private var controlCenterVisible = false
    private var capture: AudioPolicyCapture? = null
    private val spectrum = IslandSpectrumCache()
    private val latest = FloatArray(32)
    private var sessionId = 0L
    private var activeUid = -1
    private var failedUid = -1
    private val pausedUids = mutableSetOf<Int>()
    private var context: Context? = null
    private var restoringNative = false
    private var ready = false
    private var topColor = Color.WHITE
    private var bottomColor = Color.WHITE
    private val tick = Runnable { reconcile(preserveExitFrame = true) }

    fun install(module: XposedModule, host: ClassLoader) {
        if (engine != null) return
        val hook = BaseHook(module, "LyraFXIsland")
        engine = hook
        hook.transaction("plugin-loader") {
            val factory = host.loadClass("com.android.systemui.shared.plugins.PluginInstance\$PluginFactory")
            after(factory.getDeclaredMethod("createClassLoader"), "created") { chain, result ->
                val owner = chain.thisObject ?: return@after
                val info = reflect.field(owner, "pluginAppInfo") as ApplicationInfo
                if (info.packageName == PLUGIN && result is ClassLoader) main.post { installPlugin(result) }
            }
        }?.let(handles::add)
        try {
            val cache = host.loadClass("com.miui.systemui.plugin.PluginInstanceInjector")
                .getDeclaredField("sClassLoaders").apply { isAccessible = true }.get(null) as? Map<*, *>
            (cache?.get(PLUGIN) as? ClassLoader)?.let { loader -> main.post { installPlugin(loader) } }
        } catch (error: Exception) { hook.failure("cached-loader", error) }
    }

    private fun installPlugin(loader: ClassLoader) {
        if (loader in installed) return
        val hook = engine ?: return
        val handle = hook.transaction("music-plugin") {
            val type = loader.loadClass(HOLDER)
            for (field in listOf("iconContainer", "picInfo", "data", "lottieView", "lottieViewStub")) {
                type.getDeclaredField(field)
            }
            for (name in listOf("bind", "playAnimation", "playBigAnimation", "onShow", "onHidden", "onDetach")) {
                val method = type.declaredMethods.single { it.name == name }.apply { isAccessible = true }
                when (name) {
                    "playAnimation", "playBigAnimation" -> intercept(method, name) { chain ->
                        if (Looper.myLooper() != Looper.getMainLooper()) return@intercept chain.proceed()
                        val holder = chain.thisObject ?: return@intercept chain.proceed()
                        if (restoringNative) return@intercept chain.proceed()
                        // Playback may be requested inside bind, before its after-hook runs.
                        bind(holder, false, name == "playBigAnimation")
                        val entry = entries[holder] ?: return@intercept chain.proceed()
                        if (!entry.playing || failedUid == entry.uid) return@intercept chain.proceed()
                        entry.requested = true
                        if (!configuration.islandEnabled) return@intercept chain.proceed()
                        prepareEntry(entry)
                        show(entry) // Own the slot immediately; show static dots until the first PCM frame.
                        syncCachedFrame(entry, requestDraw = true)
                        reconcile(preserveExitFrame = true)
                        null
                    }
                    "onHidden", "onDetach" -> {
                        before(method, name) { chain ->
                            val holder = chain.thisObject ?: return@before
                            entries[holder]?.let { entry ->
                                entry.hostVisible = false
                                reconcile(preserveExitFrame = true)
                            }
                            if (name == "onDetach") remove(holder)
                            schedule()
                        }
                    }
                    else -> after(method, name) { chain, _ ->
                        val holder = chain.thisObject ?: return@after
                        bind(holder, name == "onShow")
                    }
                }
            }
            val color = type.getDeclaredMethod("getLottieColor", android.graphics.Bitmap::class.java)
            after(color, "native-colors") { _, result ->
                if (result != null) {
                    fun component(normal: String, obfuscated: String): Int =
                        (runCatching { reflect.field(result, normal) }.getOrElse { reflect.field(result, obfuscated) } as Number).toInt()
                    val top = component("first", "a")
                    val bottom = component("second", "b")
                    main.post { topColor = top; bottomColor = bottom; entries.values.forEach { it.wave.palette(top, bottom) } }
                }
            }
        } ?: return
        handles += handle
        // A composition requested before takeover may finish loading asynchronously. Block
        // only owned music views here; unrelated SystemUI Lottie animations stay untouched.
        hook.transaction("owned-lottie-playback") {
            val lottie = loader.loadClass("com.airbnb.lottie.LottieAnimationView")
            val playback = lottie.declaredMethods.filter { it.name in setOf("playAnimation", "resumeAnimation") && it.parameterCount == 0 }
            check(playback.any { it.name == "playAnimation" }) { "Lottie playAnimation contract unavailable" }
            for (method in playback) {
                intercept(method, method.name) { chain ->
                    if (restoringNative || !configuration.islandEnabled || Looper.myLooper() != Looper.getMainLooper()) {
                        return@intercept chain.proceed()
                    }
                    val native = chain.thisObject ?: return@intercept chain.proceed()
                    val owner = entries.values.firstOrNull { entry ->
                        entry.requested && entry.playing && failedUid != entry.uid &&
                            ((native is View && entry.hidden.containsKey(native)) || listOf("lottieView", "lottieBigView").any { field ->
                                runCatching { reflect.nullableField(entry.holder, field) === native }.getOrDefault(false)
                            })
                    } ?: return@intercept chain.proceed()
                    reflect.callNullable(native, "cancelAnimation")
                    show(owner)
                    null
                }
            }
        }?.let(handles::add)
        installed += loader
        HookLog.info("LyraFXIsland", "H4 music plugin contracts installed")
    }

    fun setConfiguration(config: VisualizerConfig) {
        val changed = configuration.islandEnabled != config.islandEnabled
        configuration = config
        if (changed) failedUid = -1
        if (!config.islandEnabled) stopCapture(preserveExitFrame = false, release = true)
        schedule()
    }

    fun setPanelBlocked(blocked: Boolean) {
        if (panelBlocked == blocked) return
        panelBlocked = blocked
        schedule()
    }

    fun setControlCenterVisible(visible: Boolean) {
        if (controlCenterVisible == visible) return
        controlCenterVisible = visible
        schedule()
    }

    fun setPanelActive(value: Boolean) {
        if (panelActive == value) return
        panelActive = value
        schedule()
    }

    private fun bind(holder: Any, shown: Boolean, bigRequest: Boolean? = null) {
        try {
            val pic = reflect.call(reflect.field(holder, "picInfo"), "getPic") as? String
            val module = reflect.call(holder, "getModule") as? String
            // A small/circular template is artwork, never a spectrum replacement target.
            if (pic != "musicWave" && pic != "musicPause" || module?.contains("small", ignoreCase = true) == true) {
                remove(holder)
                return
            }
            val container = reflect.field(holder, "iconContainer") as FrameLayout
            val data = reflect.field(holder, "data")
            val extras = reflect.call(data, "getExtras") as Bundle
            val source = extras.getString("miui.pkg.name") ?: return
            val appId = container.context.packageManager.getApplicationInfo(source, 0).uid % 100000
            val uid = extras.getInt("miui.user.id", Process.myUid() / 100000) * 100000 + appId
            if (uid < 10000) return
            if (entries[holder]?.container !== container) remove(holder)
            val entry = entries[holder] ?: run {
                val wave = IslandWaveView(container.context).apply {
                    visibility = View.GONE
                    palette(topColor, bottomColor)
                    lifecycleChanged = { schedule() }
                }
                val params = nativeLayout(holder, container, bigRequest)
                container.addView(wave, params)
                Entry(holder, container, wave).also { entry ->
                    entries[holder] = entry
                    wave.prepareFrame = { syncCachedFrame(entry, requestDraw = false) }
                    wave.frameCleared = {
                        entry.deliveredSession = -1L
                        entry.deliveredFrame = -1L
                    }
                }
            }
            if (bigRequest != null) {
                entry.nativePlayback = if (bigRequest) "playBigAnimation" else "playAnimation"
                entry.wave.layoutParams = nativeLayout(holder, container, bigRequest)
            }
            if (entry.uid != uid) {
                entry.wave.clear()
                entry.deliveredSession = -1L
                entry.deliveredFrame = -1L
            }
            entry.uid = uid
            entry.playing = pic == "musicWave"
            if (entry.playing) pausedUids.remove(uid) else pausedUids.add(uid)
            if (!entry.playing) {
                if (activeUid == uid) stopCapture(preserveExitFrame = false)
                entry.requested = false
                entry.wave.clear()
                entry.wave.visibility = View.GONE
                entry.hidden.forEach { (view, visibility) -> view.visibility = visibility }
                entry.hidden.clear()
                entry.nativeStopped = false
            }
            if (shown) {
                entry.hostVisible = true
                prepareEntry(entry)
            }
            if (entry.playing) syncCachedFrame(entry, requestDraw = true)
            reconcile(preserveExitFrame = entry.playing)
        } catch (error: Exception) {
            remove(holder)
            engine?.failure("bind", error)
        }
    }

    private fun nativeLayout(holder: Any, container: FrameLayout, bigRequest: Boolean?): FrameLayout.LayoutParams {
        val big = bigRequest ?: ((reflect.call(reflect.field(holder, "picInfo"), "getType") as? Number)?.toInt() == 7)
        val fields = if (big) listOf("lottieBigView", "lottieBigViewStub") else listOf("lottieView", "lottieViewStub")
        for (field in fields) {
            val view = runCatching { reflect.nullableField(holder, field) as? View }.getOrNull()
            val params = view?.layoutParams as? FrameLayout.LayoutParams
            if (params != null && params.width > 0 && params.height > 0) return FrameLayout.LayoutParams(params)
        }
        val resources = container.resources
        val id = resources.getIdentifier(if (big) "island_big_icon_size" else "island_fix_icon_size", "dimen", PLUGIN)
        val size = if (id != 0) resources.getDimensionPixelSize(id)
            else ((if (big) 26 else 20) * resources.displayMetrics.density).toInt()
        return FrameLayout.LayoutParams(size, size, android.view.Gravity.CENTER)
    }

    fun activate(application: Application) {
        if (engine == null || context != null) return
        try {
            initialize(application)
            schedule()
        } catch (error: Exception) {
            capture?.close()
            capture = null
            context = null
            HookLog.error("LyraFXIsland", "Cannot initialize island capture", error)
        }
    }

    private fun initialize(app: Context) {
        if (context != null) return
        context = app
        capture = AudioPolicyCapture(app, { values, count ->
            if (ready && activeUid >= 10000) {
                val subscribers = entries.values.filter { it.uid == activeUid && eligible(it) }
                if (subscribers.isEmpty()) {
                    reconcile(preserveExitFrame = true)
                } else {
                    spectrum.update(activeUid, sessionId, values, count)
                    subscribers.forEach { deliverLatest(it) }
                }
            }
        }, { available ->
            ready = available
            if (available) reconcile(preserveExitFrame = true)
            else { failedUid = activeUid; stopCapture(preserveExitFrame = false, release = true) }
        }).also { it.setBarCount(32) }
        app.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_SCREEN_OFF) stopCapture(preserveExitFrame = false)
                schedule()
            }
        }, IntentFilter().apply { addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_USER_PRESENT) }, Context.RECEIVER_NOT_EXPORTED)
    }

    private fun eligible(entry: Entry): Boolean = try {
        val app = context
        app != null && configuration.islandEnabled && entry.requested && entry.hostVisible && entry.playing && entry.uid !in pausedUids &&
            entry.container.isAttachedToWindow && entry.container.isShown && entry.container.windowVisibility == View.VISIBLE &&
            app.getSystemService(PowerManager::class.java)?.isInteractive == true && actuallyVisible(entry)
    } catch (_: Exception) { false }

    private fun actuallyVisible(entry: Entry): Boolean {
        var node: View? = entry.container
        while (node != null) {
            if (node.alpha <= 0.01f || node.visibility != View.VISIBLE) return false
            node = node.parent as? View
        }
        return entry.container.getGlobalVisibleRect(entry.visibleBounds) && !entry.visibleBounds.isEmpty
    }

    private fun reconcile(preserveExitFrame: Boolean) {
        main.removeCallbacks(tick)
        if (context == null) { stopCapture(preserveExitFrame = false); return }
        val visible = entries.values.filter { eligible(it) }
        val nextUid = visible.firstOrNull { it.uid == activeUid }?.uid ?: visible.firstOrNull()?.uid
        if (nextUid == null) {
            stopCapture(preserveExitFrame = preserveExitFrame)
            failedUid = -1
            return
        }
        val reusing = activeUid == nextUid
        if (!reusing) {
            // A stopped session is already invalid. Do not clear unrelated exit views
            // just because a different visible view is starting a replacement session.
            if (activeUid >= 10000) stopCapture(preserveExitFrame = false)
            if (failedUid == nextUid) return
            visible.filter { it.uid == nextUid }.forEach { entry ->
                entry.wave.clear(requestDraw = true)
            }
            activeUid = nextUid
            sessionId++
            spectrum.begin(nextUid, sessionId)
            ready = false
            capture?.start(nextUid)
        }
        visible.filter { it.uid == activeUid }.forEach { entry ->
            // Only eligible participants may leave the frozen state. Hidden exit views
            // must not resume merely because another view has started the same UID.
            prepareEntry(entry)
            deliverLatest(entry)
        }
    }

    private fun prepareEntry(entry: Entry) {
        if (entry.wave.frozenForExit) {
            entry.wave.clear()
        }
    }

    private fun deliverLatest(entry: Entry) {
        show(entry)
        syncCachedFrame(entry, requestDraw = true)
    }

    /** Data-only handoff: safe during pre-draw; never starts capture or changes layout. */
    private fun syncCachedFrame(entry: Entry, requestDraw: Boolean) {
        if (!configuration.islandEnabled || !ready || activeUid < 10000 || entry.uid != activeUid ||
            !entry.requested || !entry.playing || !entry.hostVisible || entry.uid in pausedUids ||
            failedUid == entry.uid || entry.wave.frozenForExit) return
        if (entry.wave.hasSamples && entry.deliveredSession == sessionId && entry.deliveredFrame == spectrum.sequence) return
        val count = spectrum.copyLatest(activeUid, sessionId, latest)
        if (count == 0) {
            return
        }
        entry.wave.applyLevels(latest, count, requestDraw)
        entry.deliveredSession = sessionId
        entry.deliveredFrame = spectrum.sequence
    }

    private fun schedule() { main.removeCallbacks(tick); main.post(tick) }

    private fun show(entry: Entry) {
        for (i in 0 until entry.container.childCount) {
            val child = entry.container.getChildAt(i)
            if (child !== entry.wave && child.visibility == View.VISIBLE) {
                entry.hidden.putIfAbsent(child, child.visibility)
                child.visibility = View.GONE
            }
        }
        if (!entry.nativeStopped) {
            for (field in listOf("lottieView", "lottieBigView")) {
                val native = runCatching { reflect.nullableField(entry.holder, field) }.getOrNull() ?: continue
                runCatching { reflect.callNullable(native, "cancelAnimation") }
                    .onFailure { engine?.failure("cancel-native-$field", it) }
            }
            entry.nativeStopped = true
        }
        entry.wave.visibility = View.VISIBLE
    }

    private fun stopCapture(preserveExitFrame: Boolean, release: Boolean = false) {
        ready = false
        if (activeUid >= 10000) {
            capture?.stop()
        }
        activeUid = -1
        spectrum.clear()
        entries.values.forEach { entry ->
            val wasVisible = entry.wave.visibility == View.VISIBLE
            // Keep the owned slot measurable before its first layout. Hiding both the native
            // children and our replacement can collapse a wrap-content container to zero,
            // making the visible-rect gate fail forever and preventing capture from starting.
            val keepSlot = !release && configuration.islandEnabled && entry.requested &&
                entry.playing && failedUid != entry.uid
            entry.wave.visibility = if (keepSlot) View.VISIBLE else View.GONE
            val preserve = preserveExitFrame && keepSlot && entry.wave.hasSamples &&
                entry.container.isAttachedToWindow && entry.container.windowVisibility == View.VISIBLE &&
                context?.getSystemService(PowerManager::class.java)?.isInteractive == true && actuallyVisible(entry)
            if (preserve) entry.wave.freezeForExit()
            else entry.wave.clear()
            entry.deliveredSession = -1L
            entry.deliveredFrame = -1L
            if (release) {
                entry.hidden.forEach { (view, visibility) -> view.visibility = visibility }
                entry.hidden.clear()
                entry.nativeStopped = false
                if (wasVisible && entry.hostVisible && entry.container.isAttachedToWindow && entry.container.isShown) {
                    restoringNative = true
                    try {
                        runCatching {
                            val method = entry.holder.javaClass.declaredMethods.single { it.name == entry.nativePlayback }.apply { isAccessible = true }
                            if (method.parameterCount == 0) method.invoke(entry.holder)
                            else method.invoke(entry.holder, reflect.field(entry.holder, "data"))
                        }
                    } finally { restoringNative = false }
                }
            }
        }
    }

    private fun remove(holder: Any) {
        val entry = entries[holder] ?: return
        entry.hidden.forEach { (view, visibility) -> view.visibility = visibility }
        entries.remove(holder)
        entry.wave.prepareFrame = null
        entry.wave.clear()
        entry.wave.frameCleared = null
        entry.container.removeView(entry.wave)
        reconcile(preserveExitFrame = true)
    }

    private class Entry(val holder: Any, val container: FrameLayout, val wave: IslandWaveView) {
        val visibleBounds = Rect()
        var uid = -1
        var deliveredSession = -1L
        var deliveredFrame = -1L
        var nativePlayback = "playAnimation"
        var nativeStopped = false
        var requested = false
        var playing = false
        var hostVisible = true
        val hidden = IdentityHashMap<View, Int>()
    }
}

/** Draws sampled bars, or static dots until the current session has data. */
internal class IslandWaveView(context: Context) : View(context) {
    var lifecycleChanged: (() -> Unit)? = null
    // This callback only copies existing data; it never changes layout or starts capture.
    var prepareFrame: (() -> Unit)? = null
    var frameCleared: (() -> Unit)? = null
    var frozenForExit = false
        private set
    private var observedTree: ViewTreeObserver? = null
    private var lastVisible: Boolean? = null
    private val bounds = Rect()
    private val visibilityObserver = ViewTreeObserver.OnPreDrawListener {
        var visible = isShown && windowVisibility == VISIBLE && getGlobalVisibleRect(bounds) && !bounds.isEmpty
        var node: View? = this
        while (visible && node != null) {
            visible = node.visibility == VISIBLE && node.alpha > 0.01f
            node = node.parent as? View
        }
        if (visible && (!hasData || frozenForExit)) prepareFrame?.invoke()
        if (!visible && frozenForExit) clear(requestDraw = false)
        if (lastVisible != visible) {
            lastVisible = visible
            lifecycleChanged?.invoke()
        }
        true
    }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shown = FloatArray(5)
    private var top = Color.WHITE
    private var bottom = Color.WHITE
    private var hasData = false
    val hasSamples: Boolean get() = hasData

    fun palette(a: Int, b: Int) {
        top = (a and 0x00FFFFFF) or 0x99000000.toInt()
        bottom = (b and 0x00FFFFFF) or 0x99000000.toInt()
        if (width > 0) shader()
        invalidate()
    }
    private fun shader() {
        paint.shader = LinearGradient(0f, 0f, 0f, height.toFloat().coerceAtLeast(1f), top, bottom, Shader.TileMode.CLAMP)
    }
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) { shader(); lifecycleChanged?.invoke() }
    fun applyLevels(values: FloatArray, count: Int, requestDraw: Boolean) {
        IslandBands.map(values, count, shown)
        hasData = true
        frozenForExit = false
        if (requestDraw && visibility == VISIBLE) postInvalidateOnAnimation()
    }
    fun freezeForExit() { if (hasData) frozenForExit = true }
    fun clear(requestDraw: Boolean = true) {
        hasData = false
        frozenForExit = false
        shown.fill(0f)
        frameCleared?.invoke()
        if (requestDraw) invalidate()
    }
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        lastVisible = null
        observedTree = viewTreeObserver.also { it.addOnPreDrawListener(visibilityObserver) }
        lifecycleChanged?.invoke()
    }
    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (frozenForExit && (visibility != VISIBLE || !isShown)) clear()
        lifecycleChanged?.invoke()
    }
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (frozenForExit && visibility != VISIBLE) clear()
        lifecycleChanged?.invoke()
    }
    override fun onDetachedFromWindow() {
        observedTree?.takeIf { it.isAlive }?.removeOnPreDrawListener(visibilityObserver)
        observedTree = null
        clear()
        super.onDetachedFromWindow()
        lifecycleChanged?.invoke()
    }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val barWidth = width / 12f
        val step = width / 5f
        for (i in 0..4) {
            val barHeight = if (hasData) height * (0.14f + 0.72f * shown[i].coerceIn(0f, 1f)) else barWidth
            val x = step * (i + 0.5f)
            canvas.drawRoundRect(x - barWidth / 2, (height - barHeight) / 2, x + barWidth / 2, (height + barHeight) / 2, barWidth / 2, barWidth / 2, paint)
        }
    }
}
