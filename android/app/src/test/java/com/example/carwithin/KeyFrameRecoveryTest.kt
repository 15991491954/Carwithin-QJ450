package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class KeyFrameRecoveryTest {
    @Test fun interruptionRetainsElapsedAndNextWaitStartsFresh() {
        val recovery = KeyFrameRecovery()
        recovery.onStarved(100)
        assertEquals(KeyFrameRecovery.Recovered(200, 0), recovery.interrupt(300))
        assertNull(recovery.onKeyFrame(400))
        assertNull(recovery.interrupt(500))
        recovery.onStarved(600)
        assertEquals(KeyFrameRecovery.Recovered(50, 0), recovery.onKeyFrame(650))
    }

    @Test
    fun keyFrameWithoutStarvationIsNotRecorded() {
        assertNull(KeyFrameRecovery().onKeyFrame(1_000))
    }

    @Test
    fun firstKeyFrameAfterStarvationEndsTheWait() {
        val r = KeyFrameRecovery()
        r.onStarved(10_000)
        assertEquals(KeyFrameRecovery.Recovered(850, 0), r.onKeyFrame(10_850))
        assertNull(r.onKeyFrame(11_000))
    }

    @Test
    fun repeatedStarvationBeforeKeyFrameKeepsFirstStartTime() {
        val r = KeyFrameRecovery()
        r.onStarved(10_000)
        r.onStarved(10_400)
        assertEquals(KeyFrameRecovery.Recovered(900, 0), r.onKeyFrame(10_900))
    }

    @Test
    fun resetDropsAPendingWait() {
        val r = KeyFrameRecovery()
        r.onStarved(10_000)
        r.reset()
        assertNull(r.onKeyFrame(70_000))
    }
}
