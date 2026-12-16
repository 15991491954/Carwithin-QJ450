package com.example.carwithin

internal data class InstrumentStartupProgress(val id: Long, val startedAt: Long, val message: String)

/** Main-thread state. Late callbacks may only update the attempt that created them. */
internal class InstrumentStartup {
    private var sequence = 0L
    var progress: InstrumentStartupProgress? = null
        private set

    fun begin(now: Long): Long {
        val id = ++sequence
        progress = InstrumentStartupProgress(id, now, "正在连接仪表")
        return id
    }

    fun stage(id: Long, message: String) {
        progress?.takeIf { it.id == id }?.let { progress = it.copy(message = message) }
    }

    fun firstFrame(id: Long) {
        if (progress?.id == id) end()
    }

    fun end() { progress = null }
}
