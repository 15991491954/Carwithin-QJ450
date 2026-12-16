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
