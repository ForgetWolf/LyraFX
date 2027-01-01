package com.forgetwolf.lyrafx.visualizer.hook.visualizer

import android.os.Looper
import com.forgetwolf.lyrafx.visualizer.hook.engine.BaseHook
import com.forgetwolf.lyrafx.visualizer.hook.engine.HostAccess
import io.github.libxposed.api.XposedModule

/** Observe accepted H4 back animations; never alter a host argument, result or animation. */
internal object BouncerExitHook {
    private val access = HostAccess()
    private var handle: AutoCloseable? = null

    fun install(module: XposedModule, loader: ClassLoader) {
        if (handle != null) return
        val hook = BaseHook(module, "LyraFXBouncerExit")
        handle = hook.transaction("bouncer-exit") {
            val manager = loader.loadClass("com.android.systemui.statusbar.phone.StatusBarKeyguardViewManager")
            val interactor = loader.loadClass("com.android.systemui.bouncer.domain.interactor.PrimaryBouncerInteractor")
            val hideRequest = manager.getDeclaredMethod("hideBouncer", Boolean::class.javaPrimitiveType!!)
            fun token(source: Any): Any? = access.callNullable(
                access.field(access.field(source, "repository"), "primaryBouncerStartingBackAnimation"), "getValue")
            // Capture the token on both sides of this exact request. A leftover token from
            // an earlier animation must not grant visibility after a new show() request.
            intercept(hideRequest, "accepted-back-animation") { chain ->
                val owner = chain.thisObject
                var source: Any? = null
                var previous: Any? = null
                var observed = false
                if (owner != null && Looper.myLooper() == Looper.getMainLooper()) {
                    try {
                        source = access.field(owner, "mPrimaryBouncerInteractor")
                        previous = token(source)
                        observed = access.field(owner, "mKeyguardStateController") ===
                            access.field(source, "keyguardStateController")
                    } catch (error: Exception) { hook.failure("request.before", error) }
                      catch (error: LinkageError) { hook.failure("request.before-link", error) }
                }
                val result = chain.proceed()
                val observedSource = source
                if (observed && observedSource != null) {
                    try {
                        PanelVisualizer.onBouncerExitAccepted(
                            access.field(observedSource, "keyguardStateController"), observedSource, previous, token(observedSource))
                    } catch (error: Exception) { hook.failure("request.after", error) }
                      catch (error: LinkageError) { hook.failure("request.after-link", error) }
                }
                result
            }
            before(interactor.getDeclaredMethod("show", String::class.java), "show-revokes-exit") { chain ->
                if (Looper.myLooper() == Looper.getMainLooper()) chain.thisObject?.let {
                    PanelVisualizer.onBouncerExitRevoked(access.field(it, "keyguardStateController"))
                }
            }
            after(interactor.getDeclaredMethod("hide"), "hide-completed") { chain, _ ->
                if (Looper.myLooper() == Looper.getMainLooper()) chain.thisObject?.let {
                    PanelVisualizer.onBouncerExitRevoked(access.field(it, "keyguardStateController"))
                }
            }
        }
    }
}

/** Session-local identity token, valid only while the same host animation is active. */
internal class BouncerExitState {
    var source: Any? = null
        private set
    private var token: Any? = null

    fun accept(source: Any, previous: Any?, current: Any?): Boolean {
        if (current == null || current === previous) return false
        this.source = source
        token = current
        return true
    }

    fun isActive(source: Any, current: Any?): Boolean =
        this.source === source && token != null && token === current

    fun clear() {
        source = null
        token = null
    }
}
