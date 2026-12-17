package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PowerDiagnosticsTest {
    @Test fun watchdogDeltaDoesNotAdvanceRegularBaseline() {
        val tracker = RuntimeDiagnostics()
        val start = RuntimeDiagnostics.Sample(1000, 100, 1, 5, 1000, "前台", 2, 4, 1024, 990)
        tracker.sample(start)
        val extra = start.copy(at = 4000, blockingGcCount = 3, blockingGcMs = 10, allocatedBytes = 3072, readStartedAt = 3990)
        val independent = RuntimeDiagnostics.describeDelta(start, extra)
        assertTrue(independent, independent.contains("阻塞GC增量=1次/6ms"))
        assertTrue(independent, independent.contains("分配增量=2KiB"))
        val window = tracker.window(extra.copy(at = 11000, blockingGcCount = 5, blockingGcMs = 14))
        assertTrue(window, window.contains("窗口elapsed=1000..11000ms"))
        assertTrue(window, window.contains("阻塞GC增量=3次/10ms"))
        val publication = RuntimeDiagnostics.Window(extra, independent)
        assertTrue(publication.describe(5000).contains("距今=1000ms"))
        assertEquals(extra, publication.sample)
    }

    @Test fun resetAndMissingExtendedCountersStayUnknown() {
        val start = RuntimeDiagnostics.Sample(1000, null, 1, 1, null, "前台", 5, 10, 4096)
        val reset = RuntimeDiagnostics.describeDelta(start, start.copy(at = 2000, blockingGcCount = 1, allocatedBytes = 2048))
        assertTrue(reset, reset.contains("阻塞GC增量=不可用"))
        assertTrue(reset, reset.contains("分配增量=不可用"))
        val missing = RuntimeDiagnostics.describeDelta(start, start.copy(at = 3000, blockingGcMs = null, allocatedBytes = null))
        assertTrue(missing, missing.contains("阻塞GC增量=不可用"))
        assertTrue(missing, missing.contains("分配增量=不可用"))
    }

    @Test fun unavailableBlockingGcAndAllocationAreExplicit() {
        val tracker = RuntimeDiagnostics()
        tracker.sample(RuntimeDiagnostics.Sample(1000, 10, 1, 1, 1024, "前台"))
        val window = tracker.window(RuntimeDiagnostics.Sample(11000, 20, 2, 3, 2048, "前台"))
        assertTrue(window, window.contains("阻塞GC增量=不可用"))
        assertTrue(window, window.contains("分配增量=不可用"))
        assertTrue(window, window.contains("窗口elapsed=1000..11000ms"))
    }

    @Test fun lateWakeDoesNotAssertAProcessFreeze() {
        val message = PowerDiagnostics.describeStall(3500, 3500, 500)!!
        assertTrue(message, message.contains("线程晚醒"))
        org.junit.Assert.assertFalse(message, message.contains("被冻结"))
    }

    @Test fun runtimeWindowsHandleMissingAndResetCountersAndDeduplicateState() {
        val tracker = RuntimeDiagnostics()
        val first = RuntimeDiagnostics.Sample(1000, 100, 2, 5, 1024, "亮屏前台")
        assertTrue(tracker.sample(first)!!.contains("亮屏前台"))
        assertNull(tracker.sample(first.copy(at = 2000)))
        assertTrue(tracker.sample(first.copy(at = 3000, state = "锁屏后台"))!!.contains("锁屏后台"))
        val window = tracker.window(first.copy(at = 11000, cpu = 250, gcCount = 5, gcMs = 9))
        assertTrue(window, window.contains("CPU增量=150ms"))
        assertTrue(window, window.contains("GC增量=3次/4ms"))
        val missing = tracker.window(first.copy(at = 21000, gcCount = null, gcMs = 1))
        assertTrue(missing, missing.contains("GC增量=不可用"))
    }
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
