package com.example.carwithin

/** Tracks independently arriving EasyConn video socket and media-mode negotiation. */
internal class EasyConnVideoPumpGate {
    private var videoConnected = false
    private var modeKnown = false
    private var pushMode = false
    private var pumpStarted = false

    @Synchronized
    fun onVideoConnected(): Boolean {
        videoConnected = true
        return shouldStartPullPump()
    }

    @Synchronized
    fun onMediaConfigured(pushMode: Boolean): Boolean {
        this.pushMode = pushMode
        modeKnown = true
        return shouldStartPullPump()
    }

    private fun shouldStartPullPump(): Boolean {
        if (!modeKnown || pushMode || !videoConnected || pumpStarted) return false
        pumpStarted = true
        return true
    }
}
