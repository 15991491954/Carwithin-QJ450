package com.example.carwithin.vendor.media

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class H264DecoderRecoveryTest {
    @Test
    fun recognizesIdrWithThreeByteAnnexBStartCode() {
        assertTrue(H264Decoder.containsIdrForRecovery(byteArrayOf(0, 0, 1, 0x65), 0, 4))
    }

    @Test
    fun recognizesIdrWithFourByteAnnexBStartCode() {
        assertTrue(H264Decoder.containsIdrForRecovery(byteArrayOf(0, 0, 0, 1, 0x65), 0, 5))
    }

    @Test
    fun doesNotTreatTheLastByteOfFourByteStartCodeAsIdr() {
        assertFalse(H264Decoder.containsIdrForRecovery(byteArrayOf(0, 0, 0, 1, 0x41), 0, 5))
    }
}
