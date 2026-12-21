package com.forgetwolf.lyrafx.visualizer.hook.engine

import android.util.Log
import io.github.libxposed.api.XposedModule

internal object HookLog {
    @Volatile private var module: XposedModule? = null
    fun initialize(module: XposedModule) { this.module = module }
    fun info(tag: String, message: String) {
        val target = module
        if (target != null) target.log(Log.INFO, tag, message) else Log.i(tag, message)
    }
    fun warning(tag: String, message: String) {
        val target = module
        if (target != null) target.log(Log.WARN, tag, message) else Log.w(tag, message)
    }
    fun error(tag: String, message: String, error: Throwable) {
        val target = module
        if (target != null) target.log(Log.ERROR, tag, message, error) else Log.e(tag, message, error)
    }
}
