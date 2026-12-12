package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DecoderRecoveryGateTest {
    @Test
    fun starvationSkipsDeltaFramesUntilNextKeyFrame() {
        val gate = DecoderRecoveryGate()
        gate.onInputStarved()

        assertTrue(gate.isWaitingForKeyFrame())
        assertFalse(gate.shouldQueue(keyFrame = false))
        assertFalse(gate.shouldQueue(keyFrame = false))
        assertEquals(2, gate.skippedFrames())
        assertTrue(gate.shouldQueue(keyFrame = true))
        gate.onQueued(keyFrame = true)
        assertFalse(gate.isWaitingForKeyFrame())
        assertTrue(gate.shouldQueue(keyFrame = false))
    }

    @Test
    fun repeatedStarvationCountsRecoveryAttempts() {
        val gate = DecoderRecoveryGate()
        gate.onInputStarved()
        gate.shouldQueue(keyFrame = true)
        gate.onQueued(keyFrame = true)
        gate.onInputStarved()
        assertEquals(2, gate.recoveries())
        assertTrue(gate.isWaitingForKeyFrame())
    }
}
