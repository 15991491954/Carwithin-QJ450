package com.example.carwithin

/** Keeps the preview decoder out of a broken P-frame chain after its input queue starves. */
internal class DecoderRecoveryGate {
    private var waitingForKeyFrame = false
    private var recoveries = 0
    private var skipped = 0L

    @Synchronized
    fun onInputStarved() {
        waitingForKeyFrame = true
        recoveries++
    }

    @Synchronized
    fun shouldQueue(keyFrame: Boolean): Boolean {
        if (waitingForKeyFrame && !keyFrame) {
            skipped++
            return false
        }
        return true
    }

    @Synchronized
    fun onQueued(keyFrame: Boolean) {
        if (waitingForKeyFrame && keyFrame) waitingForKeyFrame = false
    }

    @Synchronized fun isWaitingForKeyFrame(): Boolean = waitingForKeyFrame
    @Synchronized fun recoveries(): Int = recoveries
    @Synchronized fun skippedFrames(): Long = skipped
}
