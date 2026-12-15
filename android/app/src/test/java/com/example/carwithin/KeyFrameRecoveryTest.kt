package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class KeyFrameRecoveryTest {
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
