package com.example.carwithin

import java.util.Locale

/**
 * 诊断页“实时性能面板”的数据（2026-12-14）。
 *
 * 只汇总投屏链路已有的统计：CarLife 已收帧计数、MirrorSession 每秒一次的新画面/编码/发送/延迟。
 * 不进入解码、编码、发帧或写盘路径；采样由主线程每秒一次驱动，最多保留 [capacity] 个点。
 * 本类不是线程安全的，所有方法都只在主线程调用。
 */

/** `projection` 设置中保存面板开关的键，默认 false。 */
internal const val PERF_PANEL_KEY = "perf_panel"

internal enum class PerfHealth { NORMAL, DEGRADED, STALLED }

/**
 * MirrorSession 每秒统计窗口的结果。
 * [latencyMs] 为 null 表示该窗口没有可测的新画面；[targetFps] 是编码器目标帧率，0 表示未知。
 */
internal data class OutputPerf(
    val freshFps: Double,
    val encodeFps: Double,
    val instrumentFps: Double,
    val latencyMs: Long?,
    val targetFps: Int = 0,
)

/** 一个 1 秒采样点。值为 null 表示没有数据（界面显示 `--`）；[targetFps] 是本点判定用的有效目标帧率。 */
internal data class PerfSample(
    val receiveFps: Double?,
    val freshFps: Double?,
    val encodeFps: Double?,
    val instrumentFps: Double?,
    val latencyMs: Long?,
    val targetFps: Int,
    val health: PerfHealth,
)

internal data class PerfPanelState(val history: List<PerfSample> = emptyList()) {
    val latest: PerfSample? get() = history.lastOrNull()
}

internal class PerformanceMonitor(private val capacity: Int = 10) {
    private val samples = ArrayDeque<PerfSample>(capacity)
    private var previousAtMs = -1L
    private var previousFrames = 0L
    private var output: OutputPerf? = null
    private var outputAtMs = 0L

    val history: List<PerfSample> get() = samples.toList()

    fun state(): PerfPanelState = PerfPanelState(history)

    fun reportOutput(perf: OutputPerf, atMs: Long) {
        output = perf
        outputAtMs = atMs
    }

    /** 每次开始或停止仪表投屏时调用，避免上一次投屏的统计被当成当前值。 */
    fun clearOutput() {
        output = null
        outputAtMs = 0L
    }

    /**
     * 记录一个采样点。
     * @param receivedFrames CarLife 会话累计已收帧数（换会话时须先 [reset]）。
     * @param lastFrameAtMs 最后一帧到达的 elapsedRealtime，0 表示还没有收到帧。
     * @param carLifeFps 向 CarLife 请求的帧率。
     */
    fun sample(nowMs: Long, receivedFrames: Long, lastFrameAtMs: Long, carLifeFps: Int, outputRunning: Boolean): PerfSample {
        // 第一个点没有上一个计数，显示 `--` 而不是 0。
        val receiveFps = if (previousAtMs >= 0 && nowMs > previousAtMs && receivedFrames >= previousFrames) {
            (receivedFrames - previousFrames) * 1000.0 / (nowMs - previousAtMs)
        } else null
        previousAtMs = nowMs
        previousFrames = receivedFrames

        // 只有本次投屏已经上报过统计、之后又停更，才算发送链路停顿；
        // 不上报统计的仪表协议（JPEG 等）只显示 CarLife 接收，不误报红色。
        val outputStale = outputRunning && outputAtMs > 0 && nowMs - outputAtMs > STALE_OUTPUT_MS
        val current = output?.takeIf { outputRunning && outputAtMs > 0 && !outputStale }

        // 新画面不可能超过编码器目标帧率，所以有效目标取两者较小值。
        val target = current?.targetFps?.takeIf { it > 0 }?.let { minOf(it, carLifeFps) } ?: carLifeFps

        val health = when {
            lastFrameAtMs <= 0 || nowMs - lastFrameAtMs > STALL_MS -> PerfHealth.STALLED
            outputStale -> PerfHealth.STALLED
            current != null && current.instrumentFps <= 0.0 -> PerfHealth.STALLED
            current != null && current.freshFps <= 0.0 && (receiveFps ?: 0.0) > 0.0 -> PerfHealth.STALLED
            current != null && current.freshFps < target * DEGRADED_RATIO -> PerfHealth.DEGRADED
            (current?.latencyMs ?: 0L) > DEGRADED_LATENCY_MS -> PerfHealth.DEGRADED
            else -> PerfHealth.NORMAL
        }
        val sample = PerfSample(receiveFps, current?.freshFps, current?.encodeFps, current?.instrumentFps,
            current?.latencyMs, target, health)
        samples.addLast(sample)
        while (samples.size > capacity) samples.removeFirst()
        return sample
    }

    fun reset() {
        samples.clear()
        previousAtMs = -1L
        previousFrames = 0L
        clearOutput()
    }

    companion object {
        const val STALL_MS = 1000L
        const val STALE_OUTPUT_MS = 2500L
        const val DEGRADED_RATIO = 0.5
        const val DEGRADED_LATENCY_MS = 150L
    }
}

internal fun formatFps(value: Double?): String = value?.let { String.format(Locale.ROOT, "%.1f", it) } ?: "--"

internal fun formatLatency(value: Long?): String = value?.let { "$it ms" } ?: "--"
