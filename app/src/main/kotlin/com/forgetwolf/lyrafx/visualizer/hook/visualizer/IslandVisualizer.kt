package com.forgetwolf.lyrafx.visualizer.hook.visualizer

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.graphics.Rect
import android.os.SystemClock
import java.util.Locale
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
import android.view.ViewGroup
import android.widget.FrameLayout
import com.forgetwolf.lyrafx.visualizer.hook.IslandDiagnostics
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
    private var active: Entry? = null
    private var activeUid = -1
    private var failedUid = -1
    private var context: Context? = null
    private var captureStartedAt = 0L
    private var awaitingFirstFrame = false
    private var restoringNative = false
    private var ready = false
    private var topColor = Color.WHITE
    private var bottomColor = Color.WHITE
    private val tick = Runnable { reconcile() }

    fun install(module: XposedModule, host: ClassLoader) {
        IslandDiagnostics.event("islandInstall", "entered")
        if (engine != null) return
        val hook = BaseHook(module, "LyraFXIsland")
        engine = hook
        hook.transaction("plugin-loader") {
            val factory = host.loadClass("com.android.systemui.shared.plugins.PluginInstance\$PluginFactory")
            after(factory.getDeclaredMethod("createClassLoader"), "created") { chain, result ->
                val owner = chain.thisObject ?: return@after
                val info = reflect.field(owner, "pluginAppInfo") as ApplicationInfo
                IslandDiagnostics.event("pluginLoader", info.packageName)
                if (info.packageName == PLUGIN && result is ClassLoader) main.post { installPlugin(result) }
            }
        }?.let(handles::add)
        try {
            val cache = host.loadClass("com.miui.systemui.plugin.PluginInstanceInjector")
                .getDeclaredField("sClassLoaders").apply { isAccessible = true }.get(null) as? Map<*, *>
            IslandDiagnostics.event("pluginCache", "keys=${cache?.keys}")
            (cache?.get(PLUGIN) as? ClassLoader)?.let { loader -> main.post { installPlugin(loader) } }
        } catch (error: Exception) { hook.failure("cached-loader", error) }
    }

    private fun installPlugin(loader: ClassLoader) {
        IslandDiagnostics.event("pluginInstall", "requested already=${loader in installed}")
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
                        bind(holder, false)
                        val entry = entries[holder] ?: return@intercept chain.proceed()
                        if (!entry.playing || failedUid == entry.uid) return@intercept chain.proceed()
                        entry.requested = true
                        IslandDiagnostics.event("playbackRequest", "method=$name uid=${entry.uid}")
                        if (!configuration.islandEnabled) return@intercept chain.proceed()
                        show(entry) // Own the slot immediately; show static dots until the first PCM frame.
                        reconcile()
                        null
                    }
                    "onHidden", "onDetach" -> before(method, name) { chain ->
                        val holder = chain.thisObject ?: return@before
                        entries[holder]?.let { entry ->
                            entry.hostVisible = false
                            if (active === entry) stopCapture()
                        }
                        if (name == "onDetach") remove(holder)
                        schedule()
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
        installed += loader
        IslandDiagnostics.event("pluginInstall", "installed")
        HookLog.info("LyraFXIsland", "H4 music plugin contracts installed")
    }

    fun setConfiguration(config: VisualizerConfig) {
        val changed = configuration.islandEnabled != config.islandEnabled
        configuration = config
        IslandDiagnostics.event("islandConfig", "enabled=${config.islandEnabled}")
        if (changed) failedUid = -1
        if (!config.islandEnabled) stopCapture(release = true)
        schedule()
    }

    fun setPanelBlocked(blocked: Boolean) {
        if (panelBlocked == blocked) return
        panelBlocked = blocked
        IslandDiagnostics.event("panelBlocked", blocked.toString())
        schedule()
    }

    fun setControlCenterVisible(visible: Boolean) {
        if (controlCenterVisible == visible) return
        controlCenterVisible = visible
        IslandDiagnostics.event("controlCenterVisible", visible.toString())
        schedule()
    }

    fun setPanelActive(value: Boolean) {
        if (panelActive == value) return
        panelActive = value
        IslandDiagnostics.event("panelActive", value.toString())
        schedule()
    }

    private fun bind(holder: Any, shown: Boolean) {
        try {
            val pic = reflect.call(reflect.field(holder, "picInfo"), "getPic") as? String
            val module = reflect.call(holder, "getModule") as? String
            IslandDiagnostics.event("lastBinding", "module=$module pic=$pic shown=$shown")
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
                val wave = IslandWaveView(container.context).apply { visibility = View.GONE; palette(topColor, bottomColor) }
                val native = listOf("lottieView", "lottieViewStub", "lottieBigView", "lottieBigViewStub")
                    .firstNotNullOfOrNull { name -> runCatching { (reflect.nullableField(holder, name) as? View)?.layoutParams as? FrameLayout.LayoutParams }.getOrNull() }
                val params = native?.takeIf { it.width > 0 && it.height > 0 }?.let { FrameLayout.LayoutParams(it) }
                    ?: FrameLayout.LayoutParams((20 * container.resources.displayMetrics.density).toInt(), (20 * container.resources.displayMetrics.density).toInt(), android.view.Gravity.CENTER)
                container.addView(wave, params)
                Entry(holder, container, wave).also { entries[holder] = it }
            }
            if (entry.uid != uid && active === entry) stopCapture()
            IslandDiagnostics.event("bindingUid", uid.toString())
            entry.uid = uid
            entry.playing = pic == "musicWave"
            if (!entry.playing) {
                entry.requested = false
                if (active === entry) stopCapture()
                entry.wave.clear()
                entry.wave.visibility = View.GONE
                entry.hidden.forEach { (view, visibility) -> view.visibility = visibility }
                entry.hidden.clear()
            }
            if (shown) entry.hostVisible = true
            schedule()
        } catch (error: Exception) {
            IslandDiagnostics.error("islandBindError", error)
            remove(holder)
            engine?.failure("bind", error)
        }
    }

    fun activate(application: Application) {
        if (engine == null || context != null) return
        try {
            initialize(application)
            IslandDiagnostics.event("islandApplication", application.packageName)
            schedule()
        } catch (error: Exception) {
            capture?.close()
            capture = null
            context = null
            IslandDiagnostics.error("islandApplicationError", error)
        }
    }

    private fun initialize(app: Context) {
        if (context != null) return
        context = app
        capture = AudioPolicyCapture(app, { values, count ->
            IslandDiagnostics.count("spectrumFrames")
            if ((0 until count).any { values[it] > 0f }) IslandDiagnostics.count("nonzeroFrames")
            active?.takeIf { ready && eligible(it) }?.let {
                if (awaitingFirstFrame) {
                    awaitingFirstFrame = false
                    IslandDiagnostics.event("firstSpectrumDelayMs", (SystemClock.uptimeMillis() - captureStartedAt).toString())
                }
                entries.values.filter { entry -> entry.uid == activeUid && eligible(entry) }.forEach { entry ->
                    show(entry)
                    entry.wave.levels(values, count)
                }
            }
        }, { available ->
            IslandDiagnostics.event("captureReady", "available=$available uid=$activeUid")
            ready = available
            if (available) active?.let { if (eligible(it)) show(it) else stopCapture() }
            else { failedUid = activeUid; stopCapture(release = true) }
        }).also { it.setBarCount(32) }
        app.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_SCREEN_OFF) stopCapture()
                schedule()
            }
        }, IntentFilter().apply { addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_USER_PRESENT) }, Context.RECEIVER_NOT_EXPORTED)
    }

    private fun eligible(entry: Entry): Boolean = try {
        fun report(reason: String) {
            if (entry.lastReason != reason) {
                entry.lastReason = reason
                IslandDiagnostics.event("gate:${System.identityHashCode(entry)}", reason)
            }
        }
        report("enabled=${configuration.islandEnabled} requested=${entry.requested} hostVisible=${entry.hostVisible} playing=${entry.playing} attached=${entry.container.isAttachedToWindow} shown=${entry.container.isShown}")
        val app = context
        app != null && configuration.islandEnabled && entry.requested && entry.hostVisible && entry.playing &&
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

    private fun reconcile() {
        main.removeCallbacks(tick)
        IslandDiagnostics.event("entryCount", entries.size.toString())
        if (context == null) { stopCapture(); return }
        val next = active?.takeIf { eligible(it) } ?: entries.values.firstOrNull { eligible(it) }
        if (next == null) { stopCapture(); failedUid = -1 }
        else if (active !== next || activeUid != next.uid) {
            stopCapture()
            if (failedUid != next.uid) {
                active = next; activeUid = next.uid; ready = false
                captureStartedAt = SystemClock.uptimeMillis()
                awaitingFirstFrame = true
                IslandDiagnostics.event("captureRequest", next.uid.toString())
                show(next)
                capture?.start(next.uid)
            }
        }
        if (configuration.islandEnabled && entries.isNotEmpty()) main.postDelayed(tick, 200L)
    }

    private fun schedule() { main.removeCallbacks(tick); main.post(tick) }

    private fun show(entry: Entry) {
        IslandDiagnostics.event("renderer", "visible uid=${entry.uid}")
        for (i in 0 until entry.container.childCount) {
            val child = entry.container.getChildAt(i)
            if (child !== entry.wave && child.visibility == View.VISIBLE) {
                entry.hidden.putIfAbsent(child, child.visibility)
                child.visibility = View.GONE
                if (child.javaClass.name == "com.airbnb.lottie.LottieAnimationView") {
                    runCatching { reflect.callNullable(child, "cancelAnimation") }
                }
            }
        }
        entry.wave.visibility = View.VISIBLE
    }

    private fun stopCapture(release: Boolean = false) {
        ready = false
        awaitingFirstFrame = false
        if (active != null) capture?.stop()
        active = null; activeUid = -1
        entries.values.forEach { entry ->
            val wasVisible = entry.wave.visibility == View.VISIBLE
            entry.wave.visibility = View.GONE
            entry.wave.clear()
            if (release) {
                entry.hidden.forEach { (view, visibility) -> view.visibility = visibility }
                entry.hidden.clear()
                if (wasVisible && entry.hostVisible && entry.container.isAttachedToWindow && entry.container.isShown) {
                    restoringNative = true
                    try {
                        runCatching { entry.holder.javaClass.getDeclaredMethod("playAnimation").apply { isAccessible = true }.invoke(entry.holder) }
                    } finally { restoringNative = false }
                }
            }
        }
    }

    private fun remove(holder: Any) {
        val entry = entries[holder] ?: return
        if (active === entry) stopCapture()
        entry.hidden.forEach { (view, visibility) -> view.visibility = visibility }
        entries.remove(holder)
        entry.container.removeView(entry.wave)
    }

    private class Entry(val holder: Any, val container: FrameLayout, val wave: IslandWaveView) {
        val visibleBounds = Rect()
        var lastReason = ""
        var uid = -1
        var requested = false
        var playing = false
        var hostVisible = true
        val hidden = IdentityHashMap<View, Int>()
    }
}

