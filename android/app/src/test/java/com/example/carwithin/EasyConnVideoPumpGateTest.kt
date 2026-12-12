package com.example.carwithin

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EasyConnVideoPumpGateTest {
    @Test
    fun videoSocketBeforeMediaConfigStartsPullPumpOnlyAfterPullModeKnown() {
        val gate = EasyConnVideoPumpGate()
        assertFalse(gate.onVideoConnected())
        assertTrue(gate.onMediaConfigured(pushMode = false))
        assertFalse(gate.onVideoConnected())
        assertFalse(gate.onMediaConfigured(pushMode = false))
    }

    @Test
    fun mediaConfigBeforeVideoSocketStartsPullPumpWhenSocketArrives() {
        val gate = EasyConnVideoPumpGate()
        assertFalse(gate.onMediaConfigured(pushMode = false))
        assertTrue(gate.onVideoConnected())
        assertFalse(gate.onVideoConnected())
    }

    @Test
    fun pushModeNeverStartsPullPumpRegardlessOfArrivalOrder() {
        val firstVideo = EasyConnVideoPumpGate()
        assertFalse(firstVideo.onVideoConnected())
        assertFalse(firstVideo.onMediaConfigured(pushMode = true))

        val firstConfig = EasyConnVideoPumpGate()
        assertFalse(firstConfig.onMediaConfigured(pushMode = true))
        assertFalse(firstConfig.onVideoConnected())
    }
}
