package io.github.proify.lyricon.xposed.systemui.lyric

import android.content.Context
import android.util.AtomicFile
import io.github.proify.lyricon.xposed.BuildConfig
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/** Debug-only counters, never song names or lyric text. No position/frame callbacks write files. */
internal object LyricDiagnostics {
    private val lock = Any()
    private val counts = mutableMapOf<String, Int>()
    private val details = mutableMapOf<String, Any>()
    private val worker = Executors.newSingleThreadExecutor { task ->
        Thread(task, "LyraFX-LyricDiagnostics").apply { isDaemon = true }
    }
    private var file: AtomicFile? = null
    private var latest = ""
    private var queued = false

    fun initialize(context: Context) {
        if (!BuildConfig.DEBUG) return
        val target = runCatching { AtomicFile(File(context.cacheDir, "lyrafx-lyrics.json")) }.getOrNull() ?: return
        synchronized(lock) { file = target }
        record("initialized")
    }

    fun record(event: String, lines: Int = -1, error: Throwable? = null,
               state: Map<String, Boolean>? = null) {
        if (!BuildConfig.DEBUG) return
        synchronized(lock) {
            if (file == null) return
            counts[event] = (counts[event] ?: 0) + 1
            if (lines >= 0) details["${event}Lines"] = lines
            if (error != null) details["lastError"] = error.javaClass.name
            if (state != null) details["viewState"] = JSONObject(state)
            latest = JSONObject().put("pid", android.os.Process.myPid())
                .put("updatedAt", System.currentTimeMillis()).put("lastEvent", event)
                .put("counts", JSONObject(counts.toMap()))
                .put("details", JSONObject(details.toMap())).toString()
            if (queued) return
            queued = true
        }
        worker.execute {
            while (true) {
                val snapshot = synchronized(lock) { latest }
                val target = synchronized(lock) { file } ?: return@execute
                var stream: java.io.FileOutputStream? = null
                try {
                    stream = target.startWrite()
                    stream.write(snapshot.toByteArray(Charsets.UTF_8))
                    target.finishWrite(stream)
                } catch (_: Exception) {
                    target.failWrite(stream)
                }
                synchronized(lock) {
                    if (snapshot == latest) {
                        queued = false
                        return@execute
                    }
                }
            }
        }
    }
}
