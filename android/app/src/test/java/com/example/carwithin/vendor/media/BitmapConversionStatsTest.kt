package com.example.carwithin.vendor.media

import com.example.carwithin.LatencyStats
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BitmapConversionStatsTest {
    @Test
    fun unavailableImageIsCountedApartFromConversionTime() {
        val stats = BitmapConversionStats()
        assertTrue(stats.onImageUnavailable())
        assertFalse(stats.onImageUnavailable())
        assertEquals("YUV→位图（仅实际转换帧） " + LatencyStats().drain() + "，取图失败 2 帧", stats.drain())
        assertEquals("YUV→位图（仅实际转换帧） " + LatencyStats().drain() + "，取图失败 0 帧", stats.drain())
        assertEquals(2, stats.unavailableTotal())
    }
}
