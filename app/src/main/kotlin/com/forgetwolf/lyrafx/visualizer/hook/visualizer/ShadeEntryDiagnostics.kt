package com.forgetwolf.lyrafx.visualizer.hook.visualizer

import android.os.Looper
import com.forgetwolf.lyrafx.visualizer.hook.engine.BaseHook
import io.github.libxposed.api.XposedModule

/** H4 entry observers only: no sampling request, host mutation or scheduled work. */
internal object ShadeEntryDiagnostics {
    private var handle: AutoCloseable? = null

    fun install(module: XposedModule, loader: ClassLoader) {
        if (handle != null) return
        val hook = BaseHook(module, "LyraFXShadeEntryDiag")
        handle = hook.transaction("shade-entry-diagnostics") {
            val type = loader.loadClass("com.android.systemui.shade.NotificationPanelExpandController")
            before(type.getDeclaredMethod("show", Boolean::class.javaPrimitiveType!!), "show-request") { chain ->
                if (Looper.myLooper() == Looper.getMainLooper()) chain.thisObject?.let {
                    PanelVisualizer.observeShadeEntry(it, "show-request", "animate=${chain.args[0]}")
                }
            }
            after(type.getDeclaredMethod("setVisible\$2", Boolean::class.javaPrimitiveType!!), "visible-set") { chain, _ ->
                if (Looper.myLooper() == Looper.getMainLooper()) chain.thisObject?.let {
                    PanelVisualizer.observeShadeEntry(it, "visible-set")
                }
            }
            after(type.getDeclaredMethod("setExpandHeight", Float::class.javaPrimitiveType!!), "height-set") { chain, _ ->
                if (Looper.myLooper() == Looper.getMainLooper()) chain.thisObject?.let {
                    PanelVisualizer.observeShadeEntry(it, "height-set")
                }
            }
        }
        PanelTiming.event("shade.entry.diagnostics-installed", "success=${handle != null}")
    }
}
