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
import android.view.ViewTreeObserver
import android.view.ViewGroup
import android.widget.FrameLayout
import com.forgetwolf.lyrafx.visualizer.hook.SystemMediaSessions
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
    private val spectrum = IslandSpectrumCache()
    private val latest = FloatArray(32)
    private var sessionId = 0L
    private var lastDecision = ""
    private var activeUid = -1
    private var failedUid = -1
    private val pausedUids = mutableSetOf<Int>()
    private var context: Context? = null
    private var captureStartedAt = 0L
    private var awaitingFirstFrame = false
    private var restoringNative = false
    private var ready = false
    private var topColor = Color.WHITE
    private var bottomColor = Color.WHITE
    private val tick = Runnable { reconcile(preserveExitFrame = true) }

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
                        bind(holder, false, name == "playBigAnimation")
                        val entry = entries[holder] ?: return@intercept chain.proceed()
                        if (!entry.playing || failedUid == entry.uid) return@intercept chain.proceed()
                        entry.requested = true
                        IslandDiagnostics.event("playbackRequest", "method=$name uid=${entry.uid}")
                        IslandDiagnostics.trace("playbackRequest", "method=$name session=$sessionId ${describe(entry)}")
                        if (!configuration.islandEnabled) return@intercept chain.proceed()
                        prepareEntry(entry, "playback:$name")
                        show(entry) // Own the slot immediately; show static dots until the first PCM frame.
                        syncCachedFrame(entry, requestDraw = true, origin = "playback:$name")
                        reconcile(preserveExitFrame = true)
                        null
                    }
                    "onHidden", "onDetach" -> {
                        before(method, name) { chain ->
                            val holder = chain.thisObject ?: return@before
                            entries[holder]?.let { entry ->
                                IslandDiagnostics.trace("holderLifecycle", "method=$name before ${describe(entry)}")
                                entry.hostVisible = false
                                reconcile("hidden", preserveExitFrame = true)
                            }
                            if (name == "onDetach") remove(holder, "holder.onDetach")
                            schedule()
                        }
                        after(method, "$name-completed") { chain, _ ->
                            val holder = chain.thisObject ?: return@after
                            IslandDiagnostics.trace("holderLifecycle", "method=$name after holder=${System.identityHashCode(holder)} ${entries[holder]?.let { describe(it) } ?: "entryRemoved"}")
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
                    IslandDiagnostics.count("blockedNativePlayback")
                    IslandDiagnostics.trace("nativePlaybackBlocked", "method=${method.name} session=$sessionId ${describe(owner)}")
                    null
                }
            }
        }?.let(handles::add)
        installed += loader
        IslandDiagnostics.event("pluginInstall", "installed")
        HookLog.info("LyraFXIsland", "H4 music plugin contracts installed")
    }

    fun setConfiguration(config: VisualizerConfig) {
        val changed = configuration.islandEnabled != config.islandEnabled
        configuration = config
        IslandDiagnostics.event("islandConfig", "enabled=${config.islandEnabled}")
        if (changed) failedUid = -1
        if (!config.islandEnabled) stopCapture("disabled", preserveExitFrame = false, release = true, origin = "setConfiguration")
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

    private fun bind(holder: Any, shown: Boolean, bigRequest: Boolean? = null) {
        try {
            val pic = reflect.call(reflect.field(holder, "picInfo"), "getPic") as? String
            val module = reflect.call(holder, "getModule") as? String
            IslandDiagnostics.event("lastBinding", "module=$module pic=$pic shown=$shown")
            // A small/circular template is artwork, never a spectrum replacement target.
            if (pic != "musicWave" && pic != "musicPause" || module?.contains("small", ignoreCase = true) == true) {
                remove(holder, "template:$module/$pic")
                return
            }
            val container = reflect.field(holder, "iconContainer") as FrameLayout
            val data = reflect.field(holder, "data")
            val extras = reflect.call(data, "getExtras") as Bundle
            val source = extras.getString("miui.pkg.name") ?: return
            val appId = container.context.packageManager.getApplicationInfo(source, 0).uid % 100000
            val uid = extras.getInt("miui.user.id", Process.myUid() / 100000) * 100000 + appId
            if (uid < 10000) return
            if (entries[holder]?.container !== container) remove(holder, "containerChanged")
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
                    wave.prepareFrame = { syncCachedFrame(entry, requestDraw = false, origin = "preDraw") }
                    wave.frameCleared = {
                        entry.deliveredSession = -1L
                        entry.deliveredFrame = -1L
                        entry.waitingForCache = false
                    }
                    wave.diagnosticContext = { "session=$sessionId activeUid=$activeUid entry=${System.identityHashCode(entry)} holder=${System.identityHashCode(holder)} uid=${entry.uid} delivered=${entry.deliveredSession}/${entry.deliveredFrame}" }
                    IslandDiagnostics.trace("viewCreated", describe(entry))
                }
            }
            if (bigRequest != null) {
                entry.nativePlayback = if (bigRequest) "playBigAnimation" else "playAnimation"
                entry.wave.layoutParams = nativeLayout(holder, container, bigRequest)
            }
            if (entry.uid != uid) {
                entry.wave.clear("bindingUid:${entry.uid}->$uid")
                entry.deliveredSession = -1L
                entry.deliveredFrame = -1L
                entry.subscriptionSession = -1L
                entry.waitingForCache = false
            }
            IslandDiagnostics.event("bindingUid", uid.toString())
            entry.uid = uid
            entry.sourcePackage = source
            entry.playing = pic == "musicWave"
            IslandDiagnostics.trace("binding", "pic=$pic shownCallback=$shown requestBig=$bigRequest session=$sessionId ${describe(entry)} media=${SystemMediaSessions.diagnosticPlaybackStates()}")
            if (entry.playing) pausedUids.remove(uid) else pausedUids.add(uid)
            if (!entry.playing) {
                if (activeUid == uid) stopCapture("pause", preserveExitFrame = false, origin = "bind.musicPause")
                entry.requested = false
                entry.wave.clear("binding.musicPause")
                entry.wave.visibility = View.GONE
                entry.hidden.forEach { (view, visibility) -> view.visibility = visibility }
                entry.hidden.clear()
                entry.nativeStopped = false
            }
            if (shown) {
                entry.hostVisible = true
                prepareEntry(entry, "onShow")
                IslandDiagnostics.trace("holderShown", "session=$sessionId ${describe(entry)}")
            }
            if (entry.playing) syncCachedFrame(entry, requestDraw = true, origin = "binding")
            reconcile(if (entry.playing) "bindingChanged" else "pause", preserveExitFrame = entry.playing)
        } catch (error: Exception) {
            IslandDiagnostics.error("islandBindError", error)
            IslandDiagnostics.trace("bindingFailure", "holder=${System.identityHashCode(holder)} cause=${error.javaClass.name}:${error.message}")
            remove(holder, "bindingFailure")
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
        IslandDiagnostics.event("islandRenderFix", "preDraw-cache-exit-freeze-v1")
        capture = AudioPolicyCapture(app, { values, count ->
            IslandDiagnostics.count("spectrumFrames")
            if ((0 until count).any { values[it] > 0f }) IslandDiagnostics.count("nonzeroFrames")
            if (ready && activeUid >= 10000) {
                val subscribers = entries.values.filter { it.uid == activeUid && eligible(it) }
                if (subscribers.isEmpty()) {
                    reconcile("notVisible", preserveExitFrame = true)
                } else {
                    if (awaitingFirstFrame) {
                        awaitingFirstFrame = false
                        IslandDiagnostics.trace("firstSpectrum", "session=$sessionId uid=$activeUid delayMs=${SystemClock.uptimeMillis() - captureStartedAt}")
                        IslandDiagnostics.event("firstSpectrumDelayMs", "session=$sessionId uid=$activeUid delay=${SystemClock.uptimeMillis() - captureStartedAt}")
                    }
                    if (!spectrum.update(activeUid, sessionId, values, count)) {
                        IslandDiagnostics.trace("cacheUpdateRejected", "session=$sessionId uid=$activeUid count=$count frame=${spectrum.sequence}")
                    }
                    subscribers.forEach { deliverLatest(it) }
                }
            } else {
                IslandDiagnostics.count("islandFramesIgnoredNotReady")
            }
        }, { available ->
            IslandDiagnostics.event("captureReady", "session=$sessionId available=$available uid=$activeUid")
            IslandDiagnostics.trace("captureReady", "session=$sessionId uid=$activeUid available=$available")
            ready = available
            if (available) reconcile("ready", preserveExitFrame = true)
            else { failedUid = activeUid; stopCapture("captureFailed", preserveExitFrame = false, release = true, origin = "capture.onReady") }
        }, diagnosticTag = "island").also { it.setBarCount(32) }
        app.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                IslandDiagnostics.trace("screenBroadcast", "action=${intent.action} interactive=${context.getSystemService(PowerManager::class.java)?.isInteractive}")
                if (intent.action == Intent.ACTION_SCREEN_OFF) stopCapture("screenOff", preserveExitFrame = false, origin = "screenReceiver")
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
        report("enabled=${configuration.islandEnabled} requested=${entry.requested} hostVisible=${entry.hostVisible} playing=${entry.playing} attached=${entry.container.isAttachedToWindow} shown=${entry.container.isShown} size=${entry.container.width}x${entry.container.height} wave=${entry.wave.visibility}")
        val app = context
        app != null && configuration.islandEnabled && entry.requested && entry.hostVisible && entry.playing && entry.uid !in pausedUids &&
            entry.container.isAttachedToWindow && entry.container.isShown && entry.container.windowVisibility == View.VISIBLE &&
            app.getSystemService(PowerManager::class.java)?.isInteractive == true && actuallyVisible(entry)
    } catch (error: Exception) { IslandDiagnostics.error("eligibilityError", error); false }

    private fun actuallyVisible(entry: Entry): Boolean {
        var node: View? = entry.container
        while (node != null) {
            if (node.alpha <= 0.01f || node.visibility != View.VISIBLE) return false
            node = node.parent as? View
        }
        return entry.container.getGlobalVisibleRect(entry.visibleBounds) && !entry.visibleBounds.isEmpty
    }

    private fun reconcile(reason: String = "visibilityChanged", preserveExitFrame: Boolean) {
        main.removeCallbacks(tick)
        IslandDiagnostics.event("entryCount", entries.size.toString())
        if (context == null) { stopCapture("notInitialized", preserveExitFrame = false, origin = "reconcile:$reason"); return }
        val visible = entries.values.filter { eligible(it) }
        val decision = "interactive=${context?.getSystemService(PowerManager::class.java)?.isInteractive} uid=$activeUid visible=${visible.map { System.identityHashCode(it) }.sorted()} entries=${entries.values.map { describe(it) }.sorted()}"
        if (lastDecision != decision) {
            lastDecision = decision
            IslandDiagnostics.trace("visibilityDecision", "session=$sessionId reason=$reason $decision")
        }
        IslandDiagnostics.event("subscribers", "session=$sessionId uid=$activeUid visible=${visible.size} ids=${visible.joinToString { System.identityHashCode(it).toString() }} reason=$reason")
        val nextUid = visible.firstOrNull { it.uid == activeUid }?.uid ?: visible.firstOrNull()?.uid
        if (nextUid == null) {
            stopCapture(reason, preserveExitFrame = preserveExitFrame, origin = "reconcile:$reason")
            failedUid = -1
            return
        }
        val reusing = activeUid == nextUid
        if (!reusing) {
            // A stopped session is already invalid. Do not clear unrelated exit views
            // just because a different visible view is starting a replacement session.
            if (activeUid >= 10000) stopCapture("uidChanged", preserveExitFrame = false, origin = "reconcile:$reason")
            if (failedUid == nextUid) return
            visible.filter { it.uid == nextUid }.forEach { entry ->
                entry.wave.clear("newSession", requestDraw = true)
            }
            activeUid = nextUid
            sessionId++
            spectrum.begin(nextUid, sessionId)
            ready = false
            captureStartedAt = SystemClock.uptimeMillis()
            awaitingFirstFrame = true
            IslandDiagnostics.trace("captureStart", "session=$sessionId uid=$nextUid reason=$reason views=${visible.map { System.identityHashCode(it) }}")
            IslandDiagnostics.event("captureRequest", "session=$sessionId uid=$nextUid reason=$reason")
            capture?.start(nextUid)
        }
        visible.filter { it.uid == activeUid }.forEach { entry ->
            if (entry.subscriptionSession != sessionId) {
                entry.subscriptionSession = sessionId
                IslandDiagnostics.trace("subscriberJoined", "session=$sessionId reused=$reusing ${describe(entry)}")
                IslandDiagnostics.event("subscriber:${System.identityHashCode(entry)}", "session=$sessionId uid=$activeUid reused=$reusing")
            }
            // Only eligible participants may leave the frozen state. Hidden exit views
            // must not resume merely because another view has started the same UID.
            prepareEntry(entry, "activeSubscriber")
            deliverLatest(entry)
        }
    }

    private fun prepareEntry(entry: Entry, origin: String) {
        if (entry.wave.frozenForExit) {
            IslandDiagnostics.trace("exitFrameInvalidated", "origin=$origin session=$sessionId ${describe(entry)}")
            entry.wave.clear("reentry:$origin")
        }
    }

    private fun deliverLatest(entry: Entry) {
        show(entry)
        syncCachedFrame(entry, requestDraw = true, origin = "delivery")
    }

    /** Data-only handoff: safe during pre-draw; never starts capture or changes layout. */
    private fun syncCachedFrame(entry: Entry, requestDraw: Boolean, origin: String) {
        if (!configuration.islandEnabled || !ready || activeUid < 10000 || entry.uid != activeUid ||
            !entry.requested || !entry.playing || !entry.hostVisible || entry.uid in pausedUids ||
            failedUid == entry.uid || entry.wave.frozenForExit) return
        if (entry.wave.hasSamples && entry.deliveredSession == sessionId && entry.deliveredFrame == spectrum.sequence) return
        val count = spectrum.copyLatest(activeUid, sessionId, latest)
        if (count == 0) {
            if (!entry.waitingForCache) IslandDiagnostics.trace("cacheMiss", "session=$sessionId cacheFrame=${spectrum.sequence} ${describe(entry)}")
            entry.waitingForCache = true
            return
        }
        if (entry.waitingForCache || !entry.wave.hasSamples || entry.deliveredSession != sessionId) {
            IslandDiagnostics.trace("cacheDelivered", "origin=$origin requestDraw=$requestDraw session=$sessionId frame=${spectrum.sequence} count=$count ${describe(entry)}")
        }
        entry.waitingForCache = false
        entry.wave.applyLevels(latest, count, requestDraw)
        entry.deliveredSession = sessionId
        entry.deliveredFrame = spectrum.sequence
    }

    private fun schedule() { main.removeCallbacks(tick); main.post(tick) }

    private fun show(entry: Entry) {
        IslandDiagnostics.event("renderer", "visible uid=${entry.uid}")
        for (i in 0 until entry.container.childCount) {
            val child = entry.container.getChildAt(i)
            if (child !== entry.wave && child.visibility == View.VISIBLE) {
                IslandDiagnostics.trace("nativeChildHidden", "session=$sessionId entry=${System.identityHashCode(entry)} child=${System.identityHashCode(child)} type=${child.javaClass.name}")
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

    private fun stopCapture(reason: String, preserveExitFrame: Boolean, release: Boolean = false, origin: String) {
        ready = false
        awaitingFirstFrame = false
        if (activeUid >= 10000) {
            IslandDiagnostics.trace("captureStop", "session=$sessionId uid=$activeUid reason=$reason origin=$origin release=$release preserveExitFrame=$preserveExitFrame entries=${entries.values.map { describe(it) }.sorted()} media=${SystemMediaSessions.diagnosticPlaybackStates()}")
            IslandDiagnostics.event("captureStopped", "session=$sessionId uid=$activeUid reason=$reason")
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
            if (preserve) entry.wave.freezeForExit("stop:$reason origin=$origin")
            else entry.wave.clear("stop:$reason origin=$origin release=$release")
            entry.deliveredSession = -1L
            entry.deliveredFrame = -1L
            entry.subscriptionSession = -1L
            entry.waitingForCache = false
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

    private fun remove(holder: Any, reason: String = "holderDetachOrBindError") {
        val entry = entries[holder] ?: return
        IslandDiagnostics.trace("subscriberRemoved", "session=$sessionId reason=$reason ${describe(entry)}")
        entry.hidden.forEach { (view, visibility) -> view.visibility = visibility }
        entries.remove(holder)
        entry.wave.prepareFrame = null
        entry.wave.clear("removed:$reason")
        entry.wave.frameCleared = null
        entry.wave.diagnosticContext = null
        entry.container.removeView(entry.wave)
        reconcile("detached", preserveExitFrame = true)
    }

    private fun describe(entry: Entry): String = runCatching {
        val view = entry.container
        "id=${System.identityHashCode(entry)} holder=${System.identityHashCode(entry.holder)} uid=${entry.uid} pkg=${entry.sourcePackage} playing=${entry.playing} requested=${entry.requested} host=${entry.hostVisible} attached=${view.isAttachedToWindow} shown=${view.isShown} window=${view.windowVisibility} rect=${actuallyVisible(entry)} size=${view.width}x${view.height} alpha=${view.alpha} wave=${entry.wave.diagnosticSnapshot(timing = false)} pausedUid=${entry.uid in pausedUids}"
    }.getOrElse { "id=${System.identityHashCode(entry)} snapshotError=${it.javaClass.simpleName}" }

    private class Entry(val holder: Any, val container: FrameLayout, val wave: IslandWaveView) {
        val visibleBounds = Rect()
        var waitingForCache = false
        var lastReason = ""
        var uid = -1
        var sourcePackage = ""
        var subscriptionSession = -1L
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

/** Static waiting dots, then five sampled rounded bars drawn on the next display frame. */
internal class IslandWaveView(context: Context) : View(context) {
    var lifecycleChanged: (() -> Unit)? = null
    // Invoked synchronously during pre-draw. The callback must only copy existing data.
    var prepareFrame: (() -> Unit)? = null
    var frameCleared: (() -> Unit)? = null
    var frozenForExit = false
        private set
    var diagnosticContext: (() -> String)? = null
    private var receivedFrames = 0L
    private var lastLevelAt = 0L
    private var lastDrawAt = 0L
    private var lastDrawMode: String? = null
    private var lastClearReason: String? = null
    private var lastChildren: Int? = null
    private var drawAfterVisibility = true
    private var summaryAt = 0L
    private var draws = 0
    private var maxDrawGap = 0L
    private var maxLevelGap = 0L
    private var minLevel = 1f
    private var maxLevel = 0f
    private fun diagnostic(name: String, details: String) {
        IslandDiagnostics.trace(name, "view=${System.identityHashCode(this)} ${diagnosticContext?.invoke().orEmpty()} $details")
    }
    fun diagnosticSnapshot(timing: Boolean = true): String {
        val clock = if (timing) " frames=$receivedFrames ageMs=${if (lastLevelAt == 0L) -1L else SystemClock.uptimeMillis() - lastLevelAt}" else ""
        return "${System.identityHashCode(this)}(data=$hasData frozen=$frozenForExit visibility=$visibility attached=$isAttachedToWindow size=${width}x$height$clock)"
    }
    private fun geometry(): String {
        val rect = Rect()
        val visible = getGlobalVisibleRect(rect)
        val ancestors = ArrayList<String>()
        var node: View? = this
        while (node != null && ancestors.size < 16) {
            val current = node
            ancestors += "${current.javaClass.simpleName}#${System.identityHashCode(current)}(v=${current.visibility},a=${current.alpha},size=${current.width}x${current.height},xy=${current.x}/${current.y},clip=${current.clipBounds})"
            node = current.parent as? View
        }
        return "shown=$isShown window=$windowVisibility rect=$visible/$rect chain=$ancestors"
    }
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
        val group = parent as? ViewGroup
        if (group != null) {
            var fingerprint = group.childCount
            for (i in 0 until group.childCount) {
                val child = group.getChildAt(i)
                fingerprint = 31 * fingerprint + System.identityHashCode(child)
                fingerprint = 31 * fingerprint + child.visibility
                fingerprint = 31 * fingerprint + if (child.alpha <= 0.01f) 0 else 1
            }
            if (lastChildren != fingerprint) {
                lastChildren = fingerprint
                val children = (0 until group.childCount).joinToString { i ->
                    val child = group.getChildAt(i)
                    "${child.javaClass.simpleName}#${System.identityHashCode(child)}(v=${child.visibility},alpha=${child.alpha},size=${child.width}x${child.height})"
                }
                diagnostic("waveSiblingState", "children=[$children]")
            }
        }
        // Prepare for this traversal, not a Handler task after the first draw.
        // This check is deliberately independent of the visibility transition.
        if (visible && (!hasData || frozenForExit)) prepareFrame?.invoke()
        if (!visible && frozenForExit) clear("exitFinished", requestDraw = false)
        if (lastVisible != visible) {
            if (visible) drawAfterVisibility = true
            lastVisible = visible
            diagnostic("wavePreDrawVisibility", "visible=$visible ${geometry()}")
            lifecycleChanged?.invoke()
        }
        true
    }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val target = FloatArray(5)
    private val shown = FloatArray(5)
    private var top = Color.WHITE
    private var bottom = Color.WHITE
    private var hasData = false
    val hasSamples: Boolean get() = hasData
    private var statsStart = 0L
    private var statsFrames = 0
    private val minima = FloatArray(5) { 1f }
    private val maxima = FloatArray(5)
    private val sums = DoubleArray(5)
    private val clipped = IntArray(5)

    fun palette(a: Int, b: Int) { top = (a and 0x00FFFFFF) or 0x99000000.toInt(); bottom = (b and 0x00FFFFFF) or 0x99000000.toInt(); if (width > 0) shader(); invalidate() }
    private fun shader() { paint.shader = LinearGradient(0f, 0f, 0f, height.toFloat().coerceAtLeast(1f), top, bottom, Shader.TileMode.CLAMP) }
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        shader()
        diagnostic("waveSize", "old=${oldw}x$oldh new=${w}x$h")
        lifecycleChanged?.invoke()
    }
    fun applyLevels(values: FloatArray, count: Int, requestDraw: Boolean) {
        val now = SystemClock.uptimeMillis()
        if (lastLevelAt != 0L) maxLevelGap = maxOf(maxLevelGap, now - lastLevelAt)
        if (!hasData) diagnostic("waveFirstData", "count=$count gapMs=${if (lastLevelAt == 0L) -1L else now - lastLevelAt} ${geometry()}")
        lastLevelAt = now
        receivedFrames++
        IslandBands.map(values, count, target)
        for (level in target) { minLevel = minOf(minLevel, level); maxLevel = maxOf(maxLevel, level) }
        target.copyInto(shown)
        hasData = true
        frozenForExit = false
        recordRange()
        if (requestDraw && visibility == VISIBLE) postInvalidateOnAnimation()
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
    fun freezeForExit(reason: String) {
        if (!hasData || frozenForExit) return
        frozenForExit = true
        diagnostic("waveFreezeExit", "reason=$reason ${diagnosticSnapshot()}")
    }
    fun clear(reason: String, requestDraw: Boolean = true) {
        if (hasData || lastClearReason != reason) diagnostic("waveClear", "reason=$reason hadData=$hasData frames=$receivedFrames ${geometry()}")
        lastClearReason = reason
        hasData = false
        frozenForExit = false
        target.fill(0f); shown.fill(0f); resetRange()
        frameCleared?.invoke()
        if (requestDraw) invalidate()
    }
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        lastVisible = null
        drawAfterVisibility = true
        diagnostic("waveAttached", geometry())
        observedTree = viewTreeObserver.also { it.addOnPreDrawListener(visibilityObserver) }
        lifecycleChanged?.invoke()
    }
    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        diagnostic("waveVisibility", "changed=${System.identityHashCode(changedView)} value=$visibility")
        if (frozenForExit && (visibility != VISIBLE || !isShown)) clear("exitFinished:visibility")
        lifecycleChanged?.invoke()
    }
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        diagnostic("waveWindowVisibility", "value=$visibility")
        if (frozenForExit && visibility != VISIBLE) clear("exitFinished:window")
        lifecycleChanged?.invoke()
    }
    override fun onDetachedFromWindow() {
        observedTree?.takeIf { it.isAlive }?.removeOnPreDrawListener(visibilityObserver)
        observedTree = null
        diagnostic("waveDetached", geometry())
        clear("viewDetached")
        super.onDetachedFromWindow()
        lifecycleChanged?.invoke()
    }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val now = SystemClock.uptimeMillis()
        val peak = shown.maxOrNull() ?: 0f
        val mode = when {
            !hasData -> "waitingDots"
            peak <= 0.0001f -> "sampledZero"
            peak <= 0.05f -> "sampledLow"
            height * (0.14f + 0.72f * peak) <= width / 12f * 1.25f -> "sampledNearDots"
            else -> "spectrum"
        }
        if (lastDrawMode != mode || drawAfterVisibility) {
            diagnostic("waveDrawMode", "previous=$lastDrawMode mode=$mode afterVisible=$drawAfterVisibility levels=${shown.contentToString()} ${diagnosticSnapshot()} ${geometry()}")
            lastDrawMode = mode
            drawAfterVisibility = false
        }
        if (lastDrawAt != 0L) maxDrawGap = maxOf(maxDrawGap, now - lastDrawAt)
        lastDrawAt = now
        draws++
        if (summaryAt == 0L) summaryAt = now
        if (now - summaryAt >= 5000L) {
            diagnostic("waveDrawSummary", "mode=$mode draws=$draws frames=$receivedFrames maxDrawGapMs=$maxDrawGap maxLevelGapMs=$maxLevelGap min=$minLevel max=$maxLevel ${diagnosticSnapshot()}")
            summaryAt = now; draws = 0; maxDrawGap = 0L; maxLevelGap = 0L; minLevel = 1f; maxLevel = 0f
        }
        val barWidth = width / 12f
        val step = width / 5f
        for (i in 0..4) {
            val barHeight = if (hasData) height * (0.14f + 0.72f * shown[i].coerceIn(0f, 1f)) else barWidth
            val x = step * (i + 0.5f)
            canvas.drawRoundRect(x - barWidth / 2, (height - barHeight) / 2, x + barWidth / 2, (height + barHeight) / 2, barWidth / 2, barWidth / 2, paint)
        }
    }
}
