package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PowerDiagnosticsTest {
    @Test
    fun normalTickReportsNothing() {
        assertNull(PowerDiagnostics.describeTick(realtimeDelta = 5_020, uptimeDelta = 5_020, expectedMs = 5_000))
    }

    @Test
    fun deepSleepIsRealtimeMinusUptime() {
        assertEquals(3_000, PowerDiagnostics.deepSleepMs(realtimeDelta = 8_000, uptimeDelta = 5_000))
        assertEquals(0, PowerDiagnostics.deepSleepMs(realtimeDelta = 5_000, uptimeDelta = 5_010))
        val message = PowerDiagnostics.describeTick(8_000, 5_000, 5_000)!!
        assertTrue(message, message.contains("CPU 深度休眠 3000 ms"))
    }

    /** The 2026-12-11 log had ~3 s stalls that a 5 s main-thread tick cannot see; the 500 ms watchdog must. */
    @Test
    fun watchdogReportsStallsOfOneSecondOrMore() {
        assertNull(PowerDiagnostics.describeStall(realtimeDelta = 900, uptimeDelta = 900, expectedMs = 500))
        val stall = PowerDiagnostics.describeStall(realtimeDelta = 3_500, uptimeDelta = 3_500, expectedMs = 500)!!
        assertTrue(stall, stall.contains("停顿 3000 ms"))
        assertTrue(stall, stall.contains("CPU 未休眠"))
        val sleep = PowerDiagnostics.describeStall(realtimeDelta = 6_500, uptimeDelta = 1_500, expectedMs = 500)!!
        assertTrue(sleep, sleep.contains("CPU 深度休眠 5000 ms"))
    }

    @Test
    fun lateTimerWithoutSleepPointsToFrozenProcess() {
        val message = PowerDiagnostics.describeTick(realtimeDelta = 9_000, uptimeDelta = 9_000, expectedMs = 5_000)!!
        assertTrue(message, message.contains("计时器迟到 4000 ms"))
        assertTrue(message, message.contains("未休眠"))
    }
}
