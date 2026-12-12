package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Test

class InstrumentBitmapDecodeRateTest {
    @Test
    fun capsOnlyQianjiangBitmapConversionToItsOutputRate() {
        assertEquals(30, instrumentBitmapDecodeFps(InstrumentModel.QJ_SAISAI450_5))
        assertEquals(60, instrumentBitmapDecodeFps(InstrumentModel.QJ_SRT550))
        assertEquals(60, instrumentBitmapDecodeFps(InstrumentModel.NINEBOT_FIVE))
    }
}
