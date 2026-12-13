package com.example.carwithin

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 序列号校验结果 0x201c0（ECP_P2C_CHECK_SN_RESULT）走哪条通道。
 * 官方 SDK（CarActivateCallBack.CheckSNRunnable → addSendCmdIfConnected）在 P2C 反向通道发送；
 * 官方 13:29:31 日志中，仪表在 P2C 收到 0x201C0 后 51 ms 发出 0x104A0 并开始投屏。
 * 2026-12-10~13 的 CarWithin 会话里，凡出现 0x103e0 的会话都没有 0x104a0，仪表也不显示画面。
 */
class EasyConnSerialResultChannelTest {
    @Test
    fun qianjiangSendsSerialResultOnReverseChannel() {
        val qianjiang = StreamProfile.easyConnQianjiang(800, 352, 30, 4_194_304)
        assertTrue(TailingConnection.sendsSerialResultOnP2c(qianjiang))
    }

    @Test
    fun otherProfilesKeepTheirExistingSerialResultChannel() {
        assertTrue(TailingConnection.sendsSerialResultOnP2c(
            StreamProfile.easyConn(800, 480, 30, 3_000_000, StreamProfile.Transport.EASYCONN_BLE_TCP)))
        assertFalse(TailingConnection.sendsSerialResultOnP2c(
            StreamProfile.easyConn(800, 480, 30, 3_000_000, StreamProfile.Transport.EASYCONN_TCP)))
        assertFalse(TailingConnection.sendsSerialResultOnP2c(
            StreamProfile.easyConn(800, 480, 30, 3_000_000, StreamProfile.Transport.QJ600RS_TCP)))
        assertFalse(TailingConnection.sendsSerialResultOnP2c(
            StreamProfile.easyConn(1024, 608, 30, 4_000_000, StreamProfile.Transport.NS150LA_TCP)))
    }
}
