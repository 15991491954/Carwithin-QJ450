package com.example.carwithin

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BitmapFrameRateGateTest {
    @Test
    fun allowsFirstFrameAndLimitsBitmapWorkToConfiguredCadence() {
        val gate = BitmapFrameRateGate(30)
        assertTrue(gate.shouldRender(1_000_000L))
        gate.rendered(1_000_000L)
        assertFalse("Do not convert an in-between 60 FPS frame", gate.shouldRender(1_016_666L))
        assertTrue("Render when the 30 FPS interval has elapsed", gate.shouldRender(1_033_333L))
    }

    @Test
    fun doesNotAdvanceWhenFrameIsSkipped() {
        val gate = BitmapFrameRateGate(30)
        gate.shouldRender(0L)
        gate.rendered(0L)
        assertFalse(gate.shouldRender(10_000L))
        assertTrue(gate.shouldRender(34_000L))
    }
}
