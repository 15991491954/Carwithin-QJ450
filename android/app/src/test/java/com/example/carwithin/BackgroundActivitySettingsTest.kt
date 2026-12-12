package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Test

class BackgroundActivitySettingsTest {
    @Test
    fun reportsWhenBackgroundActivityIsUnrestricted() {
        assertEquals("已不受电池优化限制", backgroundActivityStatusLabel(unrestricted = true))
    }

    @Test
    fun promptsForSystemSettingsWhenOptimizationIsActive() {
        assertEquals("建议设为不限制", backgroundActivityStatusLabel(unrestricted = false))
    }
}
