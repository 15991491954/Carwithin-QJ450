package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2026-12-14：诊断页“实时性能面板”。只读取已有统计，最多保留最近 10 个 1 秒采样。 */
class PerformanceMonitorTest {
    private val target = 20

    private fun healthyOutput() = OutputPerf(freshFps = 19.0, encodeFps = 20.0, instrumentFps = 20.0, latencyMs = 40)

    @Test
    fun panelIsOffByDefault() {
        assertFalse(ProjectionState().perfPanel)
        assertTrue(PerformanceMonitor().state().history.isEmpty())
        assertEquals("perf_panel", PERF_PANEL_KEY)
    }

    @Test
    fun freshRateIsJudgedAgainstTheLowerOfCarLifeAndEncoderTargets() {
        // CarLife 请求 60 FPS、仪表编码 20 FPS：新画面 19 FPS 是正常值，不能因为低于 30 而报黄。
        val monitor = PerformanceMonitor()
        monitor.sample(1_000, 0, 990, carLifeFps = 60, outputRunning = true)
        monitor.reportOutput(OutputPerf(19.0, 20.0, 20.0, 40, targetFps = 20), atMs = 1_900)
        val sample = monitor.sample(2_000, 60, 1_990, carLifeFps = 60, outputRunning = true)

        assertEquals(20, sample.targetFps)
        assertEquals(PerfHealth.NORMAL, sample.health)
    }

    @Test
    fun freshRateBelowHalfOfTheEncoderTargetIsStillDegraded() {
        val monitor = PerformanceMonitor()
        monitor.sample(1_000, 0, 990, carLifeFps = 60, outputRunning = true)
        monitor.reportOutput(OutputPerf(9.0, 20.0, 20.0, 40, targetFps = 20), atMs = 1_900)
        assertEquals(PerfHealth.DEGRADED, monitor.sample(2_000, 60, 1_990, 60, true).health)
    }

    @Test
    fun withoutOutputTheTargetIsTheCarLifeRequest() {
        val monitor = PerformanceMonitor()
        assertEquals(30, monitor.sample(1_000, 0, 990, carLifeFps = 30, outputRunning = false).targetFps)
    }

    @Test
    fun outputMetricsAreIgnoredWhileNotOutputting() {
        // 动态测试图等情况下 outputRunning=false：即使收到过统计也不显示，也不判红。
        val monitor = PerformanceMonitor()
        monitor.sample(1_000, 0, 990, target, false)
        monitor.reportOutput(OutputPerf(0.0, 0.0, 0.0, null), atMs = 1_000)
        val sample = monitor.sample(5_000, 80, 4_990, target, outputRunning = false)

        assertNull(sample.instrumentFps)
        assertEquals(PerfHealth.NORMAL, sample.health)
    }

    @Test
    fun clearOutputDropsMetricsFromThePreviousOutputSession() {
        val monitor = PerformanceMonitor()
        monitor.sample(1_000, 0, 990, target, true)
        monitor.reportOutput(healthyOutput(), atMs = 1_900)
        monitor.clearOutput()
        val sample = monitor.sample(2_000, 20, 1_990, target, true)

        assertNull(sample.freshFps)
        assertEquals("新投屏还没有上报统计时不判红", PerfHealth.NORMAL, sample.health)
    }

    @Test
    fun receiveFpsIsComputedFromTheFrameCounterDelta() {
        val monitor = PerformanceMonitor()
        monitor.sample(nowMs = 1_000, receivedFrames = 100, lastFrameAtMs = 990, carLifeFps = target, outputRunning = false)
        val sample = monitor.sample(nowMs = 2_000, receivedFrames = 120, lastFrameAtMs = 1_990, carLifeFps = target, outputRunning = false)

        assertEquals(20.0, sample.receiveFps!!, 0.01)
        assertNull("未投送仪表时不显示编码帧率", sample.encodeFps)
        assertEquals(PerfHealth.NORMAL, sample.health)
    }

    @Test
    fun firstSampleHasNoReceiveRateInsteadOfAMisleadingZero() {
        val sample = PerformanceMonitor().sample(1_000, 50, 990, target, outputRunning = false)
        assertNull(sample.receiveFps)
    }

