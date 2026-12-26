package com.forgetwolf.lyrafx.visualizer.hook.visualizer

import android.content.Context
import android.os.PowerManager
import android.view.Display
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import com.forgetwolf.lyrafx.visualizer.hook.engine.HostAccess
import com.forgetwolf.lyrafx.visualizer.hook.engine.HookLog

/** The inspected Lineage 22.2 legacy shade. No timers or reflection-based listener-list mutation. */
internal class LineagePanelHost(private val owner: Any, private val panel: FrameLayout) : AutoCloseable {
    private val access = HostAccess()
    val window = panel.parent as? FrameLayout ?: error("Legacy shade root is not a FrameLayout")
    private val status = access.field(owner, "mStatusBarStateController")
    private val keyguard = access.field(owner, "mKeyguardStateController")
    private val qs = access.field(owner, "mQsController")
    private val power = panel.context.getSystemService(Context.POWER_SERVICE) as PowerManager
    private var observer: ViewTreeObserver? = null
    private var last: VisualizerGate? = null
    private var changed: ((VisualizerGate) -> Unit)? = null
    private var failed = false
    private val preDraw = ViewTreeObserver.OnPreDrawListener {
        try {
            val next = gate(true, true)
            if (next != last) {
                last = next
                changed?.invoke(next)
            }
        } catch (error: Exception) {
            if (!failed) {
                failed = true
                HookLog.error("AudioVisualizer", "Lineage state contract lost; stopping capture", error)
                changed?.invoke(unavailable())
            }
        } catch (error: LinkageError) {
            if (!failed) {
                failed = true
                HookLog.error("AudioVisualizer", "Lineage state linkage lost; stopping capture", error)
                changed?.invoke(unavailable())
            }
        }
        true
    }

    init {
        val id = window.resources.getIdentifier("legacy_window_root", "id", "com.android.systemui")
        require(id != 0 && window.id == id &&
            window.javaClass.name == "com.android.systemui.shade.NotificationShadeWindowView") {
            "Unsupported scene/container contract"
        }
        gate(true, true) // Validate every required field/method before adding a view or observer.
    }

    fun observe(callback: (VisualizerGate) -> Unit) {
        changed = callback
        observer = window.viewTreeObserver.also { it.addOnPreDrawListener(preDraw) }
    }

    fun gate(enabled: Boolean, playing: Boolean): VisualizerGate {
        if (failed) return unavailable()
        val state = (access.call(status, "getState") as Number).toInt()
        fun bool(source: Any, name: String) = access.field(source, name) as Boolean
        return VisualizerGate(
            enabled = enabled,
            attached = window.isAttachedToWindow && window.isShown,
            awake = power.isInteractive && window.display?.state == Display.STATE_ON,
            dozing = bool(owner, "mDozing") || access.call(status, "isDozing") as Boolean,
            keyguard = bool(keyguard, "mShowing") && state == 1,
            blocked = bool(keyguard, "mOccluded") || bool(keyguard, "mKeyguardGoingAway") ||
                bool(keyguard, "mKeyguardFadingAway"),
            notificationVisible = (access.field(owner, "mExpandedFraction") as Float) > 0f,
            controlCenterVisible = access.call(qs, "getExpanded") as Boolean,
            bouncer = bool(owner, "mBouncerShowing"),
            playing = playing,
        )
    }

    private fun unavailable() = VisualizerGate(false, false, false, true, false, true, false, false, false)

    override fun close() {
        observer?.takeIf { it.isAlive }?.removeOnPreDrawListener(preDraw)
            ?: window.viewTreeObserver.takeIf { it.isAlive }?.removeOnPreDrawListener(preDraw)
        observer = null
        changed = null
    }
}
