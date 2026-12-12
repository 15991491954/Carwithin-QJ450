package com.example.carwithin

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EasyConnProbePolicyTest {
    @Test
    fun qianjiangRetriesTheFirstThreeFailedProbes() {
        assertTrue(TailingConnection.shouldRetryEasyConnProbe(true, 1, false))
        assertTrue(TailingConnection.shouldRetryEasyConnProbe(true, 2, false))
        assertTrue(TailingConnection.shouldRetryEasyConnProbe(true, 3, false))
    }

    @Test
    fun qianjiangStopsAfterFourAttemptsOrSessionClose() {
        assertFalse(TailingConnection.shouldRetryEasyConnProbe(true, 4, false))
        assertFalse(TailingConnection.shouldRetryEasyConnProbe(true, 1, true))
    }

    @Test
    fun otherProfilesKeepSingleProbeBehavior() {
        assertFalse(TailingConnection.shouldRetryEasyConnProbe(false, 1, false))
    }
}
