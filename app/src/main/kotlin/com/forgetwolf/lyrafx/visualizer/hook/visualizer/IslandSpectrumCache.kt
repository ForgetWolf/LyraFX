package com.forgetwolf.lyrafx.visualizer.hook.visualizer

/** Main-thread latest-frame storage. No history queue and no ownership of capture buffers. */
internal class IslandSpectrumCache {
    private val values = FloatArray(32)
    private var uid = -1
    private var session = -1L
    private var count = 0
    var sequence = 0L
        private set

    fun begin(uid: Int, session: Long) {
        clear()
        this.uid = uid
        this.session = session
    }

    fun update(uid: Int, session: Long, input: FloatArray, count: Int): Boolean {
        if (this.uid != uid || this.session != session || uid < 10000 ||
            count !in 1..minOf(input.size, values.size)) return false
        input.copyInto(values, endIndex = count)
        this.count = count
        sequence++
        return true
    }

    fun copyLatest(uid: Int, session: Long, output: FloatArray): Int {
        if (this.uid != uid || this.session != session || uid < 10000 || output.size < count) return 0
        values.copyInto(output, endIndex = count)
        return count
    }

    fun clear() {
        uid = -1
        session = -1L
        count = 0
        sequence = 0L
        values.fill(0f)
    }
}
