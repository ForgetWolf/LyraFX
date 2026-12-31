package com.forgetwolf.lyrafx.visualizer.hook.visualizer

import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.forgetwolf.lyrafx.visualizer.hook.engine.HookLog
import java.util.concurrent.atomic.AtomicInteger

/** Temporary timing diagnostics: bounded output, no audio values or media metadata. */
internal object PanelTiming {
    private val sequence = AtomicInteger()
    fun event(stage: String, detail: String = "") {
        val seq = sequence.incrementAndGet()
        if (seq > 1500) return
        val message = "panel-v1 #$seq t=${SystemClock.uptimeMillis()} pid=${Process.myPid()} tid=${Process.myTid()} $stage $detail"
        Log.i("LyraFXPanelDiag", message)
        try { HookLog.info("LyraFXPanelDiag", message) }
        catch (_: Exception) { }
        catch (_: LinkageError) { }
    }
    fun id(value: Any): String = Integer.toHexString(System.identityHashCode(value))
}
