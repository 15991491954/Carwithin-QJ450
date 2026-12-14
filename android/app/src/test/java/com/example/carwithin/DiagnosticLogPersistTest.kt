package com.example.carwithin

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** 2026-12-13：用户要求日志页可关闭本地写盘，避免长时间骑行产生过多日志。 */
class DiagnosticLogPersistTest {
    private lateinit var directory: File

    @Before
    fun setUp() {
        directory = Files.createTempDirectory("diagnostic-log-persist-").toFile()
        DiagnosticLog.attachDirectory(directory)
        DiagnosticLog.setPersistEnabled(true)
        DiagnosticLog.clear()
    }

    @After
    fun tearDown() {
        DiagnosticLog.setPersistEnabled(true)
        DiagnosticLog.clear()
        DiagnosticLog.attachDirectory(null)
        directory.deleteRecursively()
    }

    private fun logFiles(): List<File> = directory.listFiles { f -> f.isFile && f.name.endsWith(".log") }?.toList().orEmpty()

    @Test
    fun disabledKeepsMemoryButWritesNothingToDisk() {
        DiagnosticLog.setPersistEnabled(false)
        DiagnosticLog.record(LogLevel.INFO, "骑行中的日志")

        assertFalse(DiagnosticLog.persistEnabled())
        assertTrue(DiagnosticLog.snapshot().last().endsWith("骑行中的日志"))
        assertTrue("files=${logFiles().map { it.name }}", logFiles().isEmpty())
    }

    @Test
    fun enabledWritesEveryLineToTheDailyFile() {
        DiagnosticLog.record(LogLevel.INFO, "第一行")
        DiagnosticLog.record(LogLevel.ERROR, "第二行失败")

        assertTrue(DiagnosticLog.persistEnabled())
        val files = logFiles()
        assertEquals(1, files.size)
        val text = files.single().readText(Charsets.UTF_8)
        assertTrue(text.contains("[信息] 第一行"))
        assertTrue(text.contains("[错误] 第二行失败"))
    }

    @Test
    fun reEnablingResumesWritingOnlyNewLines() {
        DiagnosticLog.setPersistEnabled(false)
        DiagnosticLog.record(LogLevel.INFO, "关闭期间")
        DiagnosticLog.setPersistEnabled(true)
        DiagnosticLog.record(LogLevel.INFO, "重新打开后")

        val text = logFiles().single().readText(Charsets.UTF_8)
        assertFalse(text.contains("关闭期间"))
        assertTrue(text.contains("重新打开后"))
    }
}
