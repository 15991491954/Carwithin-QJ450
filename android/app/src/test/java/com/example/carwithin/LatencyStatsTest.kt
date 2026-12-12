package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Test

class LatencyStatsTest {
    @Test
    fun elapsedLatencyUsesCompletionTimestamp() {
        val stats = LatencyStats()
        stats.addElapsed(10_000_000L, 16_000_000L)
        assertEquals("均6/最大6 ms（1帧）", stats.describe())
    }

    @Test
    fun negativeElapsedIntervalIsIgnored() {
        val stats = LatencyStats()
        stats.addElapsed(20_000_000L, 10_000_000L)
        assertEquals("无", stats.describe())
    }
}
