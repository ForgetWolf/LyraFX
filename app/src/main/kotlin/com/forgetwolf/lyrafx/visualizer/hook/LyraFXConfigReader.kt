package com.forgetwolf.lyrafx.visualizer.hook

import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.forgetwolf.lyrafx.visualizer.config.VisualizerConfig
import java.util.concurrent.atomic.AtomicReference

/** Process-lifetime reader; one immutable snapshot per update, delivered on the main thread. */
class LyraFXConfigReader(
    private val preferences: SharedPreferences,
    private val onChanged: (VisualizerConfig) -> Unit,
) : AutoCloseable {
    private val main = Handler(Looper.getMainLooper())
    private val current = AtomicReference(VisualizerConfig())
    val snapshot: VisualizerConfig get() = current.get()
    private var started = false
    private var closed = false
    private var delivered = false
    private val reload = Runnable { refresh() }
    // Keep a strong reference: SharedPreferences implementations may retain listeners weakly.
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        main.post {
            if (!closed) { main.removeCallbacks(reload); main.post(reload) }
        }
    }

    fun start() {
        main.post {
            if (started || closed) return@post
            try {
                preferences.registerOnSharedPreferenceChangeListener(listener)
                started = true
                refresh()
            } catch (error: Exception) {
                IslandDiagnostics.error("configListenerError", error)
                Log.w("LyraFX", "Configuration listener unavailable", error)
            }
        }
    }

    private fun refresh() {
        if (closed) return
        val next = try { VisualizerConfig.decode(preferences.all) }
        catch (error: Exception) {
            IslandDiagnostics.error("configReadError", error)
            // Preserve the last successfully read snapshot during a transient framework failure.
            Log.w("LyraFX", "Configuration read failed; retaining previous values", error)
            return
        }
        if (current.getAndSet(next) != next || !delivered) {
            try {
                IslandDiagnostics.event("configRead", "panel=${next.enabled} island=${next.islandEnabled}")
                onChanged(next); delivered = true
            }
            catch (error: Exception) { Log.w("LyraFX", "Configuration application failed", error) }
            catch (error: LinkageError) { Log.w("LyraFX", "Configuration consumer unavailable", error) }
        }
    }

    override fun close() {
        main.post {
            if (closed) return@post
            closed = true
            main.removeCallbacks(reload)
            if (started) {
                try { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
                catch (error: Exception) { Log.w("LyraFX", "Configuration listener cleanup failed", error) }
            }
        }
    }
}
