package com.example.carwithin

import org.junit.Assert.*
import org.junit.Test

class InstrumentStartupTest {
    @Test fun firstFrameCompletesOnlyItsOwnAttempt() {
        val startup = InstrumentStartup()
        val first = startup.begin(100)
        assertEquals("正在连接仪表", startup.progress?.message)
        startup.stage(first, "等待首帧")
        assertNotNull(startup.progress)
        val second = startup.begin(200)
        startup.firstFrame(first)
        assertEquals(second, startup.progress?.id)
        startup.stage(first, "旧协商")
        assertEquals("正在连接仪表", startup.progress?.message)
        startup.firstFrame(second)
        assertNull(startup.progress)
        startup.stage(second, "迟到状态")
        assertNull(startup.progress)
    }

    @Test fun cancelAndFailureEndLoading() {
        val startup = InstrumentStartup()
        val first = startup.begin(10)
        startup.end()
        assertNull(startup.progress)
        startup.stage(first, "迟到回调")
        assertNull(startup.progress)
        startup.begin(20)
        startup.end()
        assertNull(startup.progress)
    }
}
