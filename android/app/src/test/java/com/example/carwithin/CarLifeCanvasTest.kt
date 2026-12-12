package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Test

class CarLifeCanvasTest {
    /** Regression: 2026-12-11 every Qianjiang session negotiated 800×352 while CarLife was asked for 848×480, leaving ~90 px black bars per side. */
    @Test
    fun qianjiangRequestsTheInstrumentCanvasSoTheMapFillsTheWidth() {
        assertEquals(800 to 352, instrumentCarLifeCanvas(InstrumentModel.QJ_SAISAI450_5))
    }

    @Test
    fun otherInstrumentsKeepTheExistingCanvas() {
        val legacy = InstrumentOutput.WIDTH to InstrumentOutput.HEIGHT
        InstrumentModel.entries.filter { it.isInstrument && it != InstrumentModel.QJ_SAISAI450_5 }.forEach {
            assertEquals(it.name, legacy, instrumentCarLifeCanvas(it))
        }
    }

    @Test
    fun requestedCanvasIsEvenAndMacroblockAligned() {
        val (w, h) = instrumentCarLifeCanvas(InstrumentModel.QJ_SAISAI450_5)
        assertEquals(0, w % 16)
        assertEquals(0, h % 16)
    }
}
