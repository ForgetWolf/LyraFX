package com.forgetwolf.lyrafx.visualizer.hook.engine

import android.app.Application
import android.os.Process
import android.os.SystemClock
import android.util.Log
import io.github.libxposed.api.XposedModule
import java.util.concurrent.atomic.AtomicInteger

/** Temporary startup diagnostics. No polling, media metadata, PCM or per-frame logging. */
internal object StartupTrace {
    private const val TAG = "LyraFXStartup"
    private val sequence = AtomicInteger()
    @Volatile private var module: XposedModule? = null

    fun initialize(target: XposedModule) { module = target }

    fun event(stage: String, detail: String = "") {
        val number = sequence.incrementAndGet()
        if (number > 200) return
        val message = "startup-v1 #$number t=${SystemClock.uptimeMillis()} pid=${Process.myPid()} " +
            "tid=${Process.myTid()} $stage $detail"
        Log.i(TAG, message)
        try { module?.log(Log.INFO, TAG, message) }
        catch (error: Exception) { Log.w(TAG, "Framework log delivery failed: ${error.javaClass.simpleName}") }
        catch (error: LinkageError) { Log.w(TAG, "Framework log linkage failed: ${error.javaClass.simpleName}") }
    }

    fun applicationSnapshot(): String = try {
        val app = Class.forName("android.app.ActivityThread").getMethod("currentApplication")
            .invoke(null) as? Application
        "currentApplication=${app?.javaClass?.name ?: "null"}"
    } catch (error: Exception) { "currentApplication=unavailable:${error.javaClass.simpleName}" }
      catch (error: LinkageError) { "currentApplication=unavailable:${error.javaClass.simpleName}" }

    fun identity(value: Any?): String = if (value == null) "null" else
        "${value.javaClass.name}@${Integer.toHexString(System.identityHashCode(value))}"
}
