package com.example.carwithin

/** Low-frequency samples use cumulative process counters. Missing or reset counters remain unknown. */
internal class RuntimeDiagnostics {
    data class Sample(val at: Long, val cpu: Long?, val gcCount: Long?, val gcMs: Long?, val heap: Long?, val state: String,
                      val blockingGcCount: Long? = null, val blockingGcMs: Long? = null,
                      val allocatedBytes: Long? = null, val readStartedAt: Long = at)
    data class Window(val sample: Sample, val text: String) {
        fun describe(now: Long) = "窗口完成elapsed=${sample.at}ms，距今=${(now - sample.at).coerceAtLeast(0)}ms，$text"
    }
    private var previous: Sample? = null
    private var lastState: String? = null

    fun sample(current: Sample): String? {
        if (previous == null) previous = current
        if (lastState == current.state) return null
        lastState = current.state
        return "操作状态变化 · ${current.state}，elapsed=${current.at}ms"
    }

    fun window(current: Sample): String {
        val before = previous
        previous = current
        return describeDelta(before, current)
    }

    companion object {
        /** Watchdog reads do not advance the regular window's baseline. */
        fun describeDelta(before: Sample?, current: Sample): String {
            val cpu = delta(current.cpu, before?.cpu)
            val count = delta(current.gcCount, before?.gcCount)
            val gc = delta(current.gcMs, before?.gcMs)
            val blockingCount = delta(current.blockingGcCount, before?.blockingGcCount)
            val blockingMs = delta(current.blockingGcMs, before?.blockingGcMs)
            val allocated = delta(current.allocatedBytes, before?.allocatedBytes)
            return "窗口elapsed=${before?.at ?: "未知"}..${current.at}ms，采样读取elapsed=${current.readStartedAt}..${current.at}ms，" +
                "采样间隔=${before?.let { current.at - it.at } ?: 0}ms，CPU增量=${cpu?.let { "${it}ms" } ?: "不可用"}，" +
                "GC增量=${if (count != null && gc != null) "${count}次/${gc}ms" else "不可用"}，" +
                "阻塞GC增量=${if (blockingCount != null && blockingMs != null) "${blockingCount}次/${blockingMs}ms" else "不可用"}，" +
                "分配增量=${allocated?.let { "${it / 1024}KiB" } ?: "不可用"}，" +
                "Java堆=${current.heap?.let { "${it / 1024}KiB" } ?: "不可用"}"
        }

        private fun delta(now: Long?, before: Long?): Long? =
            if (now != null && before != null && now >= before) now - before else null
    }
}
