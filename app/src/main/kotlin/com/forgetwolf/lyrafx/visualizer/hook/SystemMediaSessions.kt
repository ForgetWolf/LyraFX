package com.forgetwolf.lyrafx.visualizer.hook

import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import com.forgetwolf.lyrafx.visualizer.hook.engine.HookLog

/** Main-thread media registry, independently implemented for this module. */
internal object SystemMediaSessions {
    private val main = Handler(Looper.getMainLooper())
    private val sessions = linkedMapOf<MediaSession.Token, Session>()
    private val listeners = linkedSetOf<MediaControllerCallback>()
    private var manager: MediaSessionManager? = null
    private val sessionListener = MediaSessionManager.OnActiveSessionsChangedListener { reconcile(it.orEmpty()) }

    fun start(context: Context) {
        check(Looper.myLooper() == Looper.getMainLooper())
        if (manager != null) return
        val service = context.getSystemService(MediaSessionManager::class.java) ?: return
        try {
            service.addOnActiveSessionsChangedListener(sessionListener, null, main)
            manager = service
            reconcile(service.getActiveSessions(null))
        } catch (error: Exception) {
            runCatching { service.removeOnActiveSessionsChangedListener(sessionListener) }
            manager = null
            HookLog.error("LyraFX", "Cannot observe media sessions", error)
        }
    }

    private fun reconcile(controllers: List<MediaController>) {
        val tokens = controllers.map { it.sessionToken }.toSet()
        sessions.keys.filter { it !in tokens }.forEach { sessions.remove(it)?.close() }
        controllers.forEach { controller ->
            if (controller.sessionToken !in sessions) {
                val session = Session(controller)
                sessions[controller.sessionToken] = session
                try { session.open() }
                catch (error: Exception) {
                    sessions.remove(controller.sessionToken)
                    session.close()
                    HookLog.error("LyraFX", "Cannot observe a media session", error)
                }
            }
        }
        IslandDiagnostics.trace("mediaSessions", diagnosticPlaybackStates())
        emit { it.onSessionsChanged() }
    }

    /** Cached framework playback state only; no titles, artwork, positions or audio. */
    fun diagnosticPlaybackStates(): String = sessions.values.joinToString("; ") {
        "pkg=${it.controller.packageName} state=${it.state?.state} updated=${it.state?.lastPositionUpdateTime}"
    }.ifEmpty { "noSessions" }

    fun getPlayingController(): MediaController? = sessions.values
        .filter { it.state?.state == PlaybackState.STATE_PLAYING }
        .sortedWith(compareByDescending<Session> { it.state?.lastPositionUpdateTime ?: 0L }
            .thenBy { it.controller.packageName })
        .firstOrNull()?.controller

    fun registerListener(listener: MediaControllerCallback) { listeners.add(listener) }
    fun unregisterListener(listener: MediaControllerCallback) { listeners.remove(listener) }

    private inline fun emit(block: (MediaControllerCallback) -> Unit) {
        listeners.toList().forEach {
            try { block(it) }
            catch (error: Exception) { HookLog.error("LyraFX", "Media consumer failed", error) }
            catch (error: LinkageError) { HookLog.error("LyraFX", "Media consumer unavailable", error) }
        }
    }

    private class Session(val controller: MediaController) {
        var state: PlaybackState? = controller.playbackState
        private val token = controller.sessionToken
        private fun current() = sessions[token] === this
        private val callback = object : MediaController.Callback() {
            override fun onPlaybackStateChanged(value: PlaybackState?) {
                if (!current()) return
                val previous = state?.state
                state = value
                if (previous != value?.state) {
                    IslandDiagnostics.trace("mediaPlayback", "pkg=${controller.packageName} previous=$previous state=${value?.state} updated=${value?.lastPositionUpdateTime}")
                }
                if (value != null) emit { it.onPlaybackStateChanged(controller, value) }
                else emit { it.onSessionsChanged() }
            }
            override fun onMetadataChanged(metadata: MediaMetadata?) {
                if (!current()) return
                if (metadata != null) emit { it.onMediaChanged(controller, metadata) }
                else emit { it.onMetadataCleared(controller) }
            }
            override fun onSessionDestroyed() {
                if (!current()) return
                IslandDiagnostics.trace("mediaDestroyed", "pkg=${controller.packageName} state=${state?.state}")
                sessions.remove(token)
                close()
                emit { it.onSessionDestroyed(controller) }
            }
        }
        fun open() { controller.registerCallback(callback, main) }
        fun close() { runCatching { controller.unregisterCallback(callback) } }
    }

    interface MediaControllerCallback {
        fun onSessionsChanged() {}
        fun onMediaChanged(controller: MediaController, metadata: MediaMetadata) {}
        fun onMetadataCleared(controller: MediaController) {}
        fun onPlaybackStateChanged(controller: MediaController, state: PlaybackState) {}
        fun onSessionDestroyed(controller: MediaController) {}
    }
}
