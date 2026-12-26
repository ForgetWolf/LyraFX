package com.forgetwolf.lyrafx.visualizer.hook

import android.app.Application
import com.forgetwolf.lyrafx.visualizer.config.LyraFXKeys
import com.forgetwolf.lyrafx.visualizer.hook.engine.AudioPolicyPrivilegeHooker
import com.forgetwolf.lyrafx.visualizer.hook.engine.BaseHook
import com.forgetwolf.lyrafx.visualizer.hook.engine.HookLog
import com.forgetwolf.lyrafx.visualizer.hook.visualizer.IslandVisualizer
import com.forgetwolf.lyrafx.visualizer.hook.visualizer.PanelVisualizer
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface

class ModuleEntry : XposedModule() {
    private var mainSystemUi = false
    private var initialized = false
    private var appReady = false
    private var lifecycle: AutoCloseable? = null
    private var reader: LyraFXConfigReader? = null

    override fun onModuleLoaded(param: XposedModuleInterface.ModuleLoadedParam) {
        HookLog.initialize(this)
        mainSystemUi = param.processName == "com.android.systemui"
    }

    override fun onSystemServerStarting(param: XposedModuleInterface.SystemServerStartingParam) {
        if (HyperOsProfile.compatibility().supported) {
            AudioPolicyPrivilegeHooker.install(this, param.classLoader, systemServer = true)
        }
    }

    override fun onPackageLoaded(param: XposedModuleInterface.PackageLoadedParam) {
        if (initialized || !mainSystemUi || param.packageName != "com.android.systemui") return
        initialized = true
        val compatibility = HyperOsProfile.compatibility()
        val version = compatibility.hyperOs
        if (!compatibility.supported) {
            HookLog.warning("LyraFX", "Unsupported SystemUI profile; preserving host behavior")
            return
        }
        val loader = param.defaultClassLoader
        HookLog.info("LyraFX", "Selected $compatibility adapter; runtime contract validation follows")
        AudioPolicyPrivilegeHooker.install(this, loader, systemServer = false)
        if (compatibility.lineageLegacy) PanelVisualizer.installLineage(this, loader)
        else PanelVisualizer.install(this, loader, version)
        if (compatibility.supportsIsland) IslandVisualizer.install(this, loader)
        val engine = BaseHook(this, "LyraFXLifecycle")
        lifecycle = engine.transaction("application") {
            val appClass = loader.loadClass(param.applicationInfo.className ?: "android.app.Application")
            val create = appClass.getMethod("onCreate")
            after(create, "created") { chain, _ ->
                val application = chain.thisObject as? Application ?: return@after
                if (appReady || application.packageName != "com.android.systemui") return@after
                appReady = true
                reader = LyraFXConfigReader(getRemotePreferences(LyraFXKeys.GROUP)) { config ->
                    PanelVisualizer.setConfiguration(config)
                    if (compatibility.supportsIsland) IslandVisualizer.setConfiguration(config)
                }
                    .also { it.start() }
                SystemMediaSessions.start(application)
                if (compatibility.supportsIsland) IslandVisualizer.activate(application)
                PanelVisualizer.activate()
            }
        }
    }
}
