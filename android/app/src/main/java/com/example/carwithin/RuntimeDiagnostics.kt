package com.example.carwithin

/** Low-frequency samples use cumulative process counters. Missing or reset counters remain unknown. */
internal class RuntimeDiagnostics {
    data class Sample(val at: Long, val cpu: Long?, val gcCount: Long?, val gcMs: Long?, val heap: Long?, val state: String)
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
        val cpu = delta(current.cpu, before?.cpu)
        val count = delta(current.gcCount, before?.gcCount)
        val gc = delta(current.gcMs, before?.gcMs)
        return "采样间隔=${before?.let { current.at - it.at } ?: 0}ms，CPU增量=${cpu?.let { "${it}ms" } ?: "不可用"}，" +
            "GC增量=${if (count != null && gc != null) "${count}次/${gc}ms" else "不可用"}，" +
            "Java堆=${current.heap?.let { "${it / 1024}KiB" } ?: "不可用"}"
    }

    private fun delta(now: Long?, before: Long?): Long? =
        if (now != null && before != null && now >= before) now - before else null
}
