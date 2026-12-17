package io.github.proify.lyricon.xposed.systemui.lyric

import android.media.session.PlaybackState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LyricPlaybackSyncTest {
    @Test fun knownSessionStateOverridesConflictingProviderState() {
        assertEquals(true, LyricPlaybackSync.sessionPlaying(PlaybackState.STATE_PLAYING) ?: false)
        assertEquals(false, LyricPlaybackSync.sessionPlaying(PlaybackState.STATE_PAUSED) ?: true)
        assertEquals(false, LyricPlaybackSync.sessionPlaying(PlaybackState.STATE_STOPPED) ?: true)
    }

    @Test fun missingOrBufferingSessionPreservesProviderState() {
        assertNull(LyricPlaybackSync.sessionPlaying(null))
        assertNull(LyricPlaybackSync.sessionPlaying(PlaybackState.STATE_BUFFERING))
        assertNull(LyricPlaybackSync.sessionPlaying(PlaybackState.STATE_CONNECTING))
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
