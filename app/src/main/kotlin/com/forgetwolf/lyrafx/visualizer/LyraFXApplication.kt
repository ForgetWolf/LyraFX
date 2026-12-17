package com.forgetwolf.lyrafx.visualizer

import android.app.Application
import com.forgetwolf.lyrafx.visualizer.config.LyraFXPrefs

class LyraFXApplication : Application() {
    lateinit var prefs: LyraFXPrefs
        private set
    override fun onCreate() {
        super.onCreate()
        prefs = LyraFXPrefs(this)
        prefs.start()
    }
}
