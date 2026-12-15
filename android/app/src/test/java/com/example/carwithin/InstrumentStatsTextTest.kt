package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Test

class InstrumentStatsTextTest {
    @Test
    fun qianjiangShowsQueuedAndSentSeparately() {
        assertEquals("已编码入队 120 帧 · 已发给仪表 90 帧", InstrumentStatsText.easyConn(true, 120, 90))
    }

    @Test
    fun otherEasyConnBrandsKeepTheirText() {
        assertEquals("仪表已请求 120 帧", InstrumentStatsText.easyConn(false, 120, 0))
    }
}
