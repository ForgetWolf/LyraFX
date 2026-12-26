package com.forgetwolf.lyrafx.visualizer.hook

import android.app.Application
import com.forgetwolf.lyrafx.visualizer.hook.engine.StartupTrace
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
        StartupTrace.initialize(this)
        StartupTrace.event("module.loaded", "entry=${StartupTrace.identity(this)} reportedProcess=${param.processName} " +
            "actualProcess=${Application.getProcessName()} systemServer=${param.isSystemServer} " + StartupTrace.applicationSnapshot())
        HookLog.initialize(this)
        mainSystemUi = param.processName == "com.android.systemui"
        StartupTrace.event("module.process-gate", "mainSystemUi=$mainSystemUi")
    }

    override fun onSystemServerStarting(param: XposedModuleInterface.SystemServerStartingParam) {
        val profile = HyperOsProfile.compatibility()
        StartupTrace.event("system.starting", "profile=$profile loader=${StartupTrace.identity(param.classLoader)}")
        if (profile.supported) {
            AudioPolicyPrivilegeHooker.install(this, param.classLoader, systemServer = true)
            StartupTrace.event("system.policy-install-returned")
        }
    }

    override fun onPackageLoaded(param: XposedModuleInterface.PackageLoadedParam) {
        StartupTrace.event("package.loaded", "package=${param.packageName} mainSystemUi=$mainSystemUi initialized=$initialized " +
            "loader=${StartupTrace.identity(param.defaultClassLoader)} " + StartupTrace.applicationSnapshot())
        if (initialized || !mainSystemUi || param.packageName != "com.android.systemui") {
            StartupTrace.event("package.skipped", "duplicate=$initialized wrongProcess=${!mainSystemUi} wrongPackage=${param.packageName != "com.android.systemui"}")
            return
        }
        initialized = true
        val compatibility = HyperOsProfile.compatibility()
        val version = compatibility.hyperOs
        StartupTrace.event("package.profile", "profile=$compatibility")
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
        StartupTrace.event("package.adapters-returned", StartupTrace.applicationSnapshot())
        val engine = BaseHook(this, "LyraFXLifecycle")
        lifecycle = engine.transaction("application") {
            val appClass = loader.loadClass(param.applicationInfo.className ?: "android.app.Application")
            val create = appClass.getMethod("onCreate")
            StartupTrace.event("application.hook-install", "target=$create " + StartupTrace.applicationSnapshot())
            after(create, "created") { chain, _ ->
                val application = chain.thisObject as? Application ?: return@after
                StartupTrace.event("application.onCreate-after", "class=${application.javaClass.name} package=${application.packageName} appReady=$appReady")
                if (appReady || application.packageName != "com.android.systemui") return@after
                appReady = true
                reader = LyraFXConfigReader(getRemotePreferences(LyraFXKeys.GROUP)) { config ->
                    StartupTrace.event("configuration.delivered", "enabled=${config.enabled} island=${config.islandEnabled} backend=${config.backend} layer=${config.layer}")
                    PanelVisualizer.setConfiguration(config)
                    if (compatibility.supportsIsland) IslandVisualizer.setConfiguration(config)
                }
                    .also { it.start() }
                StartupTrace.event("configuration.reader-start-requested")
                SystemMediaSessions.start(application)
                StartupTrace.event("media.registry-start-returned")
                if (compatibility.supportsIsland) IslandVisualizer.activate(application)
                PanelVisualizer.activate()
                StartupTrace.event("application.activation-complete")
            }
        }
        StartupTrace.event("application.hook-result", "installed=${lifecycle != null}")
    }

    override fun onPackageReady(param: XposedModuleInterface.PackageReadyParam) {
        StartupTrace.event("package.ready-observe-only", "package=${param.packageName} mainSystemUi=$mainSystemUi " +
            "initialized=$initialized appReady=$appReady loader=${StartupTrace.identity(param.classLoader)} " + StartupTrace.applicationSnapshot())
    }
}
