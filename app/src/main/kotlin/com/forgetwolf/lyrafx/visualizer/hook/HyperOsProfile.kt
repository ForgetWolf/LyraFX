package com.forgetwolf.lyrafx.visualizer.hook

import com.forgetwolf.lyrafx.visualizer.config.HyperOsVersion
import java.lang.reflect.Method

internal object HyperOsProfile {
    fun detect(): HyperOsVersion = try {
        val getter = Class.forName("android.os.SystemProperties").getMethod("get", String::class.java)
        val values = listOf("ro.mi.os.version.name", "ro.mi.os.version.incremental", "ro.build.version.incremental")
            .map { getter.invoke(null, it) as? String ?: "" }
        HyperOsVersion.detect(*values.toTypedArray())
    } catch (_: Exception) { HyperOsVersion.UNSUPPORTED }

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
