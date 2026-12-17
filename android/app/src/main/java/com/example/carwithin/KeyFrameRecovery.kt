package com.example.carwithin

/** 仪表解码器输入饥饿后等待关键帧的过程。CarLife 接收线程在会话锁内调用。 */
internal class KeyFrameRecovery {
    data class Recovered(val waitedMs: Long, val requests: Int)

    private var waiting = false
    private var starvedAt = 0L
    private var requests = 0

    /** 等待期间再次饥饿时保留第一次的时刻，等待时长从画面开始停顿算起。 */
    fun onStarved(nowMs: Long) {
        if (waiting) return
        waiting = true
        starvedAt = nowMs
        requests = 0
    }

    /** 收到关键帧。正在等待时返回等待时长和请求次数，并结束本次等待。 */
    fun onKeyFrame(nowMs: Long): Recovered? {
        if (!waiting) return null
        waiting = false
        return Recovered(nowMs - starvedAt, requests)
    }

    /** 仪表解码器被开关时丢弃未完成的等待，避免关闭期间的时长计入下一次恢复。 */
    fun reset() {
        waiting = false
        requests = 0
    }

    /** 结束旧 decoder 的等待，交由调用方记录中止原因。 */
    fun interrupt(nowMs: Long): Recovered? = onKeyFrame(nowMs)
}
