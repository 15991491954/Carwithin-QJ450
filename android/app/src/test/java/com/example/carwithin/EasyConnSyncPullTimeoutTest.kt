package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 原作者 1.1.3 的 sendAvc 在同步等待仪表拉帧请求（0x72）前把视频连接读取超时设为 5 秒；
 * 合并钱江改动时这一行丢失，非钱江 EasyConn 车型退回到接入时的 10 秒。
 * 钱江走独立拉帧线程，不受这里影响。
 */
class EasyConnSyncPullTimeoutTest {
    @Test
    fun nonQianjiangEasyConnKeepsUpstreamFiveSecondFrameRequestTimeout() {
        assertEquals(5000, TailingConnection.easyConnSyncPullTimeoutMs())
    }
}
