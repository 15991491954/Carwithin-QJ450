package com.example.carwithin

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

/**
 * 仪表时间查询 0x10450（官方 ECP_C2P_QUERY_TIME）。
 * 2026-12-13 冷启动日志：钱江 450 仪表发出 0x10450 后得不到回复，约 10.5 s 后断开；
 * 官方 SDK 总是回复 0x10451 + {time, currentTime, currentTimeZone}。
 */
class EasyConnTimeQueryTest {
    private fun profile(transport: StreamProfile.Transport) =
        StreamProfile.easyConn(800, 480, 30, 3_000_000, transport)

    @Test
    fun qianjiangInstrumentTimeQueryIsAnswered() {
        val qianjiang = StreamProfile.easyConnQianjiang(800, 352, 30, 4_194_304)
        assertTrue(TailingConnection.answersEasyConnTimeQuery(qianjiang))
    }

    @Test
    fun otherProfilesKeepTheirExistingTimeQueryBehavior() {
        assertTrue(TailingConnection.answersEasyConnTimeQuery(profile(StreamProfile.Transport.NS150LA_TCP)))
        assertTrue(TailingConnection.answersEasyConnTimeQuery(profile(StreamProfile.Transport.CFMOTO_800MTX_TCP)))
        assertFalse(TailingConnection.answersEasyConnTimeQuery(profile(StreamProfile.Transport.QJ600RS_TCP)))
        assertFalse(TailingConnection.answersEasyConnTimeQuery(profile(StreamProfile.Transport.KOVE800X_TRAVEL23_TCP)))
        assertFalse(TailingConnection.answersEasyConnTimeQuery(profile(StreamProfile.Transport.EASYCONN_TCP)))
    }

    @Test
    fun replyCarriesOfficialFieldsWithoutDateTimeByDefault() {
        val zone = TimeZone.getTimeZone("Asia/Shanghai")
        val now = 1_797_139_708_812L

        val json = JSONObject(TailingConnection.easyConnTimeQueryJson(now, zone, false))

        assertEquals(now, json.getLong("time"))
        assertEquals(now + 8 * 3_600_000L, json.getLong("currentTime"))
        assertEquals("Asia/Shanghai", json.getString("currentTimeZone"))
        assertFalse(json.has("dateTime"))
    }

    @Test
    fun replyAddsDateTimeWhenRequested() {
        val zone = TimeZone.getTimeZone("Asia/Shanghai")
        val now = 1_797_139_708_812L // 2026-12-13 05:28:28.812 UTC

        val json = JSONObject(TailingConnection.easyConnTimeQueryJson(now, zone, true))

        assertEquals("13.12.2026 13:28:28:812", json.getString("dateTime"))
    }
}
