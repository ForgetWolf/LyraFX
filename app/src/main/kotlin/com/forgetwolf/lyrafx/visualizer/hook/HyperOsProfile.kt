package com.forgetwolf.lyrafx.visualizer.hook

import com.forgetwolf.lyrafx.visualizer.config.HyperOsVersion
import java.lang.reflect.Method

internal object HyperOsProfile {
    fun compatibility(): com.forgetwolf.lyrafx.visualizer.config.SystemCompatibility {
        fun property(key: String): String = try {
            Class.forName("android.os.SystemProperties").getMethod("get", String::class.java)
                .invoke(null, key) as? String ?: ""
        } catch (_: Exception) { "" }
        return com.forgetwolf.lyrafx.visualizer.config.SystemCompatibility.detect(
            android.os.Build.VERSION.SDK_INT, property("ro.lineage.version"),
            property("ro.mi.os.version.name"), property("ro.mi.os.version.incremental"),
            property("ro.build.version.incremental"))
    }

    fun aodMethod(loader: ClassLoader, version: HyperOsVersion): Method {
        val bool = Boolean::class.javaPrimitiveType!!
        return when (version) {
            HyperOsVersion.HYPER3 -> loader.loadClass("com.android.keyguard.clock.animation.AnimationHelper")
                .getDeclaredMethod("doAnimationToAod", bool, bool, bool)
            HyperOsVersion.HYPER4 -> loader.loadClass("com.android.keyguard.clock.KeyguardClockContainer")
                .getDeclaredMethod("doAnimationToAod", bool, bool, bool,
                    loader.loadClass("com.android.keyguard.clock.animation.AnimationTracker"))
            else -> error("Unsupported HyperOS release")
        }.also { check(it.returnType == Void.TYPE) }
    }
}
