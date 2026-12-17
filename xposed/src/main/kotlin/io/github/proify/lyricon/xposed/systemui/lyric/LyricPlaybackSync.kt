package io.github.proify.lyricon.xposed.systemui.lyric

import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.os.SystemClock
import io.github.proify.lyricon.xposed.systemui.util.SystemUIMediaUtils

/** System session owns playback and position; the provider supplies lyrics only. Main thread only. */
internal object LyricPlaybackSync : SystemUIMediaUtils.MediaControllerCallback {
    private var initialized = false
    private val handler get() = StatusBarViewManager.mainHandler
    private val ticker = Runnable { refresh() }

    fun initialize() {
        if (initialized) return
        initialized = true
        SystemUIMediaUtils.registerListener(this)
        refresh()
    }

    fun onProviderChanged() = StatusBarViewManager.runOnMainThread {
        refresh(seek = true)
    }

    private fun refresh(seek: Boolean = false) {
        handler.removeCallbacks(ticker)
        val pkg = LyricViewController.activePackage.takeIf { it.isNotBlank() }
        val state = pkg?.let { SystemUIMediaUtils.getController(it)?.playbackState }
        val playing = sessionPlaying(state?.state)
        LyricViewController.applyPlaybackState(playing)
        if (state != null) {
            if (state.position >= 0) {
                LyricViewController.applyPosition(estimatePosition(
                    state.position, state.lastPositionUpdateTime,
                    if (playing) state.playbackSpeed else 0f, SystemClock.elapsedRealtime()
                ), seek = seek)
            }
            if (playing) handler.postDelayed(ticker, 100L)
        } else {
            LyricViewController.applyPosition(0L, seek = true)
        }
    }

    internal fun sessionPlaying(state: Int?): Boolean = state == PlaybackState.STATE_PLAYING

    internal fun estimatePosition(position: Long, updatedAt: Long, speed: Float, now: Long): Long {
        val elapsed = if (updatedAt > 0) (now - updatedAt).coerceAtLeast(0L) else 0L
        return (position + (elapsed * speed).toLong()).coerceAtLeast(0L)
    }

    override fun onSessionsChanged() = refresh()
    override fun onMediaChanged(controller: MediaController, metadata: MediaMetadata) = refresh()
    override fun onPlaybackStateChanged(controller: MediaController, state: PlaybackState) = refresh(seek = true)
    override fun onSessionDestroyed(controller: MediaController) = refresh()
}
