package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Test

class EasyConnAppStatusTest {
    @Test
    fun appStatusMatchesOfficialForegroundPayload() {
        // Captured from the official app (log 2026-12-10 21:08:17) on this instrument.
        val expected = "{\"displayRotation\":0,\"width\":1080,\"height\":2374," +
            "\"enableAccessibility\":false,\"enableAOAHid\":true,\"mode\":2}"

        assertEquals(expected, TailingConnection.easyConnAppStatusJson(1080, 2374, 0, 2))
    }
}
