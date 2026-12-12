package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InstrumentDecoderSelectionTest {
    @Test
    fun disablingInstrumentOutputDoesNotCreateAReplacementDecoder() {
        var creations = 0
        val decoder = decoderForEnabledOutput(false) { creations++; "decoder" }
        assertNull(decoder)
        assertEquals(0, creations)
    }

    @Test
    fun enablingInstrumentOutputCreatesOneDecoder() {
        var creations = 0
        val decoder = decoderForEnabledOutput(true) { creations++; "decoder" }
        assertEquals("decoder", decoder)
        assertEquals(1, creations)
    }
}
