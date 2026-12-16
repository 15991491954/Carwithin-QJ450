package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomaticReconnectPolicyTest {
    @Test fun routeLostAgainAfterFifthConnectionReachesTheLimitDecision() {
        val recovery = QjRouteRecovery()
        repeat(AutomaticReconnectPolicy.MAX_ATTEMPTS) {
            org.junit.Assert.assertNotNull(recovery.lost())
            recovery.connected()
        }
        assertTrue("exhausted recovery must reach the limit notification",
            AutomaticReconnectPolicy.canRecoverRoute(true, true, true, true, false, true))
        assertEquals(null, recovery.lost())
        assertEquals(AutomaticReconnectPolicy.MAX_ATTEMPTS, recovery.attempts)
    }

    @Test
    fun failedSearchSchedulesTheRemainingAttemptsOnlyAfterLosingAnActiveRoute() {
        val recovery = QjRouteRecovery()
        assertEquals(null, recovery.searchFailed())
        assertEquals(1000L, recovery.lost())
        assertEquals(null, recovery.searchFailed()) // 尚在等待定时器
        for (next in listOf(2000L, 4000L, 8000L, 8000L, null)) {
            recovery.searchStarted()
            assertEquals(next, recovery.searchFailed())
        }
        assertEquals(null, recovery.searchFailed())
    }

    @Test
    fun manualStopCancelsRecoveryAndOnlyContinuousVideoResetsTheLimit() {
        val recovery = QjRouteRecovery()
        recovery.lost()
        recovery.searchStarted()
        recovery.reset()
        assertEquals(null, recovery.searchFailed())
        assertEquals(1000L, recovery.lost())
        recovery.searchStarted()
        recovery.connected()
        assertEquals(null, recovery.searchFailed())
        recovery.sentFrames(100)
        recovery.sentFrames(16_000)
        assertEquals(2000L, recovery.lost())
        recovery.connected()
        for (i in 0..15) recovery.sentFrames(20_000L + i * 1000L)
        assertEquals(1000L, recovery.lost())
    }

    @Test
    fun qianjiangRouteLossDuringCarLifeSchedulesRecovery() {
        assertTrue(AutomaticReconnectPolicy.canRecoverRoute(true, true, true, true, false, true))
    }

    @Test
    fun userDisconnectOrMissingPermissionDoesNotScheduleRecovery() {
        assertFalse(AutomaticReconnectPolicy.canRecoverRoute(true, true, true, true, true, true))
        assertFalse(AutomaticReconnectPolicy.canRecoverRoute(true, true, true, true, false, false))
    }

    @Test
    fun otherModelsAndInitialConnectionLossDoNotScheduleRecovery() {
        assertFalse(AutomaticReconnectPolicy.canRecoverRoute(false, true, true, true, false, true))
        assertFalse(AutomaticReconnectPolicy.canRecoverRoute(true, true, true, false, false, true))
        assertEquals(1000L, AutomaticReconnectPolicy.delayMs(0))
        assertEquals(8000L, AutomaticReconnectPolicy.delayMs(4))
    }
}