    @Test
    fun historyKeepsOnlyTheLastTenSamples() {
        val monitor = PerformanceMonitor()
        for (second in 1..13) monitor.sample(second * 1_000L, second * 20L, second * 1_000L - 10, target, false)

        val history = monitor.history
        assertEquals(10, history.size)
        assertEquals("最旧的 3 个采样已滚出", 10, monitor.state().history.size)
    }

    @Test
    fun resetClearsHistoryAndOutputMetrics() {
        val monitor = PerformanceMonitor()
        monitor.reportOutput(healthyOutput(), atMs = 1_000)
        monitor.sample(1_000, 20, 990, target, true)
        monitor.reset()

        assertTrue(monitor.history.isEmpty())
        val sample = monitor.sample(2_000, 40, 1_990, target, outputRunning = false)
        assertNull(sample.freshFps)
        assertNull("重置后第一帧不能用重置前的计数算帧率", sample.receiveFps)
    }

    @Test
    fun recentOutputMetricsAreIncluded() {
        val monitor = PerformanceMonitor()
        monitor.sample(1_000, 0, 990, target, true)
        monitor.reportOutput(healthyOutput(), atMs = 1_900)
        val sample = monitor.sample(2_000, 20, 1_990, target, true)

        assertEquals(19.0, sample.freshFps!!, 0.01)
        assertEquals(20.0, sample.encodeFps!!, 0.01)
        assertEquals(20.0, sample.instrumentFps!!, 0.01)
        assertEquals(40L, sample.latencyMs)
        assertEquals(PerfHealth.NORMAL, sample.health)
    }

    @Test
    fun lowFreshFrameRateIsDegraded() {
        val monitor = PerformanceMonitor()
        monitor.sample(1_000, 0, 990, target, true)
        monitor.reportOutput(OutputPerf(7.2, 13.8, 13.4, 60), atMs = 1_900)
        assertEquals(PerfHealth.DEGRADED, monitor.sample(2_000, 20, 1_990, target, true).health)
    }

    @Test
    fun highLatencyIsDegraded() {
        val monitor = PerformanceMonitor()
        monitor.sample(1_000, 0, 990, target, true)
        monitor.reportOutput(OutputPerf(19.0, 20.0, 20.0, 180), atMs = 1_900)
        assertEquals(PerfHealth.DEGRADED, monitor.sample(2_000, 20, 1_990, target, true).health)
    }

    @Test
    fun carLifeGapOverOneSecondIsStalled() {
        val monitor = PerformanceMonitor()
        monitor.sample(1_000, 20, 990, target, false)
        val sample = monitor.sample(2_500, 20, 990, target, false)

        assertEquals(0.0, sample.receiveFps!!, 0.01)
        assertEquals(PerfHealth.STALLED, sample.health)
    }

    @Test
    fun noFramesYetIsStalled() {
        assertEquals(PerfHealth.STALLED, PerformanceMonitor().sample(1_000, 0, 0, target, false).health)
    }

    @Test
    fun instrumentPullStopIsStalled() {
        val monitor = PerformanceMonitor()
        monitor.sample(1_000, 0, 990, target, true)
        monitor.reportOutput(OutputPerf(19.0, 20.0, 0.0, 40), atMs = 1_900)
        assertEquals(PerfHealth.STALLED, monitor.sample(2_000, 20, 1_990, target, true).health)
    }

    @Test
    fun staleOutputMetricsAreDroppedAndMarkStalledWhileOutputRuns() {
        val monitor = PerformanceMonitor()
        monitor.sample(1_000, 0, 990, target, true)
        monitor.reportOutput(healthyOutput(), atMs = 1_000)
        val sample = monitor.sample(4_000, 60, 3_990, target, true)

        assertNull("超过 2.5 秒未更新的投屏统计不再显示", sample.freshFps)
        assertEquals(PerfHealth.STALLED, sample.health)
    }

    @Test
    fun unknownLatencyIsNull() {
        val monitor = PerformanceMonitor()
        monitor.sample(1_000, 0, 990, target, true)
        monitor.reportOutput(OutputPerf(19.0, 20.0, 20.0, null), atMs = 1_900)
        assertNull(monitor.sample(2_000, 20, 1_990, target, true).latencyMs)
    }

    @Test
    fun formatShowsDashForMissingValues() {
        assertEquals("--", formatFps(null))
        assertEquals("7.2", formatFps(7.24))
        assertEquals("--", formatLatency(null))
        assertEquals("180 ms", formatLatency(180))
    }
}
