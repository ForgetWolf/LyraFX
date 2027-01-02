package com.forgetwolf.lyrafx.visualizer.hook.visualizer

/** A queued screen-off broadcast must not undo a newer, currently interactive wake. */
internal object ScreenOffPolicy {
    fun shouldIgnore(wakeState: Int?, interactive: Boolean?): Boolean =
        interactive == true && (wakeState == 1 || wakeState == 2)
}
