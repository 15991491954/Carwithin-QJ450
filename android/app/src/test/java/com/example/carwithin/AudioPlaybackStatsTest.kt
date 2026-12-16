package com.example.carwithin

import org.junit.Assert.assertTrue
import org.junit.Test

class AudioPlaybackStatsTest {
    @Test fun diagnosticsDrainCountersAndKeepOutputAndInputContinuity() {
        val stats = AudioPlaybackStats()
        stats.input(0, 100, false)
        stats.input(40, 200, true)
        stats.dropped()
        stats.underrun(2)
        stats.rebuffered()
        stats.failed()
        stats.output(44100, 2, 12, 8)
        val first = stats.drain()
        listOf("输入2包/300字节", "AAC 1包", "最大40 ms", "队列丢弃1包", "系统欠载2次",
            "重新缓冲1次", "失败1次", "44100 Hz/2声道/用途12，输出设备=8").forEach {
            assertTrue(first, first.contains(it))
        }
        stats.input(100, 300, false)
        val second = stats.drain()
        listOf("输入1包/300字节", "AAC 0包", "最大60 ms", "队列丢弃0包", "系统欠载0次",
            "重新缓冲0次", "失败0次", "输出设备=8").forEach { assertTrue(second, second.contains(it)) }
    }

    @Test fun intentionalPauseDoesNotCountAsInputStarvation() {
        val stats = AudioPlaybackStats()
        stats.input(0, 100, false)
        stats.endInput()
        stats.input(10000, 100, false)
        assertTrue(stats.drain().contains("供数间隔 无"))
        stats.input(10020, 100, false)
        assertTrue(stats.drain().contains("最大20 ms"))
    }

    @Test fun resettingSystemCounterDoesNotReportNegativeUnderruns() {
        val stats = AudioPlaybackStats()
        stats.underrun(-3)
        assertTrue(stats.drain().contains("系统欠载0次"))
    }
}
