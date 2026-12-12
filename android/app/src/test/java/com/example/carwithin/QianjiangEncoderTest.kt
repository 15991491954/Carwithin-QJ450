package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** 钱江编码参数必须与官方实测一致（日志 2026-12-10 22:06，mt6991）。 */
class QianjiangEncoderTest {
    @Test
    fun bitrateUsesInstrumentValue() {
        // 仪表 0x10 实测 bitRate=4194304，官方直接采用。
        assertEquals(4_194_304, QianjiangEncoder.bitrate(4_194_304))
    }

    @Test
    fun bitrateFallsBackToOfficialDefault() {
        // 官方 ReqConfigCapture.getBitRate()：0 → 3,000,000。
        assertEquals(3_000_000, QianjiangEncoder.bitrate(0))
    }

    @Test
    fun gopMatchesOfficialThreeSeconds() {
        assertEquals(3, QianjiangEncoder.I_FRAME_INTERVAL_SECONDS)
    }

    @Test
    fun profileLeftToEncoderDefaultLikeOfficial() {
        assertFalse(QianjiangEncoder.SETS_EXPLICIT_PROFILE)
    }

    @Test
    fun noPeriodicSyncRequestsLikeOfficial() {
        assertFalse(QianjiangEncoder.REQUESTS_PERIODIC_SYNC)
    }
}
