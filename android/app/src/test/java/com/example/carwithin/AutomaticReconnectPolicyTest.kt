package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomaticReconnectPolicyTest {
    @Test
    fun qianjiangRouteLossDuringCarLifeSchedulesRecovery() {
        assertTrue(AutomaticReconnectPolicy.shouldSchedule(true, true, true, true, false, true, 0))
    }

    @Test
    fun userDisconnectOrMissingPermissionDoesNotScheduleRecovery() {
        assertFalse(AutomaticReconnectPolicy.shouldSchedule(true, true, true, true, true, true, 0))
        assertFalse(AutomaticReconnectPolicy.shouldSchedule(true, true, true, true, false, false, 0))
        assertFalse(AutomaticReconnectPolicy.shouldSchedule(true, true, true, true, false, true, 5))
    }

    @Test
    fun otherModelsAndInitialConnectionLossDoNotScheduleRecovery() {
        assertFalse(AutomaticReconnectPolicy.shouldSchedule(false, true, true, true, false, true, 0))
        assertFalse(AutomaticReconnectPolicy.shouldSchedule(true, true, true, false, false, true, 0))
        assertEquals(1000L, AutomaticReconnectPolicy.delayMs(0))
        assertEquals(8000L, AutomaticReconnectPolicy.delayMs(4))
    }
}
