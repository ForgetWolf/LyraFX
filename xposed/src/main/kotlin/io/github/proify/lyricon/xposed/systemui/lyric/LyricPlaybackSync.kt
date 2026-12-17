package io.github.proify.lyricon.xposed.systemui.lyric

import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.os.SystemClock
import io.github.proify.lyricon.xposed.systemui.util.SystemUIMediaUtils

/** Reconcile provider state against the same player's system session. All state is main-thread owned. */
internal object LyricPlaybackSync : SystemUIMediaUtils.MediaControllerCallback {
    private var initialized = false
    private var providerPlaying = false
    @Volatile var usesSessionPosition = false
        private set
    private var lastSource: String? = null
    private val handler get() = StatusBarViewManager.mainHandler
    private val ticker = Runnable { refresh() }

    fun initialize() {
        if (initialized) return
        initialized = true
        SystemUIMediaUtils.registerListener(this)
        refresh()
    }

    fun onProviderState(playing: Boolean) = StatusBarViewManager.runOnMainThread {
        providerPlaying = playing
        refresh()
    }

    fun onProviderChanged() = StatusBarViewManager.runOnMainThread {
        providerPlaying = false
        refresh()
    }

    private fun refresh() {
        handler.removeCallbacks(ticker)
        val pkg = LyricViewController.activePackage.takeIf { it.isNotBlank() }
        val state = pkg?.let { SystemUIMediaUtils.getController(it)?.playbackState }
        val systemPlaying = sessionPlaying(state?.state)
        val playing = systemPlaying ?: providerPlaying
        usesSessionPosition = systemPlaying == true && !providerPlaying
        val source = if (systemPlaying == null) "provider" else "mediaSession"
        if (source != lastSource) {
            lastSource = source
            LyricDiagnostics.record("playbackSource_$source")
        }
        LyricViewController.applyPlaybackState(playing)
        if (usesSessionPosition && state != null) {
            if (state.position >= 0) {
                LyricViewController.applyPosition(estimatePosition(
                    state.position, state.lastPositionUpdateTime,
                    state.playbackSpeed, SystemClock.elapsedRealtime()
                ))
            }
            handler.postDelayed(ticker, 100L)
        }
    }

    internal fun sessionPlaying(state: Int?): Boolean? = when (state) {
            PlaybackState.STATE_PLAYING -> true
            PlaybackState.STATE_PAUSED, PlaybackState.STATE_STOPPED,
            PlaybackState.STATE_NONE, PlaybackState.STATE_ERROR -> false
            else -> null
    }

    internal fun estimatePosition(position: Long, updatedAt: Long, speed: Float, now: Long): Long {
        val elapsed = if (updatedAt > 0) (now - updatedAt).coerceAtLeast(0L) else 0L
        return (position + (elapsed * speed).toLong()).coerceAtLeast(0L)
    }

    override fun onSessionsChanged() = refresh()
    override fun onMediaChanged(controller: MediaController, metadata: MediaMetadata) = refresh()
    override fun onPlaybackStateChanged(controller: MediaController, state: PlaybackState) = refresh()
    override fun onSessionDestroyed(controller: MediaController) = refresh()
}
