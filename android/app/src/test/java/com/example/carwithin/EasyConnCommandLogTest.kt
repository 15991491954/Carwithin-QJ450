package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EasyConnCommandLogTest {
    @Test fun emptyStatusResponsesAreLoggedOnceAndCountedButOtherCommandsRemainVisible() {
        val log = EasyConnCommandLog()
        assertTrue(log.logOtherControl(0x20021, 0))
        repeat(20) { org.junit.Assert.assertFalse(log.logOtherControl(0x20021, 0)) }
        assertTrue(log.logOtherControl(0x20021, 4))
        assertTrue(log.logOtherControl(0x9999, 0))
        assertTrue(log.closeSummary()!!.contains("0x20021空应答=21次"))
    }
    @Test fun concurrentClosingProducesOneSummary() {
        val log = EasyConnCommandLog()
        log.recordControl(0x10010)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        try {
            val results = (0..15).map { command ->
                pool.submit(java.util.concurrent.Callable {
                    log.recordMedia(command)
                    log.closeSummary()
                })
            }.mapNotNull { it.get(2, java.util.concurrent.TimeUnit.SECONDS) }
            assertEquals(1, results.size)
        } finally { pool.shutdownNow() }
    }

    @Test fun anEmptyClosedSessionCannotAccumulateLaterCommands() {
        val log = EasyConnCommandLog()
        assertNull(log.closeSummary())
        log.recordControl(0x10010)
        assertNull(log.closeSummary())
    }

    @Test fun recordsUniqueCommandsPerChannelWithinLimitAndClosesOnce() {
        val log = EasyConnCommandLog()
        repeat(40) { log.recordControl(0x70000000 + it) }
        log.recordControl(0x70000000)
        repeat(36) { log.recordMedia(0x10 + it) }

        val summary = log.closeSummary()
        assertTrue(summary.startsWith("EasyConn 命令汇总 10922=[0x70000000, 0x70000001"))
        assertTrue(summary.contains("0x7000001f]"))
        assertTrue(summary.contains("10921=[0x10, 0x11"))
        assertTrue(summary.contains("0x2f]"))
        assertEquals(32, summary.substringAfter("10922=[").substringBefore("]").split(", ").size)
        assertEquals(32, summary.substringAfter("10921=[").substringBefore("]").split(", ").size)
        assertNull(log.closeSummary())
        log.recordControl(0x1234)
        assertNull(log.closeSummary())
    }
}
