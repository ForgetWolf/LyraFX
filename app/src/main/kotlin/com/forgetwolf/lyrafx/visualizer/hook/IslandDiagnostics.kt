package com.forgetwolf.lyrafx.visualizer.hook

import android.os.SystemClock
import org.json.JSONArray
import android.os.Process
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Temporary test-branch diagnostics. No metadata, PCM, or cross-app communication. */
internal object IslandDiagnostics {
    private data class Event(val sequence: Long, val elapsedMs: Long, val name: String, val details: String)
    private val history = ArrayDeque<Event>()
    private var eventSequence = 0L
    private var droppedEvents = 0L
    private val state = ConcurrentHashMap<String, String>()
    private val counters = ConcurrentHashMap<String, AtomicLong>()
    private val queued = AtomicBoolean()
    private val writer = Executors.newSingleThreadScheduledExecutor { task -> Thread(task, "LyraFX-Diagnostics").apply { isDaemon = true } }
    @Volatile private var enabled = false

    fun start(process: String) {
        enabled = process == "com.android.systemui"
        event("build", "hyperland-diag-9-render-pipeline")
        event("process", "$process pid=${Process.myPid()}")
    }

    fun event(key: String, value: String) {
        val bounded = value.take(1200)
        if (state.put(key, bounded) == bounded) return
        Log.i("LyraFXDiag", "$key=$bounded")
        flush(250)
    }

    /** Only lifecycle/state changes belong here, never individual PCM or spectrum frames. */
    fun trace(name: String, details: String) {
        if (!enabled) return
        synchronized(history) {
            if (history.size == 1024) { history.removeFirst(); droppedEvents++ }
            history.addLast(Event(++eventSequence, SystemClock.elapsedRealtime(), name.take(80), details.take(3000)))
        }
        flush(250)
    }

    fun count(key: String) {
        counters.getOrPut(key) { AtomicLong() }.incrementAndGet()
        flush(5000)
    }

    fun error(key: String, error: Throwable) = event(key, "${error.javaClass.name}: ${error.message}")

    private fun flush(delay: Long) {
        if (!enabled || !queued.compareAndSet(false, true)) return
        writer.schedule({
            queued.set(false)
            try {
                val file = File("/data/user_de/0/com.android.systemui/cache/lyrafx-island-diagnostic.json")
                val (events, dropped) = synchronized(history) { history.toList() to droppedEvents }
                val timeline = JSONArray()
                events.forEach { entry ->
                    timeline.put(JSONObject().put("sequence", entry.sequence).put("elapsedMs", entry.elapsedMs)
                        .put("event", entry.name).put("details", entry.details))
                }
                val data = JSONObject().put("pid", Process.myPid()).put("updatedAt", System.currentTimeMillis())
                    .put("elapsedRealtimeMs", SystemClock.elapsedRealtime()).put("uptimeMs", SystemClock.uptimeMillis())
                    .put("history", timeline).put("historyDropped", dropped)
                    .put("state", JSONObject(state.toMap()))
                    .put("counters", JSONObject(counters.mapValues { it.value.get() }))
                val temporary = File(file.parentFile, file.name + ".tmp")
                temporary.writeText(data.toString(2))
                check(temporary.renameTo(file)) { "Cannot replace diagnostic file" }
            } catch (error: Exception) { Log.w("LyraFXDiag", "Cannot persist diagnostics", error) }
        }, delay, TimeUnit.MILLISECONDS)
    }
}
