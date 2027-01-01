package com.forgetwolf.lyrafx.visualizer.hook.visualizer

/** One observed wake transition; never a lease for steady AOD or screen-off capture. */
internal class WakePreparationState {
    var active = false
        private set

    fun begin() { active = true }
    fun clear() { active = false }

    fun eligible(wakeState: Int, lockscreen: Boolean, displayReady: Boolean, dozing: Boolean): Boolean {
        if (!lockscreen || wakeState !in 1..2 || (displayReady && !dozing)) clear()
        return active
    }
}
