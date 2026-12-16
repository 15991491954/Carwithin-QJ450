package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Test

class DiagnosticLogCompositeStatusTest {
    @Test
    fun periodicStatusContainingZeroImageFailuresIsNotAnError() {
        val status = "运行状态（每 10 秒）：CarLife 在线，YUV→位图 90 ms，取图失败 0 帧"

        assertEquals(LogLevel.INFO, LogLevel.of(status))
    }
}
