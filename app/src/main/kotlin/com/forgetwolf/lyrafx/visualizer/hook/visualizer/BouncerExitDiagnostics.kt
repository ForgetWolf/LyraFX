package com.forgetwolf.lyrafx.visualizer.hook.visualizer

import com.forgetwolf.lyrafx.visualizer.hook.engine.BaseHook
import com.forgetwolf.lyrafx.visualizer.hook.engine.HostAccess
import io.github.libxposed.api.XposedModule
import java.util.WeakHashMap

/** H4-only observers. Never invoke a host action or replace its arguments/return value. */
internal object BouncerExitDiagnostics {
    private val access = HostAccess()
    private var handle: AutoCloseable? = null
    private val expansionEdges = WeakHashMap<Any, Int>()

    fun install(module: XposedModule, loader: ClassLoader) {
        if (handle != null) return
        val hook = BaseHook(module, "LyraFXBouncerDiag")
        handle = hook.transaction("bouncer-exit-diagnostics") {
            val manager = loader.loadClass("com.android.systemui.statusbar.phone.StatusBarKeyguardViewManager")
            val interactor = loader.loadClass("com.android.systemui.bouncer.domain.interactor.PrimaryBouncerInteractor")
            fun snapshot(stage: String, owner: Any, isManager: Boolean, extra: String = "") {
                try {
                    val source = if (isManager) access.field(owner, "mPrimaryBouncerInteractor") else owner
                    val keyguard = access.field(source, "keyguardStateController")
                    val repository = access.field(source, "repository")
                    fun state(name: String) = access.callNullable(access.field(repository, name), "getValue")
                    val token = state("primaryBouncerStartingBackAnimation")
                    val sameManager = !isManager || access.field(owner, "mKeyguardStateController") === keyguard
                    PanelTiming.event(stage, "owner=${PanelTiming.id(owner)} interactor=${PanelTiming.id(source)} " +
                        "keyguard=${PanelTiming.id(keyguard)} repository=${PanelTiming.id(repository)} " +
                        "sameManager=$sameManager panelOwner=${PanelVisualizer.matchesDiagnosticKeyguard(keyguard)} " +
                        "token=${token?.let { PanelTiming.id(it) } ?: "null"} " +
                        "showing=${access.field(keyguard, "mPrimaryBouncerShowing")} " +
                        "expansion=${state("panelExpansionAmount")} showingSoon=${state("primaryBouncerShowingSoon")} " +
                        "startingToHide=${state("primaryBouncerStartingToHide")} $extra")
                } catch (error: Exception) { hook.failure("snapshot.$stage", error) }
                  catch (error: LinkageError) { hook.failure("snapshot.$stage", error) }
            }
            val hideBouncer = manager.getDeclaredMethod("hideBouncer", Boolean::class.javaPrimitiveType!!)
            val back = manager.getDeclaredMethod("onBackPressed")
            val show = interactor.getDeclaredMethod("show", String::class.java)
            val hide = interactor.getDeclaredMethod("hide")
            for ((method, stage, isManager) in listOf(
                Triple(hideBouncer, "bouncer.hide-request", true),
                Triple(back, "bouncer.back-request", true),
                Triple(show, "bouncer.show-request", false),
                Triple(hide, "bouncer.hide-final", false),
            )) {
                before(method, "$stage.before") { chain ->
                    chain.thisObject?.let { snapshot("$stage.before", it, isManager) }
                }
                after(method, "$stage.after") { chain, result ->
                    chain.thisObject?.let { snapshot("$stage.after", it, isManager,
                        if (method == show) "accepted=$result" else "") }
                }
            }
            val expansion = interactor.getDeclaredMethod("setPanelExpansion", Float::class.javaPrimitiveType!!)
            after(expansion, "expansion-edge") { chain, _ ->
                val owner = chain.thisObject ?: return@after
                val value = chain.args[0] as Float
                val edge = when (value) { 0f -> 0; 1f -> 1; else -> 2 }
                val changed = synchronized(expansionEdges) { expansionEdges.put(owner, edge) != edge }
                if (changed) snapshot("bouncer.expansion-edge", owner, false, "value=$value")
            }
        }
        PanelTiming.event("bouncer.diagnostics-installed", "success=${handle != null}")
    }
}
