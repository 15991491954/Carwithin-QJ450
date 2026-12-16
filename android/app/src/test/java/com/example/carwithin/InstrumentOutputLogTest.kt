package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InstrumentOutputLogTest {
    @Test
    fun recoverableGpuFallbackIsNotUsedAsFinalFailure() {
        assertNull(finalInstrumentFailure("显卡转码不可用（运行中：Surface 失效），本次投屏改用兼容方式"))
        assertNull(finalInstrumentFailure("仪表转码方式设置：自动（先用显卡，失败自动改用兼容）"))
        assertNull(finalInstrumentFailure("YUV→位图（仅实际转换帧） 80 ms，取图失败 2 帧"))
    }

    @Test
    fun explicitlyMarkedFailureIsUsedAsFinalFailure() {
        assertEquals("✖ 会话失败：TCP 10920 视频拉帧失败", finalInstrumentFailure("✖ 会话失败：TCP 10920 视频拉帧失败"))
        assertEquals("TCP 10920 视频拉帧失败", finalInstrumentFailure("TCP 10920 视频拉帧失败"))
        assertNull(finalInstrumentFailure("仪表输出停止：用户主动停止"))
        assertNull(finalInstrumentFailure("第1次连接失败：连接超时，随后继续重试"))
    }
}
