package com.example.carwithin

/** Shared by the receiver and audio worker without acquiring the session lock. */
internal class AudioPlaybackStats {
    private val inputGap = LatencyStats()
    private var lastInputAt: Long? = null
    private var packets = 0L
    private var bytes = 0L
    private var aacPackets = 0L
    private var drops = 0L
    private var underruns = 0L
    private var rebufferings = 0L
    private var failures = 0L
    private var output = "未创建"

    @Synchronized fun input(now: Long, size: Int, aac: Boolean) {
        lastInputAt?.let { inputGap.add(now - it) }
        lastInputAt = now
        packets++
        bytes += size
        if (aac) aacPackets++
    }

    @Synchronized fun endInput() { lastInputAt = null }
    @Synchronized fun dropped() { drops++ }
    @Synchronized fun underrun(count: Int) { underruns += count.coerceAtLeast(0) }
    @Synchronized fun rebuffered() { rebufferings++ }
    @Synchronized fun failed() { failures++ }

    @Synchronized fun output(rate: Int, channels: Int, usage: Int, route: Int) {
        output = "${rate} Hz/${channels}声道/用途$usage，输出设备=$route"
    }

    @Synchronized fun drain(): String {
        val text = "输入${packets}包/${bytes}字节（AAC ${aacPackets}包），供数间隔 ${inputGap.drain()}，" +
            "队列丢弃${drops}包，系统欠载${underruns}次，重新缓冲${rebufferings}次，失败${failures}次，$output"
        packets = 0
        bytes = 0
        aacPackets = 0
        drops = 0
        underruns = 0
        rebufferings = 0
        failures = 0
        return text
    }
}
