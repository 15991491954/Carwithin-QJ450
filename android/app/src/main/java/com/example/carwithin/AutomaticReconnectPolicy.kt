package com.example.carwithin

/** Decision rules for recovering a QJ450 P2P route while an active CarLife session remains. */
internal object AutomaticReconnectPolicy {
    const val MAX_ATTEMPTS = 5

    fun shouldSchedule(
        qianjiang450: Boolean,
        carLifeRunning: Boolean,
        autoOutput: Boolean,
        routeWasLost: Boolean,
        userOperation: Boolean,
        canReconnect: Boolean,
        attempt: Int,
    ): Boolean = qianjiang450 && carLifeRunning && autoOutput && routeWasLost &&
        !userOperation && canReconnect && attempt < MAX_ATTEMPTS

    fun delayMs(attempt: Int): Long = (1000L shl attempt.coerceIn(0, MAX_ATTEMPTS - 1)).coerceAtMost(8000L)
}

/** Main thread only. A null route is also reported when starting a search, before it can fail. */
internal class QjRouteRecovery {
    var attempts = 0
        private set
    var searching = false
        private set
    private var firstFrameAt: Long? = null
    private var lastFrameAt: Long? = null

    fun reset() {
        attempts = 0
        connected()
    }

    fun connected() {
        searching = false
        firstFrameAt = null
        lastFrameAt = null
    }

    fun lost(): Long? {
        if (attempts >= AutomaticReconnectPolicy.MAX_ATTEMPTS) return null
        return AutomaticReconnectPolicy.delayMs(attempts++)
    }

    fun searchStarted() { searching = true }

    fun searchFailed(): Long? {
        if (!searching) return null
        searching = false
        return lost()
    }

    // Adapted from upstream TransportRecovery. Count actual dashboard writes, not queued frames.
    fun sentFrames(now: Long) {
        if (attempts == 0) return
        if (lastFrameAt?.let { now - it in 0L..4000L } != true) firstFrameAt = now
        lastFrameAt = now
        if (now - (firstFrameAt ?: now) >= 15_000) reset()
    }
}
