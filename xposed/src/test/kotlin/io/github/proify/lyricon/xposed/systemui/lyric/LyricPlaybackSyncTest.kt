package io.github.proify.lyricon.xposed.systemui.lyric

import android.media.session.PlaybackState
import org.junit.Assert.assertEquals
import org.junit.Test

class LyricPlaybackSyncTest {
    @Test fun onlyPlayingSessionShowsLyrics() {
        assertEquals(true, LyricPlaybackSync.sessionPlaying(PlaybackState.STATE_PLAYING))
        assertEquals(false, LyricPlaybackSync.sessionPlaying(PlaybackState.STATE_PAUSED))
        assertEquals(false, LyricPlaybackSync.sessionPlaying(PlaybackState.STATE_STOPPED))
        assertEquals(false, LyricPlaybackSync.sessionPlaying(PlaybackState.STATE_NONE))
        assertEquals(false, LyricPlaybackSync.sessionPlaying(PlaybackState.STATE_ERROR))
    }

    @Test fun missingOrBufferingSessionDoesNotShowLyrics() {
        assertEquals(false, LyricPlaybackSync.sessionPlaying(null))
        assertEquals(false, LyricPlaybackSync.sessionPlaying(PlaybackState.STATE_BUFFERING))
        assertEquals(false, LyricPlaybackSync.sessionPlaying(PlaybackState.STATE_CONNECTING))
    }

    @Test fun extrapolatesUsingPlaybackSpeedAndMonotonicTime() {
        assertEquals(2500L, LyricPlaybackSync.estimatePosition(1000, 5000, 1.5f, 6000))
        assertEquals(1000L, LyricPlaybackSync.estimatePosition(1000, 5000, 0f, 6000))
    }

    @Test fun missingOrFutureTimestampDoesNotAdvancePosition() {
        assertEquals(1000L, LyricPlaybackSync.estimatePosition(1000, 0, 1f, 6000))
        assertEquals(1000L, LyricPlaybackSync.estimatePosition(1000, 7000, 1f, 6000))
        assertEquals(0L, LyricPlaybackSync.estimatePosition(1000, 5000, -2f, 6000))
    }
}
