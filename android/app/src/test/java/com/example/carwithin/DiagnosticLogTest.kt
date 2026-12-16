package com.example.carwithin

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DiagnosticLogTest {
    @After
    fun clean() = DiagnosticLog.clear()

    @Test
    fun clearDeletesPersistedLogsAndEmptiesMemory() {
        val directory = createTempDir(prefix = "diagnostic-log-clear-")
        try {
            val oldLog = File(directory, "carwithin-2026-12-12.log").apply { writeText("old log") }
            val unrelated = File(directory, "keep.txt").apply { writeText("keep") }
            DiagnosticLog.record(LogLevel.INFO, "current memory log")

            DiagnosticLog.clear(directory)

            assertTrue(DiagnosticLog.snapshot().isEmpty())
            assertFalse(oldLog.exists())
            assertTrue(unrelated.exists())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun levelFollowsMarkerAndKeywords() {
        assertEquals(LogLevel.ERROR, LogLevel.of("✖ 探测失败"))
        assertEquals(LogLevel.WARN, LogLevel.of("⚠ 仪表未响应"))
        assertEquals(LogLevel.OK, LogLevel.of("✔ 已就绪"))
        assertEquals(LogLevel.INFO, LogLevel.of("▸ 开始协商"))
        assertEquals(LogLevel.ERROR, LogLevel.of("TCP 10920 被占用，请退出官方App投屏后重试"))
        assertEquals(LogLevel.WARN, LogLevel.of("拒绝来源 192.168.1.7"))
        assertEquals(LogLevel.INFO, LogLevel.of("CarLife 已协商 848×480"))
        assertEquals(LogLevel.WARN, LogLevel.of("显卡转码不可用（运行中：Surface 失效），本次投屏改用兼容方式"))
        assertEquals(LogLevel.WARN, LogLevel.of("仪表转码方式设置：自动（先用显卡，失败自动改用兼容）"))
        assertEquals(LogLevel.INFO, LogLevel.of("YUV→位图（仅实际转换帧） 0 帧，取图失败 0 帧"))
        assertEquals(LogLevel.WARN, LogLevel.of("YUV→位图（仅实际转换帧） 80 ms，取图失败 2 帧"))
    }

    @Test
    fun entriesKeepChronologicalOrderAndFixedFormat() {
        DiagnosticLog.clear()
        DiagnosticLog.record(LogLevel.INFO, "第一步")
        DiagnosticLog.record(LogLevel.ERROR, "第二步失败")
        val lines = DiagnosticLog.snapshot()
        assertEquals(2, lines.size)
        assertTrue(lines[0].endsWith("[信息] 第一步"))
        assertTrue(lines[1].endsWith("[错误] 第二步失败"))
        assertTrue(Regex("^\\d{2}:\\d{2}:\\d{2}\\.\\d{3} \\[(信息|成功|警告|错误)\\] .+$").matches(lines[0]))
    }

    @Test
    fun memoryStaysBounded() {
        DiagnosticLog.clear()
        repeat(500) { DiagnosticLog.record(LogLevel.INFO, "line $it") }
        val lines = DiagnosticLog.snapshot()
        assertEquals(400, lines.size)
        assertTrue(lines.last().endsWith("line 499"))
        assertTrue(lines.first().endsWith("line 100"))
    }

    @Test
    fun errorTextCarriesTypeMessageAndCause() {
        val error = IllegalStateException("外层错误", java.net.ConnectException("连接被拒绝"))
        val text = Errors.text(error)
        assertTrue(text.contains("java.lang.IllegalStateException: 外层错误"))
        assertTrue(text.contains("java.net.ConnectException: 连接被拒绝"))
        assertTrue(text.contains(" ← 由 "))
    }
}
