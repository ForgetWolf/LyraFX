package com.forgetwolf.lyrafx.visualizer.hook.visualizer

internal interface SpectrumCapture {
    fun start(uid: Int)
    fun stop()
    fun setBarCount(count: Int)
    fun close()
}
