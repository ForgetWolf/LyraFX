package io.github.proify.lyricon.xposed.systemui.visualizer

internal interface SpectrumCapture {
    fun start(uid: Int)
    fun stop()
    fun setBarCount(count: Int)
    fun close()
}