/** Static waiting dots, then five sampled rounded bars drawn on the next display frame. */
internal class IslandWaveView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val target = FloatArray(5)
    private val shown = FloatArray(5)
    private var top = Color.WHITE
    private var bottom = Color.WHITE
    private var hasData = false
    private var statsStart = 0L
    private var statsFrames = 0
    private val minima = FloatArray(5) { 1f }
    private val maxima = FloatArray(5)
    private val sums = DoubleArray(5)
    private val clipped = IntArray(5)

    fun palette(a: Int, b: Int) { top = (a and 0x00FFFFFF) or 0x99000000.toInt(); bottom = (b and 0x00FFFFFF) or 0x99000000.toInt(); if (width > 0) shader(); invalidate() }
    private fun shader() { paint.shader = LinearGradient(0f, 0f, 0f, height.toFloat().coerceAtLeast(1f), top, bottom, Shader.TileMode.CLAMP) }
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) { shader() }
    fun levels(values: FloatArray, count: Int) {
        IslandBands.map(values, count, target)
        target.copyInto(shown)
        hasData = true
        recordRange()
        if (visibility == VISIBLE) postInvalidateOnAnimation()
    }
    private fun recordRange() {
        val now = SystemClock.uptimeMillis()
        if (statsStart == 0L) statsStart = now
        statsFrames++
        for (i in 0..4) {
            minima[i] = minOf(minima[i], target[i]); maxima[i] = maxOf(maxima[i], target[i])
            sums[i] += target[i].toDouble()
            if (target[i] >= 0.98f) clipped[i]++
        }
        if (now - statsStart < 5000L) return
        val summary = (0..4).joinToString("; ") { i ->
            String.format(Locale.ROOT, "b%d min=%.3f mean=%.3f max=%.3f clipped=%.1f%%", i + 1,
                minima[i], sums[i] / statsFrames, maxima[i], clipped[i] * 100.0 / statsFrames)
        }
        IslandDiagnostics.event("fiveBandRange", "frames=$statsFrames windowMs=${now - statsStart}; $summary")
        resetRange()
    }
    private fun resetRange() {
        statsStart = 0L; statsFrames = 0
        minima.fill(1f); maxima.fill(0f); sums.fill(0.0); clipped.fill(0)
    }
    fun clear() { hasData = false; invalidate(); target.fill(0f); shown.fill(0f); resetRange() }
    override fun onDetachedFromWindow() { clear(); super.onDetachedFromWindow() }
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
